#!/usr/bin/env python3
"""Pure fixture tests for candidate selection and byte/source identity enforcement."""
import hashlib
import io
import json
import stat
import subprocess
import tempfile
import unittest
import zipfile
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch
from download_candidate_bundle import BUNDLE, WORKFLOW, main, query_runs, select_run, verify_bundle


class CandidateQueryTest(unittest.TestCase):
    def setUp(self):
        self.clock = patch('download_candidate_bundle.time.monotonic', return_value=100).start()
        self.sleep = patch('download_candidate_bundle.time.sleep').start()
        self.run = patch('download_candidate_bundle.subprocess.run').start()
        self.addCleanup(patch.stopall)
        self.head = '1' * 40
        self.response = subprocess.CompletedProcess([], 0, '{"workflow_runs": []}', '')

    def query(self, deadline=200):
        return query_runs('wickidcow/Slimefun-Legacy', self.head, 'pull_request', deadline)

    def test_temporary_http_failure_retries_identical_query(self):
        for detail in ('gh: Bad Gateway (HTTP 502)', 'gh: Too Many Requests (HTTP 429)',
                       'read: connection reset by peer'):
            with self.subTest(detail=detail):
                self.run.reset_mock()
                self.run.side_effect = [subprocess.CalledProcessError(1, [], stderr=detail), self.response]
                self.assertEqual({'workflow_runs': []}, self.query())
                self.assertEqual(2, self.run.call_count)
                self.assertEqual(self.run.call_args_list[0], self.run.call_args_list[1])
                command = self.run.call_args.args[0]
                self.assertEqual(['gh', 'api'], command[:2])
                self.assertIn('head_sha=' + self.head, command[2])
                self.assertIn('event=pull_request', command[2])

    def test_timeout_retry_is_bounded_by_overall_deadline(self):
        self.clock.side_effect = [100, 101, 102]
        self.run.side_effect = [subprocess.TimeoutExpired([], 2), self.response]
        with self.assertRaisesRegex(TimeoutError, 'deadline expired'):
            self.query(deadline=102)
        self.assertEqual(1, self.run.call_count)
        self.assertEqual(2, self.run.call_args.kwargs['timeout'])
        self.sleep.assert_called_once_with(1)

    def test_repeated_transient_errors_fail_with_diagnostic(self):
        self.run.side_effect = subprocess.CalledProcessError(1, [], stderr='gh: HTTP 503')
        with self.assertRaisesRegex(RuntimeError, '3 attempt.*no release fallback: gh: HTTP 503'):
            self.query()
        self.assertEqual(3, self.run.call_count)
        self.assertEqual([5, 10], [call.args[0] for call in self.sleep.call_args_list])

    def test_auth_permission_and_unknown_failures_do_not_retry(self):
        for detail in ('gh: HTTP 401', 'gh: HTTP 403', 'gh: HTTP 404', 'invalid flag'):
            with self.subTest(detail=detail):
                self.run.reset_mock()
                self.run.side_effect = subprocess.CalledProcessError(1, [], stderr=detail)
                with self.assertRaisesRegex(RuntimeError, '1 attempt'):
                    self.query()
                self.assertEqual(1, self.run.call_count)
        self.sleep.assert_not_called()

    def test_invalid_success_response_is_not_retried(self):
        self.run.return_value = subprocess.CompletedProcess([], 0, '<html>gateway</html>', '')
        with self.assertRaises(json.JSONDecodeError):
            self.query()
        self.run.assert_called_once()
        self.sleep.assert_not_called()

    def test_expired_deadline_does_not_issue_another_request(self):
        with self.assertRaisesRegex(TimeoutError, 'deadline expired'):
            self.query(deadline=100)
        self.run.assert_not_called()

    def test_timeout_then_success_uses_exact_request(self):
        self.run.side_effect = [subprocess.TimeoutExpired([], 45), self.response]
        self.assertEqual({'workflow_runs': []}, self.query())
        self.assertEqual(2, self.run.call_count)
        self.assertEqual(self.run.call_args_list[0], self.run.call_args_list[1])


class CandidateBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'bundle.zip'
        self.head, self.source = '1' * 40, '2' * 40
        self.matrix = {'addons': [{'repository': 'wickidcow/SF_Test', 'source_commit': self.head}]}
        self.payload = b'fixture bytes, not an executable JAR'
        self.manifest = {'core_source_commit': self.source, 'addons': [{
            'repository': 'wickidcow/SF_Test', 'commit': self.head,
            'jar': 'SF_Test1.0.jar', 'sha256': hashlib.sha256(self.payload).hexdigest()}]}

    def write(self, extra=None):
        with zipfile.ZipFile(self.path, 'w') as archive:
            archive.writestr('SF_ADDON_MANIFEST.json', json.dumps(self.manifest))
            archive.writestr('SF_Test1.0.jar', self.payload)
            for name, content in (extra or {}).items():
                archive.writestr(name, content)

    def test_selects_only_the_exact_head_and_workflow_and_event(self):
        correct = dict(id=1, path=WORKFLOW, head_sha=self.head, event='pull_request')
        rows = [correct, dict(correct, id=2, head_sha=self.source),
                dict(correct, id=3, event='push'), dict(correct, id=4, path='other.yml')]
        self.assertEqual(correct, select_run({'workflow_runs': rows}, self.head))

    def test_selects_latest_attempt_even_when_it_failed(self):
        good = dict(id=1, path=WORKFLOW, head_sha=self.head, event='pull_request', conclusion='success')
        failed = dict(good, id=2, conclusion='failure')
        self.assertEqual(failed, select_run({'workflow_runs': [good, failed]}, self.head))

    def test_no_matching_run_is_not_a_release_fallback(self):
        self.assertIsNone(select_run({'workflow_runs': []}, self.head))

    def test_exact_artifact_passes_without_modifying_its_bytes(self):
        self.write()
        before = self.path.read_bytes()
        self.assertEqual(self.manifest, verify_bundle(self.path, self.matrix, self.source))
        self.assertEqual(before, self.path.read_bytes())

    def test_wrong_core_or_addon_commit_fails(self):
        self.write()
        with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.head)
        self.manifest['addons'][0]['commit'] = self.source
        self.write()
        with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.source)

    def test_missing_or_duplicate_addon_records_fail(self):
        for rows in ([], self.manifest['addons'] * 2):
            with self.subTest(rows=rows):
                self.manifest['addons'] = rows
                self.write()
                with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.source)

    def test_altered_plugin_checksum_fails(self):
        self.manifest['addons'][0]['sha256'] = '0' * 64
        self.write()
        with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.source)

    def test_path_traversal_is_rejected_before_reading_plugin(self):
        self.manifest['addons'][0]['jar'] = '../escape.jar'
        self.write()
        with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.source)

    def test_extra_plugin_is_not_silently_installed(self):
        self.write({'unexpected.jar': b'x'})
        with self.assertRaises(ValueError): verify_bundle(self.path, self.matrix, self.source)

    def test_missing_or_corrupt_archives_fail(self):
        with self.assertRaises(FileNotFoundError): verify_bundle(self.path, self.matrix, self.source)
        self.path.write_bytes(b'not a zip')
        with self.assertRaises(zipfile.BadZipFile): verify_bundle(self.path, self.matrix, self.source)


    def test_push_selection_cannot_reuse_a_pr_or_other_head(self):
        correct = dict(id=1, path=WORKFLOW, head_sha=self.head, event='push')
        rows = [correct, dict(correct, id=2, event='pull_request'),
                dict(correct, id=3, head_sha=self.source), dict(correct, id=4, path='wrong.yml')]
        self.assertEqual(correct, select_run({'workflow_runs': rows}, self.head, 'push'))
        self.assertEqual(rows[1], select_run({'workflow_runs': rows}, self.head))

    def test_latest_failed_push_cannot_fall_back_to_earlier_success(self):
        old = dict(id=1, path=WORKFLOW, head_sha=self.head, event='push', conclusion='success')
        latest = dict(old, id=2, conclusion='failure')
        self.assertEqual(latest, select_run({'workflow_runs': [old, latest]}, self.head, 'push'))

    def test_missing_push_does_not_select_a_successful_pr(self):
        pr = dict(id=1, path=WORKFLOW, head_sha=self.head, event='pull_request', conclusion='success')
        self.assertIsNone(select_run({'workflow_runs': [pr]}, self.head, 'push'))

    def test_unknown_event_is_rejected_not_broadened(self):
        for event in ('', 'schedule', 'workflow_dispatch', 'pull_request_target', None):
            with self.subTest(event=event), self.assertRaises(ValueError):
                select_run({'workflow_runs': []}, self.head, event)

    def test_eighty_minute_wait_still_requires_exact_event_source_and_hashes(self):
        self.write()
        matrix_path = Path(self.temp.name) / 'matrix.json'
        matrix_path.write_text(json.dumps(self.matrix))
        output = Path(self.temp.name) / 'download'
        args = ['download_candidate_bundle.py', '--repository', 'example/core', '--head', self.head,
                '--source', self.source, '--event', 'pull_request', '--matrix', str(matrix_path),
                '--output', str(output), '--timeout', '4800']
        run = dict(id=7, path=WORKFLOW, head_sha=self.head, event='pull_request',
                   status='completed', conclusion='success')

        def download(command, **kwargs):
            self.assertEqual(command[:4], ['gh', 'run', 'download', '7'])
            (output / BUNDLE).write_bytes(self.path.read_bytes())
            return subprocess.CompletedProcess(command, 0)

        with patch('sys.argv', args), patch('download_candidate_bundle.query_runs',
                                           return_value={'workflow_runs': [run]}) as query, \
                patch('download_candidate_bundle.time.monotonic', return_value=100), \
                patch('download_candidate_bundle.subprocess.run', side_effect=download), \
                redirect_stdout(io.StringIO()):
            self.assertEqual(main(), 0)
        query.assert_called_once_with('example/core', self.head, 'pull_request', 4900)
        self.assertEqual((output / BUNDLE).read_bytes(), self.path.read_bytes())
        receipt = (output / 'bundle-source.txt').read_text()
        self.assertIn('head_sha=' + self.head, receipt)
        self.assertIn('core_source_commit=' + self.source, receipt)
        self.assertIn('sha256=' + hashlib.sha256(self.path.read_bytes()).hexdigest(), receipt)

    def test_timeout_above_eighty_minutes_or_nonpositive_is_rejected(self):
        for timeout in ('4801', '0', '-1'):
            with self.subTest(timeout=timeout), \
                    patch('sys.argv', ['download_candidate_bundle.py', '--repository', 'example/core',
                                       '--head', self.head, '--source', self.source,
                                       '--output', str(Path(self.temp.name) / 'unused'), '--timeout', timeout]), \
                    redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                main()
            self.assertEqual(error.exception.code, 2)
        self.assertFalse((Path(self.temp.name) / 'unused').exists())

    def test_master_full_stack_uses_exact_source_upstream_bundle(self):
        workflow = (Path(__file__).resolve().parents[1] / '.github/workflows/paper-26.3-full-stack.yml').read_text()
        self.assertNotIn('  push:\n', workflow)
        self.assertNotIn('elif [[ "$GITHUB_EVENT_NAME" == "push" ]]; then', workflow)
        self.assertIn("  workflow_run:\n    workflows: ['Build SF Addons 1.21.11-26.3 Bundle']\n", workflow)
        self.assertIn('    branches: [master]', workflow)
        self.assertIn("github.event.workflow_run.conclusion == 'success'", workflow)
        self.assertIn("github.event.workflow_run.event == 'push'", workflow)
        self.assertIn('gh run download "$TRIGGER_RUN_ID"', workflow)
        self.assertIn('"$TRIGGER_HEAD_SHA" > bundle/bundle-source.txt', workflow)
        self.assertNotIn("gh release download", workflow.split('elif [[ "$GITHUB_EVENT_NAME" == "workflow_run" ]]; then')[1].split('else', 1)[0])

    def test_full_stack_core_pins_and_verifies_actual_checkout(self):
        workflow = (Path(__file__).resolve().parents[1] / '.github/workflows/paper-26.3-full-stack.yml').read_text()
        core = workflow.split('  build-core:', 1)[1].split('  fetch-bundle:', 1)[0]
        pin = core.index('export SOURCE_COMMIT="$(git rev-parse HEAD)"')
        build = core.index('./gradlew clean shadowJar')
        check = core.index('python3 scripts/verify_release_artifact.py')
        upload = core.index('uses: actions/upload-artifact')
        self.assertLess(pin, build)
        self.assertLess(build, check)
        self.assertLess(check, upload)
        self.assertIn('export SOURCE_DATE_EPOCH="$(git show -s --format=%ct HEAD)"', core)


class CandidatePortableIdentityTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'bundle.zip'
        self.source = '2' * 40
        self.pin = '1' * 40
        self.payload = b'fixture bytes'
        self.matrix = {'addons': [{'repository': 'wickidcow/SF_Test', 'source_commit': self.pin}]}
        self.row = {'repository': 'wickidcow/SF_Test', 'commit': self.pin,
                    'jar': 'SF_Test1.0.jar', 'sha256': hashlib.sha256(self.payload).hexdigest()}

    def write(self, rows=None, extra=()):
        rows = [self.row] if rows is None else rows
        with zipfile.ZipFile(self.path, 'w') as archive:
            archive.writestr('SF_ADDON_MANIFEST.json', json.dumps({'core_source_commit': self.source, 'addons': rows}))
            for row in rows:
                archive.writestr(row['jar'], self.payload)
            for name in extra:
                archive.writestr(name, self.payload)

    def test_valid_pinned_bundle_preserves_bytes(self):
        self.write()
        before = self.path.read_bytes()
        self.assertEqual([self.row], verify_bundle(self.path, self.matrix, self.source)['addons'])
        self.assertEqual(before, self.path.read_bytes())

    def worldedit_fixture(self):
        self.matrix['compatibility'] = {'minecraft_versions': {'minimum': '1.21.11', 'primary': '26.3'}}
        self.matrix['addons'][0]['repository'] = 'wickidcow/WorldEditSlimefun'
        self.row.update(repository='wickidcow/WorldEditSlimefun', version='1.0.7',
                        jar='SF_SFWorldEdit1.0.7_(1.21.11-26.3).jar')

    def test_published_worldedit_range_passes_with_other_plugins(self):
        from verify_published_addon_bundle import valid_public_name
        other = dict(self.row)
        self.worldedit_fixture()
        self.assertTrue(valid_public_name(self.row['jar'], '1.21.11', '26.3'))
        self.matrix['addons'].append({'repository': other['repository'], 'source_commit': self.pin})
        self.write([other, self.row])
        before = self.path.read_bytes()
        self.assertEqual([other, self.row], verify_bundle(self.path, self.matrix, self.source)['addons'])
        self.assertEqual(before, self.path.read_bytes())

    def test_worldedit_range_is_bound_to_matrix_and_version(self):
        self.worldedit_fixture()
        for name in ('SF_SFWorldEdit1.0.7.jar', 'SF_SFWorldEdit1.0.7_1.21.11-26.3.jar',
                     'SF_SFWorldEdit1.0.7_(1.21.11-26.2).jar', 'SF_SFWorldEdit1.0.7_(1.21.1-26.3).jar',
                     'SF_SFWorldEdit1.0.8_(1.21.11-26.3).jar', 'SF_SFWorldEdit1.0.7_(1.21.11-26.3).JAR',
                     'sub/SF_SFWorldEdit1.0.7_(1.21.11-26.3).jar'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'Invalid or duplicate'):
                self.row['jar'] = name
                self.write()
                verify_bundle(self.path, self.matrix, self.source)
        self.worldedit_fixture()
        del self.matrix['compatibility']
        self.write()
        with self.assertRaisesRegex(ValueError, 'Invalid or duplicate'):
            verify_bundle(self.path, self.matrix, self.source)

    def test_worldedit_exception_cannot_be_used_by_other_addons(self):
        for name in ('SF_SFWorldEdit1.0.7_(1.21.11-26.3).jar', 'SF_Test1.0_(1.21.11-26.3).jar',
                     'SF_SFWorldEdit1.0.7.jar'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'Invalid or duplicate'):
                self.row['jar'] = name
                self.write()
                verify_bundle(self.path, self.matrix, self.source)

    def test_missing_or_invalid_pins_fail_closed(self):
        self.write()
        for pin in (None, '', 'master', '1' * 39, 'G' * 40, 'A' * 40, 123):
            with self.subTest(pin=pin), self.assertRaisesRegex(ValueError, 'invalid addon source pin'):
                self.matrix['addons'][0]['source_commit'] = pin
                verify_bundle(self.path, self.matrix, self.source)
        del self.matrix['addons'][0]['source_commit']
        with self.assertRaisesRegex(ValueError, 'invalid addon source pin'):
            verify_bundle(self.path, self.matrix, self.source)

    def test_nonportable_jar_names_fail_closed(self):
        for name in ('../escape.jar', '..\\escape.jar', 'C:escape.jar', 'CON.jar', 'NUL.jar',
                     'SF_Test?.jar', 'SF_Test .jar', 'SF_Test\n.jar', 'SF_Test.JAR'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'Invalid or duplicate plugin JAR name'):
                self.row['jar'] = name
                self.write()
                verify_bundle(self.path, self.matrix, self.source)

    def test_case_insensitive_name_collision_is_rejected(self):
        self.matrix['addons'].append({'repository': 'wickidcow/SF_Other', 'source_commit': self.pin})
        other = dict(self.row, repository='wickidcow/SF_Other', jar=self.row['jar'].lower())
        self.write([self.row, other])
        with self.assertRaisesRegex(ValueError, 'Invalid or duplicate plugin JAR name'):
            verify_bundle(self.path, self.matrix, self.source)

    def test_unlisted_uppercase_jar_is_rejected(self):
        self.write(extra=('Unexpected.JAR',))
        with self.assertRaisesRegex(ValueError, 'Unlisted plugin JAR'):
            verify_bundle(self.path, self.matrix, self.source)


class CandidateMemberTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'bundle.zip'
        self.pin, self.source = '1' * 40, '2' * 40
        self.matrix = {'addons': [{'repository': 'wickidcow/SF_Test', 'source_commit': self.pin}]}
        self.payload = b'fixture bytes'
        self.manifest = {'core_source_commit': self.source, 'addons': [{
            'repository': 'wickidcow/SF_Test', 'commit': self.pin,
            'jar': 'SF_Test1.0.jar', 'sha256': hashlib.sha256(self.payload).hexdigest()}]}

    def write(self, extra=(), jar_info='SF_Test1.0.jar'):
        with zipfile.ZipFile(self.path, 'w') as archive:
            archive.writestr('SF_ADDON_MANIFEST.json', json.dumps(self.manifest))
            archive.writestr(jar_info, self.payload)
            for name in extra:
                archive.writestr(name, self.payload)

    def check(self):
        return verify_bundle(self.path, self.matrix, self.source)

    def test_canonical_metadata(self):
        for extras in ((), ('COMPATIBILITY.txt', 'SHA256SUMS.txt')):
            with self.subTest(extras=extras):
                self.write(extras)
                before = self.path.read_bytes()
                self.assertEqual(self.manifest, self.check())
                self.assertEqual(before, self.path.read_bytes())

    def test_unknown_members(self):
        for name in ('../escape.txt', 'nested/file.txt', '/absolute.txt', 'C:\\escape.txt',
                     'SF_ADDON_MANIFEST.JSON', 'SF_ADDON_MANIFEST.json.', 'SF_Test1.0.jar ',
                     'unexpected.txt', 'unexpected.JAR', 'SF_Test1.0.jar/child', 'nested/'):
            with self.subTest(name=name):
                self.write((name,))
                with self.assertRaises(ValueError):
                    self.check()

    def test_special_file_types(self):
        for mode in (stat.S_IFLNK, stat.S_IFIFO, stat.S_IFDIR, stat.S_IFCHR, stat.S_IFSOCK):
            for name in ('SF_Test1.0.jar', 'COMPATIBILITY.txt'):
                with self.subTest(mode=mode, name=name):
                    member = zipfile.ZipInfo(name)
                    member.create_system = 3
                    member.external_attr = (mode | 0o600) << 16
                    if name.endswith('.jar'):
                        self.write(jar_info=member)
                    else:
                        self.write((member,))
                    with self.assertRaisesRegex(ValueError, 'Non-regular'):
                        self.check()

    def test_dos_directory_bit(self):
        member = zipfile.ZipInfo('COMPATIBILITY.txt')
        member.create_system = 0
        member.external_attr = 0x10
        self.write((member,))
        with self.assertRaisesRegex(ValueError, 'Non-regular'):
            self.check()


if __name__ == '__main__':
    unittest.main(argv=[__file__])
