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
Sync uses the current enabled YAML assignments and leaves the file unchanged,
including configured zeros. If you edited the YAML, restart normally before sync.
/sf doctor rp sync scan
/sf doctor rp sync confirm
Wait for completion.
/sf doctor rp status
/sf doctor rp sync scan
Refresh deliberately adopts the official v84 numeric map and can enable configured
zero entries. Keep local nonzero custom mappings.
/sf doctor rp refresh scan
Review conflicts, unsupported storage and deferred items.
/sf doctor resource-pack refresh confirm
Stop normally and restart. Run one repair pass after setup.
Resume only an authorized unfinished operation using its matching build, map and journal.
/sf doctor rp resume
Current server session only:
/sf doctor rp live confirm
/sf doctor rp off
Revisit normal and glow item frames, including protected ones, without changing
visibility, locks, attachment or rotation. Check shop listings and actual stock together;
managed QuickShop stock and unknown ownership are deferred. A corrected listing
is not proof of successful trades.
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
        self.assertEqual([], self.problems(GUIDE.replace('/sf doctor rp ', '/sf doctor resource-pack ')))

    def test_manual_sync_precedes_alternatives_and_ends_with_a_rescan(self):
        expected = 'Start with manual YAML sync: status, sync scan, sync confirm, status, sync scan'
        status = '/sf doctor rp status\n'
        scan = '/sf doctor rp sync scan\n'
        for wrong in (scan, status, scan + status, '/sf doctor rp refresh scan\n' + status + scan):
            with self.subTest(wrong=wrong):
                raw = GUIDE.replace('Wait for completion.\n' + status + scan, 'Wait for completion.\n' + wrong)
                self.assertIn(expected, self.problems(raw))
        refresh = '/sf doctor rp refresh scan\n'
        misplaced = GUIDE.replace(refresh, '').replace(status, refresh + status, 1)
        self.assertIn(expected, self.problems(misplaced))

    def test_warning_must_be_prominent(self):
        raw = GUIDE.replace('USE AT YOUR OWN RISK\n', '') + 'USE AT YOUR OWN RISK\n'
        self.assertIn('Missing prominent USE AT YOUR OWN RISK warning', self.problems(raw))

    def test_command_requires_own_line(self):
        raw = GUIDE.replace('/sf doctor rp resume', 'Do not use /sf doctor rp resume.')
        self.assertIn('Missing operator command: resume', self.problems(raw))

    def test_scan_before_confirmation(self):
        for command in ('sync', 'refresh', 'uninstall'):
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

    def test_new_upgrade_boundaries(self):
        for phrase, label in [
                ('including configured zeros', 'sync preserves configured zeros'),
                ('restart normally before sync', 'sync reloads edited YAML'),
                ('can enable configured', 'refresh deliberately adopts official numbers'),
                ('authorized unfinished operation', 'resume only authorized unfinished operations'),
                ('visibility, locks, attachment or rotation', 'protected frame checks'),
                ('not proof of successful trades', 'shop stock deferral and transaction limits')]:
            with self.subTest(label=label):
                self.assertIn('Missing operator safety directions: ' + label,
                              self.problems(GUIDE.replace(phrase, '')))
        for command in ('sync scan', 'sync confirm'):
            with self.subTest(command=command):
                self.assertIn('Missing operator command: ' + command,
                              self.problems(GUIDE.replace('/sf doctor rp ' + command, '')))

    def test_live_before_sync_confirmation_refused(self):
        raw = GUIDE.replace('/sf doctor rp sync confirm\n', '').replace(
            '/sf doctor rp off', '/sf doctor rp sync confirm\n/sf doctor rp off')
        self.assertIn('Live repair command out of order: live confirm', self.problems(raw))

    def test_unqualified_or_ambiguous_status(self):
        status = 'RELEASE STATUS: Qualified for v4.1.84.'
        for text in (GUIDE.replace(status, ''), GUIDE.replace(status, 'RELEASE STATUS: pending'),
                     GUIDE + status, GUIDE + 'RELEASE STATUS: pending', GUIDE + 'CANDIDATE STATUS: static only'):
            with self.subTest(text=text[-100:]):
                self.assertIn('Operator guide still lacks final release qualification status', self.problems(text))

    def test_duplicate_confirmations_are_refused_across_aliases(self):
        for command in ('sync confirm', 'refresh confirm', 'uninstall confirm', 'live confirm'):
            with self.subTest(command=command):
                raw = GUIDE + '/SF  DOCTOR resource-pack ' + command.upper() + '\n'
                self.assertIn('Duplicate operator confirmation: ' + command, self.problems(raw))

    def test_unreviewed_resource_pack_command_examples_are_refused(self):
        for command in ('install confirm', 'clear confirm', 'refresh confirm extra', '', 'live confirm # now'):
            with self.subTest(command=command):
                line = ('/sf doctor rp ' + command).strip()
                self.assertIn('Unexpected resource-pack command: ' + line, self.problems(GUIDE + line + '\n'))
        self.assertEqual([], self.problems(GUIDE + 'Do not use /sf doctor rp install confirm here.\n'))

    def test_invalid_encoding(self):
        self.assertEqual(['Operator guide is not UTF-8'], operator_guide_problems(b'\xff'))


if __name__ == '__main__':
    unittest.main()
