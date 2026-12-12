"""Regression tests for exact maintained-addon compile selection."""
import copy
import unittest

from scripts.maintained_compile_matrix import build_matrix


class MaintainedCompileMatrixTest(unittest.TestCase):
    def setUp(self):
        self.release = {'addons': [
            {'repository': 'wickidcow/SF_B', 'source_commit': 'b' * 40},
            {'repository': 'wickidcow/SF_A', 'source_commit': 'a' * 40},
            {'repository': 'wickidcow/WorldEditSlimefun', 'source_commit': 'c' * 40},
        ]}
        self.compat = {'addons': [
            {'repository': 'wickidcow/SF_A', 'tier': 'required', 'enabled': True,
             'source_commit': 'f' * 40},
            {'repository': 'wickidcow/SF_B', 'tier': 'required', 'enabled': True,
             'compile_enabled': False},
            {'repository': 'other/SF_External', 'tier': 'advisory', 'enabled': True},
        ]}

    def test_pr_uses_canonical_pin_not_compatibility_override(self):
        rows = build_matrix(self.compat, self.release, True)
        self.assertEqual(1, len(rows))
        self.assertEqual('a' * 40, rows[0]['source_commit'])

    def test_full_roster_has_exact_pins(self):
        rows = build_matrix(self.compat, self.release, False)
        self.assertEqual(['a' * 40, 'b' * 40, 'c' * 40], [row['source_commit'] for row in rows])

    def test_invalid_release_roster_fails_closed(self):
        for value in (None, '', 'master', 'A' * 40, '0' * 39):
            with self.subTest(value=value):
                release = copy.deepcopy(self.release)
                release['addons'][0]['source_commit'] = value
                with self.assertRaises(ValueError):
                    build_matrix(self.compat, release, True)
        for field, value in (('repository', 'other/SF_B'), ('repository', 'wickidcow/SF_A')):
            release = copy.deepcopy(self.release)
            release['addons'][0][field] = value
            with self.assertRaises(ValueError):
                build_matrix(self.compat, release, False)

    def test_invalid_pr_selection_fails_closed(self):
        for row in ({'repository': 'wickidcow/SF_Missing', 'tier': 'required', 'enabled': True},
                    self.compat['addons'][0],
                    {'repository': 'wickidcow/SF_B', 'tier': 'required', 'enabled': True, 'slug': '../x'},
                    {'repository': 'wickidcow/SF_B', 'tier': 'required', 'enabled': True, 'slug': 'SF_A'}):
            with self.subTest(row=row):
                compat = copy.deepcopy(self.compat)
                compat['addons'].append(row)
                with self.assertRaises(ValueError):
                    build_matrix(compat, self.release, True)
        with self.assertRaises(ValueError):
            build_matrix({'addons': []}, self.release, True)


if __name__ == '__main__':
    unittest.main()
