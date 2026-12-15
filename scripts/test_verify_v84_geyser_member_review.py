import copy
import hashlib
import io
import unittest
from zipfile import ZipFile

if __package__:
    from .verify_v84_geyser_member_review import inventory, preflight_review, verify_review
else:
    from verify_v84_geyser_member_review import inventory, preflight_review, verify_review

PRIMARY = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'
COMPANION = 'Geyser-Spigot/packs/other.mcpack'
MAPPING = 'Geyser-Spigot/custom_mappings/example.json'


def archive(rows):
    stream = io.BytesIO()
    with ZipFile(stream, 'w') as output:
        for name, data in rows:
            output.writestr(name, data)
    return stream.getvalue()


class MemberReviewTest(unittest.TestCase):
    def setUp(self):
        self.rows = [(PRIMARY, b'primary'), (COMPANION, b'companion'), (MAPPING, b'{}')]
        self.actual = inventory(archive(self.rows), PRIMARY)
        self.receipt = copy.deepcopy(self.actual)
        for row in self.receipt['members'].values():
            row.update(decision='approved-for-general-distribution', evidence='https://example.invalid/review/1')

    def test_exact_review(self):
        self.assertEqual(3, verify_review(self.actual, self.receipt))
        self.assertEqual('companion-pack', self.actual['members'][COMPANION]['role'])

    def final_rows(self):
        rows = self.rows + [('LICENSE.txt', b'fixture'), ('AUDIT/FINALIZATION-EVIDENCE.json', b'{}')]
        checksums = ''.join(hashlib.sha256(content).hexdigest() + '  ' + name + '\n'
                            for name, content in sorted(rows)).encode()
        return rows + [('SHA256SUMS.txt', checksums)]

    def test_joint_metadata_still_needs_independent_review(self):
        actual = inventory(archive(self.final_rows()), PRIMARY)
        self.assertEqual('checksum-manifest', actual['members']['SHA256SUMS.txt']['role'])
        self.assertEqual('distribution-license', actual['members']['LICENSE.txt']['role'])
        receipt = copy.deepcopy(actual)
        for row in receipt['members'].values():
            row.update(decision='approved-for-general-distribution', evidence='https://example.invalid/test')
        self.assertEqual(6, verify_review(actual, receipt))
        for name in ('SHA256SUMS.txt', 'LICENSE.txt', 'AUDIT/FINALIZATION-EVIDENCE.json'):
            for key, value in [('decision', 'pending'), ('role', 'companion-pack'), ('evidence', '')]:
                changed = copy.deepcopy(receipt)
                changed['members'][name][key] = value
                with self.subTest(name=name, key=key), self.assertRaises(ValueError):
                    verify_review(actual, changed)
        receipt['members']['LICENSE.txt']['sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'checksum manifest'):
            preflight_review(receipt, actual['archive_sha256'], PRIMARY, actual['members'][PRIMARY]['sha256'])

    def test_stale_incomplete_or_extra_checksum_rows(self):
        rows = self.final_rows()
        lines = rows[-1][1].splitlines(keepends=True)
        for changed in (lines[:-1], lines + [lines[0]], list(reversed(lines)), []):
            with self.subTest(count=len(changed)), self.assertRaisesRegex(ValueError, 'checksum manifest'):
                inventory(archive(rows[:-1] + [('SHA256SUMS.txt', b''.join(changed))]), PRIMARY)
        with self.assertRaisesRegex(ValueError, 'checksum manifest'):
            inventory(archive(rows + [('README.txt', b'new')]), PRIMARY)

    def test_no_general_text_file_allowance(self):
        for name in ('license.txt', 'SHA256SUMS.TXT', 'extra/LICENSE.txt', 'misc.txt'):
            actual = inventory(archive(self.rows + [(name, b'ignored')]), PRIMARY)
            self.assertEqual('unknown', actual['members'][name]['role'])
        with self.assertRaisesRegex(ValueError, 'Empty distribution license'):
            inventory(archive(self.rows + [('LICENSE.txt', b'')]), PRIMARY)

    def test_missing_and_stale_review(self):
        for receipt in (None, {}, {'schema': True}, {'schema': 1}):
            with self.subTest(receipt=receipt), self.assertRaises(ValueError):
                verify_review(self.actual, receipt)
        changed = inventory(archive(self.rows + [('README.txt', b'new')]), PRIMARY)
        with self.assertRaisesRegex(ValueError, 'another archive'):
            verify_review(changed, self.receipt)

    def test_member_mutations(self):
        for mutation in ('missing', 'extra', 'pending', 'evidence', 'role', 'digest', 'size', 'archive'):
            with self.subTest(mutation=mutation):
                receipt = copy.deepcopy(self.receipt)
                row = receipt['members'][COMPANION]
                if mutation == 'missing':
                    del receipt['members'][COMPANION]
                elif mutation == 'extra':
                    receipt['members']['extra'] = row
                elif mutation == 'pending':
                    row['decision'] = 'pending'
                elif mutation == 'evidence':
                    row['evidence'] = ' '
                elif mutation == 'role':
                    row['role'] = 'primary-pack'
                elif mutation == 'digest':
                    row['sha256'] = '0' * 64
                elif mutation == 'size':
                    row['size'] = True
                else:
                    receipt['archive_sha256'] = '0' * 64
                with self.assertRaises(ValueError):
                    verify_review(self.actual, receipt)

    def test_unknown_and_unsafe_members(self):
        actual = inventory(archive(self.rows + [('private.dat', b'unknown')]), PRIMARY)
        receipt = copy.deepcopy(actual)
        for row in receipt['members'].values():
            row.update(decision='approved-for-general-distribution', evidence='https://example.invalid/review/1')
        with self.assertRaisesRegex(ValueError, 'Unrecognized distribution member'):
            verify_review(actual, receipt)
        for name in ('../x', 'a//x', 'a\\x', PRIMARY.upper()):
            with self.subTest(name=name), self.assertRaises(ValueError):
                inventory(archive(self.rows + [(name, b'bad')]), PRIMARY)


if __name__ == '__main__':
    unittest.main()
