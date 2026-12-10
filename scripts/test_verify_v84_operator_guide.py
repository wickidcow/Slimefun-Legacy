"""Synthetic guide controls; not qualification evidence."""
import unittest

if __package__:
    from .verify_v84_operator_guide import operator_guide_problems
else:
    from verify_v84_operator_guide import operator_guide_problems


GUIDE = """Slimefun Legacy
USE AT YOUR OWN RISK
Resource packs are optional. Existing items, stacking, machine recipes, cargo,
shops, backpacks or other storage may become incompatible. Neither this pack nor
Doctor guarantees all historical items can be repaired.
Full restorable backup of worlds and databases. Test restoration.
Use a disposable copy with separate databases/wallets.
FRESH SERVERS: Leave live repair off. No repair pass is needed.
Keep your original plugins/Slimefun/item-models.yml to preserve custom values.
If only artwork changed, update the pack. Unchanged IDs need no item repair.
Enter maintenance mode.
/sf doctor rp status
/sf doctor rp refresh scan
Review conflicts, unsupported storage and deferred items.
/sf doctor resource-pack refresh confirm
Stop normally and restart. Run one repair pass after setup.
/sf doctor rp resume
Current server session only:
/sf doctor rp live confirm
/sf doctor rp off
Live repair starts off after every restart. Offline players, unloaded containers,
private addon storage may remain pending.
ItemsAdder, Oraxen: ownership-mode: external and resource-pack.enabled: false.
Keep only one active SlimefunBedrockRP mcpack to avoid duplicate UUID errors.
/sf doctor resource-pack uninstall scan
/sf doctor resource-pack uninstall confirm
Not a universal rollback; not arbitrary custom models.
The install command is for the distinct identity-based pack workflow,
not for adoption of this numeric v2 pack.
Restore the matching full backup as a coherent set; never restore only the YAML.
RELEASE STATUS: Qualified for v4.1.84.
"""


class GuideTests(unittest.TestCase):
    def problems(self, text):
        return operator_guide_problems(text.encode())

    def test_positive_and_crlf(self):
        self.assertEqual([], self.problems(GUIDE))
        self.assertEqual([], self.problems(GUIDE.replace('\n', '\r\n')))

    def test_warning_must_be_prominent(self):
        raw = GUIDE.replace('USE AT YOUR OWN RISK\n', '') + 'USE AT YOUR OWN RISK\n'
        self.assertIn('Missing prominent USE AT YOUR OWN RISK warning', self.problems(raw))

    def test_command_requires_own_line(self):
        raw = GUIDE.replace('/sf doctor rp resume', 'Do not use /sf doctor rp resume.')
        self.assertIn('Missing operator command: resume', self.problems(raw))

    def test_scan_before_confirmation(self):
        for command in ('refresh', 'uninstall'):
            with self.subTest(command=command):
                lines = GUIDE.splitlines()
                scan = next(i for i, line in enumerate(lines) if line.endswith(command + ' scan'))
                confirm = next(i for i, line in enumerate(lines) if line.endswith(command + ' confirm'))
                lines[scan], lines[confirm] = lines[confirm], lines[scan]
                self.assertIn('Confirmation appears before scan: ' + command + ' confirm',
                              self.problems('\n'.join(lines)))

    def test_live_order(self):
        raw = GUIDE.replace('/sf doctor rp live confirm\n/sf doctor rp off',
                            '/sf doctor rp off\n/sf doctor rp live confirm')
        self.assertIn('Live repair command out of order: off', self.problems(raw))

    def test_unsafe_omissions(self):
        for phrase, label in [('Test restoration.', 'restorable backup'),
                              ('preserve custom values', 'preserve custom values'),
                              ('never restore only the YAML', 'coherent rollback'),
                              ('duplicate UUID', 'duplicate Bedrock UUID'),
                              ('Live repair starts off after every restart', 'session-only live repair')]:
            with self.subTest(label=label):
                self.assertIn('Missing operator safety directions: ' + label,
                              self.problems(GUIDE.replace(phrase, '')))

    def test_unqualified_or_ambiguous_status(self):
        status = 'RELEASE STATUS: Qualified for v4.1.84.'
        for text in (GUIDE.replace(status, ''), GUIDE.replace(status, 'RELEASE STATUS: pending'),
                     GUIDE + status, GUIDE + 'RELEASE STATUS: pending', GUIDE + 'CANDIDATE STATUS: static only'):
            with self.subTest(text=text[-100:]):
                self.assertIn('Operator guide still lacks final release qualification status', self.problems(text))

    def test_invalid_encoding(self):
        self.assertEqual(['Operator guide is not UTF-8'], operator_guide_problems(b'\xff'))


if __name__ == '__main__':
    unittest.main()
