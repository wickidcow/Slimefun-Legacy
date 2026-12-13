import copy
import unittest

if __package__:
    from .verify_v84_companion_metadata import approved_source, companion_problems
else:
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


if __name__ == '__main__':
    unittest.main()
