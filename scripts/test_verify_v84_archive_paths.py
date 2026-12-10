"""Synthetic portable ZIP path rejection controls, not client qualification."""
import io
import stat
import unittest
import warnings
import zipfile

try:
    from .verify_v84_archive_paths import verify_archive_paths
except ImportError:
    from verify_v84_archive_paths import verify_archive_paths


def archive(names):
    data = io.BytesIO()
    with warnings.catch_warnings(), zipfile.ZipFile(data, 'w') as output:
        warnings.simplefilter('ignore', UserWarning)
        for name in names:
            output.writestr(name, b'')
    return zipfile.ZipFile(data)


class ArchivePathsTest(unittest.TestCase):
    def test_ordinary_files_and_explicit_directories_in_either_order(self):
        for names in (['a/', 'a/b', 'a/c'], ['a/b', 'a/c', 'a/']):
            with self.subTest(names=names), archive(names) as pack:
                self.assertEqual(3, verify_archive_paths(pack))

    def test_unsafe_portable_names(self):
        for name in ('/x', '../x', 'a/../x', 'a/./x', 'a//x', 'C:/x', 'a\\x',
                     'a/x:stream', 'a/x.', 'a/x ', 'a/NUL.txt', 'a/COM¹.txt',
                     'a/LPT9', 'a/aux .txt', 'a/x?', 'a/x\x01', 'a/x\x7f'):
            with self.subTest(name=name), archive([name]) as pack:
                with self.assertRaisesRegex(ValueError, 'Unsafe portable'):
                    verify_archive_paths(pack)

    def test_case_unicode_and_file_parent_conflicts_in_either_order(self):
        for pair in (('a/x', 'A/y'), ('a/x', 'a/X'), ('a', 'a/x'), ('a/', 'a'),
                     ('café/x', 'cafe\u0301/y'), ('Straße/x', 'STRASSE/y')):
            for names in (pair, pair[::-1]):
                with self.subTest(names=names), archive(names) as pack:
                    with self.assertRaisesRegex(ValueError, 'Ambiguous portable'):
                        verify_archive_paths(pack)

    def test_duplicate(self):
        with archive(['a', 'a']) as pack:
            with self.assertRaisesRegex(ValueError, 'Duplicate or truncated'):
                verify_archive_paths(pack)

    def test_nonordinary_unix_members(self):
        for kind in (stat.S_IFLNK, stat.S_IFIFO, stat.S_IFCHR, stat.S_IFDIR):
            entry = zipfile.ZipInfo('x')
            entry.create_system = 3
            entry.external_attr = (kind | 0o755) << 16
            with self.subTest(kind=kind), archive([entry]) as pack:
                with self.assertRaisesRegex(ValueError, 'Nonordinary'):
                    verify_archive_paths(pack)

    def test_encrypted_flag_and_truncated_original_name(self):
        with archive(['x']) as pack:
            pack.infolist()[0].flag_bits |= 1
            with self.assertRaisesRegex(ValueError, 'Encrypted'):
                verify_archive_paths(pack)
        with archive(['x']) as pack:
            pack.infolist()[0].orig_filename = 'x\0hidden'
            with self.assertRaisesRegex(ValueError, 'truncated'):
                verify_archive_paths(pack)


if __name__ == '__main__':
    unittest.main()
