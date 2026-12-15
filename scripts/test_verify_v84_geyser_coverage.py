import unittest

if __package__:
    from .verify_v84_geyser_coverage import measure, problems
else:
    from verify_v84_geyser_coverage import measure, problems


class CoverageTests(unittest.TestCase):
    def setUp(self):
        self.models = {'A': 100, 'A_ALIAS': 100, 'B': 200, 'MISSING': 300}
        self.pairs = {('minecraft:stick', 100), ('minecraft:paper', 100),
                      ('minecraft:stick', 200), ('minecraft:stick', 900)}
        self.coverage = measure(self.models, self.pairs, 7)

    def test_distinguish_ids_numbers_and_carriers(self):
        self.assertEqual(self.coverage, {
            'assigned_slimefun_ids': 4, 'assigned_slimefun_ids_with_mapped_number': 3,
            'total_slimefun_mappings': 4, 'atlas_entries': 7,
            'unrepresented_slimefun_ids': ['MISSING'],
        })

    def test_valid_and_stale_counts(self):
        counts = dict(self.coverage)
        self.assertEqual(problems({'counts': counts}, self.coverage), [])
        for field in set(counts) - {'unrepresented_slimefun_ids'}:
            for value in (None, True, float(counts[field]), counts[field] - 1):
                with self.subTest(field=field, value=value):
                    bad = dict(counts, **{field: value})
                    self.assertEqual(problems({'counts': bad}, self.coverage),
                                     ['Geyser provenance coverage differs: ' + field])

    def test_missing_counts(self):
        self.assertEqual(problems({}, self.coverage), ['Geyser provenance coverage counts missing'])


if __name__ == '__main__':
    unittest.main()
