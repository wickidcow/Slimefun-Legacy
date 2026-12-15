import copy
import hashlib
import unittest
from unittest.mock import patch

if __package__:
    from . import verify_v84_companion_metadata as metadata
    from .verify_v84_companion_metadata import approved_source, companion_problems
else:
    import verify_v84_companion_metadata as metadata
    from verify_v84_companion_metadata import approved_source, companion_problems


class CompanionTests(unittest.TestCase):
    def setUp(self):
        self.names = {key: key + '.zip' for key in ('java', 'models', 'geyser')}
        self.review = {'java_client', 'geyser_runtime', 'bedrock_client', 'distribution_rights', 'official_source'}
        self.manifest = {'schema': 1, 'release': '4.1.84', 'status': 'VERIFIED',
                         'review_evidence': dict.fromkeys(self.review, 'synthetic only'),
                         'assets': {key: {'name': name, 'size': 123, 'sha256': 'a' * 64}
                                    for key, name in self.names.items()},
                         'official_source': {'repository': 'wickidcow/SFL_RP_Official',
                                             'release_tag': 'v4.0.4', 'release_id': 123,
                                             'source_commit': 'b' * 40,
                                             'asset_ids': {'java': 1, 'models': 2, 'geyser': 3, 'hosted_alias': 4}}}
        self.java = 'c' * 64
        self.mcpack = 'd' * 64
        self.header = ('# Java pack SHA-256: ' + self.java + '\n').encode()
        self.provenance = {'slimefun_mcpack_sha256': self.mcpack, 'legacy_pack_version': [1, 0, 9]}

    def source(self, manifest):
        return approved_source(manifest, self.names, self.review, 'e' * 64)

    def problems(self, mapping, provenance):
        return companion_problems(mapping, self.java, provenance, self.mcpack, [1, 0, 9])

    def test_valid_source(self):
        self.assertEqual(self.source(self.manifest), self.manifest['official_source'])

    def test_missing_and_invalid_sources(self):
        for field, value in [('repository', 'other/repo'), ('release_tag', 'v4.0.3'),
                             ('release_tag', 'v4.00.4'), ('release_id', True), ('source_commit', 'master'),
                             ('asset_ids', {'java': 1, 'models': 1, 'geyser': 3, 'hosted_alias': 4})]:
            with self.subTest(field=field, value=value):
                candidate = copy.deepcopy(self.manifest)
                candidate['official_source'][field] = value
                with self.assertRaises(ValueError):
                    self.source(candidate)
        self.manifest['official_source'] = None
        with self.assertRaisesRegex(ValueError, 'Missing exact official'):
            self.source(self.manifest)

    def test_pending_and_boolean_schema(self):
        for field, value in [('schema', True), ('status', 'STAGING')]:
            candidate = dict(self.manifest, **{field: value})
            with self.assertRaisesRegex(ValueError, 'not qualified'):
                self.source(candidate)

    def test_valid_metadata(self):
        self.assertEqual([], self.problems(self.header + b'ITEM: 123\n', self.provenance))

    def test_missing_stale_duplicate_and_disguised_headers(self):
        for raw in [b'ITEM: 123\n', self.header.replace(b'c', b'f'), self.header * 2,
                    self.header + b'  # java pack sha-256: old\n']:
            with self.subTest(raw=raw):
                self.assertEqual(['YAML Java pack SHA-256 header missing, ambiguous or stale'],
                                 self.problems(raw, self.provenance))

    def test_provenance_digest_and_strict_version(self):
        for value in [None, [1, False, 9], [1.0, 0, 9], [1, 0, 8]]:
            with self.subTest(value=value):
                row = dict(self.provenance, legacy_pack_version=value)
                self.assertEqual(['Geyser provenance pack version differs'], self.problems(self.header, row))
        self.assertEqual(['Geyser provenance mcpack digest differs'],
                         self.problems(self.header, dict(self.provenance, slimefun_mcpack_sha256='0' * 64)))

    def test_hosted_alias_must_be_pinned_separately(self):
        for value in (None, True, 0, 1, 2, 3):
            with self.subTest(value=value):
                candidate = copy.deepcopy(self.manifest)
                ids = candidate['official_source']['asset_ids']
                if value is None:
                    del ids['hosted_alias']
                else:
                    ids['hosted_alias'] = value
                with self.assertRaisesRegex(ValueError, 'official pack asset IDs'):
                    self.source(candidate)


class BedrockReviewTests(unittest.TestCase):
    """Synthetic receipts never approve an archive. Production pins stay unchanged."""

    def setUp(self):
        source = metadata.DEFERRED_SOURCE
        self.names = {key: key + '.zip' for key in ('java', 'models', 'geyser')}
        self.evidence = dict(bedrock_client=metadata.BEDROCK_DEFERRAL, geyser_runtime=metadata.OFFICIAL_RUNS + '49565619450',
                             java_client=metadata.OWNER_RECORDS + 'v84-owner-java-visual-acceptance.md',
                             distribution_rights=metadata.OWNER_RECORDS + 'v84-owner-distribution-attestation.md',
                             official_source=metadata.OFFICIAL_RUNS + '49460754253')
        self.manifest = {
            'schema': 1, 'release': '4.1.84', 'status': 'VERIFIED', 'review_evidence': self.evidence,
            'official_source': {'repository': metadata.REPOSITORY, 'release_tag': 'v4.0.4', 'release_id': 5,
                                'source_commit': 'a' * 40,
                                'asset_ids': {'java': 1, 'models': 2, 'geyser': 3, 'hosted_alias': 4}},
            'assets': {key: {'name': name, 'size': 123, 'sha256': 'b' * 64} for key, name in self.names.items()},
            'model_map_sha256': source['model_map_sha256'],
            'slimefun_mcpack': {'sha256': source['bedrock_mcpack_sha256']},
        }
        self.manifest['assets']['java']['sha256'] = source['java_sha256']
        self.manifest['assets']['models']['sha256'] = metadata.FINAL_MODELS
        self.manifest['assets']['geyser']['sha256'] = metadata.FINAL_GEYSER
        self.provenance = dict(status='VERIFIED_FOR_PUBLICATION', distribution_rights='CLEARED',
                               java_client='VERIFIED', geyser_runtime='VERIFIED', bedrock_client='OWNER_DEFERRED')
        self.armor = dict(self.provenance, publication_allowed=True, mcpack_sha256=source['bedrock_mcpack_sha256'],
                          model_map_sha256=source['model_map_sha256'])
        self.receipt = dict(schema=1, release='4.1.84', status='APPROVED_FOR_JOINT_METADATA_FINALIZATION',
                            review_evidence=self.evidence.copy(), source=source.copy(),
                            stage_zip_sha256=source['staged_geyser_sha256'], final_models_zip_sha256=metadata.FINAL_MODELS,
                            bedrock_client='OWNER_DEFERRED')
        self.mapping = 'Geyser-Spigot/custom_mappings/example.json'
        self.members = {self.mapping: {'sha256': 'c' * 64}, 'README.txt': {'sha256': 'd' * 64}}
        fixture_digest = hashlib.sha256(('c' * 64 + '  ' + self.mapping + '\n').encode()).hexdigest()
        self.enterContext(patch.object(metadata, 'DEFERRED_RUNTIME', fixture_digest))

    def verify(self):
        approved_source(self.manifest, self.names, set(self.evidence), 'e' * 64)
        return metadata.bedrock_review(self.manifest, self.members, self.provenance, self.armor, self.receipt)

    def test_deferred_is_explicit_and_limited_to_bedrock(self):
        self.assertEqual('OWNER_DEFERRED', self.verify())
        for record in (self.provenance, self.armor, self.receipt):
            for value in ('VERIFIED', 'NOT_VERIFIED', None):
                with patch.dict(record, bedrock_client=value), self.assertRaises(ValueError):
                    self.verify()
        with patch.dict(self.receipt), self.assertRaises(ValueError):
            del self.receipt['bedrock_client']
            self.verify()
        for field in ('distribution_rights', 'java_client', 'geyser_runtime'):
            with patch.dict(self.provenance, {field: 'OWNER_DEFERRED'}), patch.dict(
                    self.armor, {field: 'OWNER_DEFERRED'}), self.assertRaises(ValueError):
                self.verify()

    def test_changed_source_and_mixed_receipt_refused(self):
        for record, field in ((self.manifest['assets']['java'], 'sha256'), (self.manifest['assets']['models'], 'sha256'),
                              (self.manifest['assets']['geyser'], 'sha256'),
                              (self.manifest, 'model_map_sha256'),
                              (self.manifest['slimefun_mcpack'], 'sha256'), (self.armor, 'mcpack_sha256'),
                              (self.armor, 'model_map_sha256'), (self.receipt, 'stage_zip_sha256'),
                              (self.receipt, 'final_models_zip_sha256'), (self.receipt, 'status'),
                              (self.receipt['source'], 'official_source_commit'),
                              (self.receipt['source'], 'official_staging_run'),
                              (self.receipt['review_evidence'], 'geyser_runtime')):
            with self.subTest(field=field), patch.dict(record, {field: 'f' * 64}), self.assertRaises(ValueError):
                self.verify()
        with patch.dict(self.evidence, bedrock_client=self.evidence['java_client']), self.assertRaises(ValueError):
            self.verify()
        with patch.dict(self.evidence, geyser_runtime=self.evidence['official_source']), self.assertRaises(ValueError):
            self.verify()
        wrong_run = metadata.OFFICIAL_RUNS + '49565619451'
        with patch.dict(self.evidence, geyser_runtime=wrong_run), patch.dict(
                self.receipt['review_evidence'], geyser_runtime=wrong_run), self.assertRaises(ValueError):
            self.verify()
        for field in self.evidence:
            changed = {field: self.evidence[field] + '/other'}
            with self.subTest(field=field), patch.dict(self.evidence, changed), patch.dict(
                    self.receipt['review_evidence'], changed), self.assertRaises(ValueError):
                self.verify()

    def test_genuine_visual_review_requires_its_own_evidence(self):
        for record in (self.receipt, self.provenance, self.armor):
            record['bedrock_client'] = 'VERIFIED'
        with self.assertRaises(ValueError):
            self.verify()
        self.evidence['bedrock_client'] = 'https://github.com/wickidcow/synthetic/client'
        self.receipt['review_evidence'] = self.evidence.copy()
        self.assertEqual('VERIFIED', self.verify())

    def test_deferred_does_not_cover_any_other_runtime_bytes(self):
        for members in ({}, {self.mapping: {'sha256': 'a' * 64}},
                        {**self.members, self.mapping + '.json': {'sha256': 'b' * 64}}):
            with patch.dict(self.members, members, clear=True), self.assertRaisesRegex(ValueError, 'runtime files'):
                self.verify()


if __name__ == '__main__':
    unittest.main()
