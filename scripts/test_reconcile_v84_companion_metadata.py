"""Offline tests; optionally set SFL_V84_COMPANION_DIR to exact pinned inputs.

Use the official basenames in a disposable directory, with item-models.yml
copied from the exact source. Never point this at a running server.
"""
import io
import json
import os
from pathlib import Path
import unittest
import zipfile

if __package__:
    from . import reconcile_v84_companion_metadata as reconcile
else:
    import reconcile_v84_companion_metadata as reconcile


def archive_bytes(rows):
    output = io.BytesIO()
    with zipfile.ZipFile(output, 'w') as archive:
        for name, raw in rows:
            archive.writestr(name, raw)
    return output.getvalue()


class MetadataControls(unittest.TestCase):
    def test_unique_replacement(self):
        self.assertEqual(reconcile.replace_once(b'abc', b'b', b'x'), b'axc')
        for bad in (b'ac', b'abbc'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                reconcile.replace_once(bad, b'b', b'x')

    def test_payload_preservation(self):
        raw = archive_bytes([('a', b'old'), ('b', b'unchanged')])
        output = reconcile.rewrite(raw, {'a': b'new'})
        self.assertEqual(reconcile.members(output), {'a': b'new', 'b': b'unchanged'})
        self.assertEqual(output, reconcile.rewrite(raw, {'a': b'new'}))
        with self.assertRaises(ValueError):
            reconcile.rewrite(raw, {'missing': b'new'})

    def test_upgrade_guide_rejects_missing_reversed_or_duplicate_sections(self):
        start = b'FRESH SERVERS\n'
        end = b'DISPLAY / DELIVERY PROBLEMS\n'
        for bad in (start, end, end + start, start + start + end, start + end + end):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, 'ordered upgrade guide'):
                reconcile.upgrade_guide(bad)

    def test_upgrade_only_commands_and_session_lifetime(self):
        old = (b'FRESH SERVERS\nobsolete instructions\nDISPLAY / DELIVERY PROBLEMS\n'
               b'Commands\nchecked against v84 integration source cc6b3c8fd21ecac665c0a7037a75f9851eec349b;\n'
               b"verify the final release's supported syntax before confirming any operation.")
        guide = reconcile.upgrade_guide(old).decode()
        self.assertNotIn('obsolete instructions', guide)
        self.assertNotIn('cc6b3c8f', guide)
        fresh, upgrade = guide.split('UPGRADING AN EXISTING SERVER')
        self.assertIn('Leave live repair off', fresh)
        self.assertNotIn('/sf doctor', fresh)
        manual, live = upgrade.split('OPTIONAL LIVE REPAIR DURING AN UPGRADE')
        self.assertIn('Doctor runs one repair pass', ' '.join(manual.split()))
        self.assertIn('Live repair stays off', manual)
        self.assertIn('current server session', live)
        self.assertIn('keeps your backups and completed changes', live)
        self.assertIn('off after every restart', ' '.join(live.split()))
        self.assertEqual([line.strip().removeprefix('/sf doctor rp ') for line in guide.splitlines()
                          if line.strip().startswith('/sf doctor rp ')],
                         ['status', 'refresh scan', 'refresh confirm', 'status', 'refresh scan',
                          'resume', 'live confirm', 'status', 'off'])

    def test_numeric_policy(self):
        self.assertEqual(reconcile.numeric_rows(b'# metadata\nA: 123\n'), {'A': 123})
        for bad in (b'A: 0\n', b'A: 1\nA: 2\n', b'A: 1.1\n'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                reconcile.numeric_rows(bad)


@unittest.skipUnless(os.environ.get('SFL_V84_COMPANION_DIR'), 'Exact candidate archives not supplied')
class PinnedCompanionControls(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = Path(os.environ['SFL_V84_COMPANION_DIR'])
        cls.inputs = tuple((directory / name).read_bytes() for name in (
            'SlimefunLegacyRPv2.zip', reconcile.MODEL_NAME, reconcile.GEYSER_NAME, 'item-models.yml'))

    def test_exact_reconciliation(self):
        source, models, geyser = reconcile.reconcile(*self.inputs)
        self.assertEqual((source, models, geyser), reconcile.reconcile(*self.inputs))
        self.assertEqual(reconcile.numeric_rows(source), reconcile.numeric_rows(self.inputs[3]))
        self.assertEqual(len(reconcile.numeric_rows(source)), 2596)
        self.assertEqual(reconcile.blob(self.inputs[3]), '53db32c17544633e5fd2b241854f6dc716171b88')
        companion = reconcile.members(models)
        guide = companion['README.txt']
        self.assertIn(b'Keep players out during the initial repair pass.', b' '.join(guide.split()))
        self.assertNotIn(b'during any confirmed operation', guide)
        self.assertIn(b'Bedrock pack version is 1.0.9.', guide)
        self.assertNotIn(b'Bedrock pack version is 1.0.8.', guide)
        self.assertIn(b'/sf doctor rp live confirm', guide)
        self.assertIn(b'/sf doctor rp off', guide)
        self.assertNotIn(b'cc6b3c8f', guide)
        self.assertNotIn(b'authorized cleanup resumes', guide)
        self.assertEqual(reconcile.digest(source), '5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf')
        self.assertEqual(companion['item-models.yml'], source)
        self.assertEqual(set(companion['SHA256SUMS.txt'].decode().splitlines()), {
            reconcile.digest(source) + '  item-models.yml', reconcile.JAVA + '  SlimefunLegacyRPv2.zip'})
        before, after = map(reconcile.members, (self.inputs[2], geyser))
        self.assertEqual(set(before), set(after))
        self.assertEqual({n for n in before if before[n] != after[n]}, {'README.txt', reconcile.PROVENANCE})
        self.assertEqual(reconcile.digest(after['Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack']),
                         reconcile.MCPACK)
        self.assertNotIn(b'Only documentation and provenance changed from the 1.0.8', after['README.txt'])
        self.assertIn(b'Version 1.0.9 adds 49 IE2 mappings', after['README.txt'])
        self.assertIn(b'2,247 have a numeric mapping', after['README.txt'])
        old_prov, new_prov = (json.loads(m[reconcile.PROVENANCE]) for m in (before, after))
        self.assertEqual(new_prov['input_models_yaml_sha256'], reconcile.digest(source))
        self.assertEqual(new_prov['input_models_zip_sha256'], reconcile.digest(models))
        self.assertEqual(new_prov['input_java_sha256'], reconcile.JAVA)
        field = 'assigned_slimefun_ids_with_mapped_number'
        self.assertEqual(old_prov['counts'][field], 2198)
        self.assertEqual(new_prov['counts'], {**old_prov['counts'], field: 2247})
        for key in ('ie2_inventory_reconciliation', 'hotbar_pets_parity_1_0_8',
                    'infernalexpansion_update'):
            self.assertEqual(new_prov[key], old_prov[key])

    def test_all_changed_inputs_refused(self):
        for index in range(4):
            with self.subTest(index=index):
                inputs = list(self.inputs)
                inputs[index] += b'x'
                with self.assertRaisesRegex(ValueError, 'Unexpected input bytes'):
                    reconcile.reconcile(*inputs)


if __name__ == '__main__':
    unittest.main()
