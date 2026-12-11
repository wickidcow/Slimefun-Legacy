import copy
import io
import unittest
from zipfile import ZipFile

if __package__:
    from .verify_v84_geyser_member_review import inventory, verify_review
else:
    from verify_v84_geyser_member_review import inventory, verify_review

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
