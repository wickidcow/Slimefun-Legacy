import io
import json
import unittest
import zipfile
if __package__:
    from . import verify_v84_geyser_pack_identity as gate
else:
    import verify_v84_geyser_pack_identity as gate

EXPECTED = gate.PACK_DIR + 'SlimefunBedrockRP_1.0.9.mcpack'


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as output:
        for name, value in entries.items():
            output.writestr(name, value)
    return raw.getvalue()


def nested(number, v):
    return archive({'manifest.json': json.dumps({'format_version': 2,
            'header': {'uuid': f'{number:08x}-0000-0000-0000-000000000001', 'version': v},
            'modules': [{'uuid': f'{number:08x}-0000-0000-0000-000000000002',
                         'type': 'resources', 'version': v}]})})


class Regression(unittest.TestCase):
    def verify(self, name):
        entries = {EXPECTED: nested(10, [1, 0, 9]), gate.PACK_DIR + name: nested(12, [1, 0, 8])}
        with zipfile.ZipFile(io.BytesIO(archive(entries))) as source:
            return gate.verify_pack_identities(source, EXPECTED)

    def test_case_and_zip_aliases(self):
        for name in ('slimefunbedrockrp_1.0.8.mcpack', 'SlimefunBedrockRP_1.0.8.MCPACK',
                     'SlimefunBedrockRP_1.0.8.zip', 'SLIMEFUNBEDROCKRP_1.0.8.ZIP'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'exactly one versioned'):
                self.verify(name)
        self.assertEqual(2, len(self.verify('unrelated.zip')))
        self.assertEqual(2, len(self.verify('unrelated.MCPACK')))

if __name__ == '__main__':
    unittest.main()
