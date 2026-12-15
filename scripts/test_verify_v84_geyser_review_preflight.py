"""Review preflight controls; final verification still needs the actual archive."""
import copy
import io
import unittest
from zipfile import ZipFile

if __package__:
    from .verify_v84_geyser_member_review import inventory, preflight_review, verify_review
else:
    from verify_v84_geyser_member_review import inventory, preflight_review, verify_review

PRIMARY = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'
MAPPING = 'Geyser-Spigot/custom_mappings/example.json'


class ReviewPreflightTest(unittest.TestCase):
    def setUp(self):
        stream = io.BytesIO()
        with ZipFile(stream, 'w') as output:
            output.writestr(PRIMARY, b'primary')
            output.writestr(MAPPING, b'{}')
        self.actual = inventory(stream.getvalue(), PRIMARY)
        self.review = copy.deepcopy(self.actual)
        for row in self.review['members'].values():
            row.update(decision='approved-for-general-distribution', evidence='https://example.invalid/review/1')

    def preflight(self, receipt):
        return preflight_review(receipt, self.actual['archive_sha256'], PRIMARY,
                                self.actual['members'][PRIMARY]['sha256'])

    def test_exact_receipt_preflight(self):
        self.assertEqual(2, self.preflight(self.review))
        self.assertEqual(2, verify_review(self.actual, self.review))

    def test_invalid_top_level_pins(self):
        for field, value in (('schema', True), ('archive_sha256', '0' * 64), ('primary', 'wrong'),
                             ('members', {}), ('members', None)):
            with self.subTest(field=field, value=value):
                candidate = copy.deepcopy(self.review)
                candidate[field] = value
                with self.assertRaises(ValueError):
                    self.preflight(candidate)
        for candidate in (None, {}, []):
            with self.subTest(candidate=candidate), self.assertRaises(ValueError):
                self.preflight(candidate)

    def test_invalid_reviewed_member(self):
        for field, value in (('size', True), ('size', -1), ('sha256', 'bad'), ('role', 'primary-pack'),
                             ('decision', 'pending'), ('evidence', ''), ('evidence', 'not a URL')):
            with self.subTest(field=field, value=value):
                candidate = copy.deepcopy(self.review)
                candidate['members'][MAPPING][field] = value
                with self.assertRaises(ValueError):
                    self.preflight(candidate)
        for path in ('../escape.json', MAPPING.upper(), 'private.dat', 'AUDIT//x', 'AUDIT/./x'):
            with self.subTest(path=path):
                candidate = copy.deepcopy(self.review)
                candidate['members'][path] = copy.deepcopy(candidate['members'][MAPPING])
                with self.assertRaises(ValueError):
                    self.preflight(candidate)

    def test_primary_pin_mismatch(self):
        self.review['members'][PRIMARY]['sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'primary pack digest differs'):
            self.preflight(self.review)

    def test_preflight_cannot_substitute_for_final_archive_census(self):
        del self.review['members'][MAPPING]
        self.assertEqual(1, self.preflight(self.review))
        with self.assertRaisesRegex(ValueError, 'exactly every packaged file'):
            verify_review(self.actual, self.review)
        self.review['members'][MAPPING] = dict(self.actual['members'][MAPPING], sha256='0' * 64,
                                               decision='approved-for-general-distribution',
                                               evidence='https://example.invalid/review/1')
        self.assertEqual(2, self.preflight(self.review))
        with self.assertRaisesRegex(ValueError, 'Member identity differs'):
            verify_review(self.actual, self.review)


if __name__ == '__main__':
    unittest.main()
