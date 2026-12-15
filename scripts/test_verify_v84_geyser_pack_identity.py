"""Synthetic refusal controls and optional actual candidate identity checks."""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import unittest
import zipfile

if __package__:
    from . import verify_v84_geyser_pack_identity as gate
else:
    import verify_v84_geyser_pack_identity as gate

EXPECTED = gate.PACK_DIR + 'SlimefunBedrockRP_1.0.9.mcpack'
OTHER = gate.PACK_DIR + 'other.mcpack'


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as output:
        for name, value in entries.items():
            output.writestr(name, value)
    return raw.getvalue()


def pack(number, v):
    return {'format_version': 2,
            'header': {'uuid': f'{number:08x}-0000-0000-0000-000000000001', 'version': v},
            'modules': [{'uuid': f'{number:08x}-0000-0000-0000-000000000002',
                         'type': 'resources', 'version': v}]}


def nested(manifest):
    return archive({'manifest.json': json.dumps(manifest)})


class IdentityTests(unittest.TestCase):
    def setUp(self):
        self.sf = pack(10, [1, 0, 9])
        self.other = pack(11, [1, 0, 0])

    def verify(self, extra=None):
        entries = {EXPECTED: nested(self.sf), OTHER: nested(self.other)}
        entries.update(extra or {})
        with zipfile.ZipFile(io.BytesIO(archive(entries))) as source:
            return gate.verify_pack_identities(source, EXPECTED)

    def test_distinct_identities(self):
        self.assertEqual(2, len(self.verify()))

    def test_case_insensitive_header_collision(self):
        self.other['header']['uuid'] = self.sf['header']['uuid'].upper()
        with self.assertRaisesRegex(ValueError, 'Duplicate Bedrock UUID'):
            self.verify()

    def test_cross_pack_module_and_header_collision(self):
        self.other['modules'][0]['uuid'] = self.sf['header']['uuid']
        with self.assertRaisesRegex(ValueError, 'Duplicate Bedrock UUID'):
            self.verify()

    def test_same_pack_module_collision(self):
        self.sf['modules'].append(copy.deepcopy(self.sf['modules'][0]))
        with self.assertRaisesRegex(ValueError, 'Duplicate Bedrock UUID'):
            self.verify()

    def test_second_slimefun_version_even_if_new_uuid(self):
        with self.assertRaisesRegex(ValueError, 'exactly one versioned'):
            self.verify({gate.PACK_DIR + 'SlimefunBedrockRP_1.0.8.mcpack': nested(pack(12, [1, 0, 8]))})

    def test_version_mismatch(self):
        self.sf['header']['version'] = self.sf['modules'][0]['version'] = [1, 0, 8]
        with self.assertRaisesRegex(ValueError, 'filename/header version'):
            self.verify()

    def test_module_version_mismatch(self):
        self.sf['modules'][0]['version'] = [1, 0, 8]
        with self.assertRaisesRegex(ValueError, 'Module/header version'):
            self.verify()

    def test_bad_identity(self):
        for value in ('not-a-uuid', '00000000-0000-0000-0000-000000000000'):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'manifest UUID'):
                self.sf['header']['uuid'] = value
                self.verify()

    def test_duplicate_json_key(self):
        text = json.dumps(self.other).replace('"format_version": 2', '"format_version": 2, "format_version": 2')
        with self.assertRaisesRegex(ValueError, 'Duplicate manifest key'):
            self.verify({OTHER: archive({'manifest.json': text})})

    def test_actual_candidate_pair(self):
        old_path, new_path = (os.environ.get('SFL_V84_GEYSER_' + v) for v in ('108', '109'))
        if not old_path or not new_path:
            self.skipTest('Actual candidate archives not supplied')
        self.assertEqual('2ac8428c16d466b67ccf9169d70819dc9ac329ce3410597d905b070c9ef34f84',
                         hashlib.sha256(Path(old_path).read_bytes()).hexdigest())
        self.assertEqual('394f68cabcfa29fbb69696876f8d7af318509f4ec46baf51134896125aeeb63c',
                         hashlib.sha256(Path(new_path).read_bytes()).hexdigest())
        old_name = EXPECTED.replace('1.0.9', '1.0.8')
        with zipfile.ZipFile(Path(old_path)) as old, zipfile.ZipFile(Path(new_path)) as new:
            before = gate.verify_pack_identities(old, old_name)
            after = gate.verify_pack_identities(new, EXPECTED)
            self.assertEqual(3, len(before))
            self.assertEqual(3, len(after))
            self.assertEqual(before.pop(old_name) | {'version': [1, 0, 9]}, after[EXPECTED])
            self.assertEqual(before, {k: v for k, v in after.items() if k != EXPECTED})
            self.assertEqual([1, 0, 9], after[EXPECTED]['version'])
            entries = {n: new.read(n) for n in new.namelist() if n.endswith('.mcpack')}
            entries[old_name] = old.read(old_name)
            with zipfile.ZipFile(io.BytesIO(archive(entries))) as duplicate:
                with self.assertRaisesRegex(ValueError, 'exactly one versioned'):
                    gate.verify_pack_identities(duplicate, EXPECTED)


if __name__ == '__main__':
    unittest.main()
