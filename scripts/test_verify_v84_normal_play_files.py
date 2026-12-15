"""Local byte verification controls; no actual server evidence required."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

try:
    from .test_verify_v84_normal_play import fixture
    from .verify_v84_normal_play_files import verify_files
except ImportError:
    from test_verify_v84_normal_play import fixture
    from verify_v84_normal_play_files import verify_files


class EvidenceFilesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        names = ('baseline.jar', 'candidate.jar', 'workload', 'served-pack.zip', 'baseline-evidence',
                 'candidate-evidence', 'positive-control-evidence', 'client-evidence')
        self.pins = {}
        for name in names:
            raw = name.encode() * 19
            (self.root / name).write_bytes(raw)
            self.pins[name] = hashlib.sha256(raw).hexdigest()
        self.receipt = {'lanes': {'baseline': {'raw_evidence_sha256': self.pins['baseline-evidence']},
                                  'candidate': {'raw_evidence_sha256': self.pins['candidate-evidence'],
                                                'new_item': {'client_evidence_sha256': self.pins['client-evidence']}}},
                        'positive_control': {'raw_evidence_sha256': self.pins['positive-control-evidence']}}

    def verify(self):
        return verify_files(self.root, self.receipt, self.pins['candidate.jar'], self.pins['baseline.jar'],
                            self.pins['workload'], self.pins['served-pack.zip'])

    def test_exact_bytes(self):
        self.assertEqual({name: row['sha256'] for name, row in self.verify().items()}, self.pins)

    def test_cli_checks_receipt_and_private_files_together(self):
        data = fixture()
        data['workload_sha256'] = self.pins['workload']
        for name, lane in data['lanes'].items():
            lane.update(core_sha256=self.pins[name + '.jar'], workload_sha256=self.pins['workload'],
                        raw_evidence_sha256=self.pins[name + '-evidence'])
        data['positive_control'].update(core_sha256=self.pins['candidate.jar'],
                                        raw_evidence_sha256=self.pins['positive-control-evidence'])
        item = data['lanes']['candidate']['new_item']
        item.update(served_pack_sha256=self.pins['served-pack.zip'], client_evidence_sha256=self.pins['client-evidence'])
        receipt = self.root / 'receipt.json'
        command = [sys.executable, '-B', str(Path(__file__).with_name('verify_v84_normal_play.py')), str(receipt),
                   '--candidate', self.pins['candidate.jar'], '--baseline', self.pins['baseline.jar'],
                   '--workload', self.pins['workload'], '--served-pack', self.pins['served-pack.zip'],
                   '--item-id', 'TEST_ITEM', '--model', '12']

        def run(*options):
            receipt.write_text(json.dumps(data), encoding='utf-8')
            return subprocess.run([*command, *options], text=True, capture_output=True)

        report = run()
        self.assertEqual(report.returncode, 0, report.stderr)
        self.assertIs(json.loads(report.stdout)['local_evidence_bytes_verified'], False)
        options = ('--evidence-dir', str(self.root))
        report = run(*options)
        self.assertEqual(report.returncode, 0, report.stderr)
        verified = json.loads(report.stdout)
        self.assertIs(verified['local_evidence_bytes_verified'], True)
        self.assertEqual({name: row['sha256'] for name, row in verified['local_evidence_files'].items()}, self.pins)
        (self.root / 'client-evidence').write_bytes(b'changed')
        self.assertNotEqual(run(*options).returncode, 0)
        for name in ('baseline-evidence', 'positive-control-evidence'):
            with self.subTest(name=name):
                item['client_evidence_sha256'] = self.pins[name]
                (self.root / 'client-evidence').write_bytes((self.root / name).read_bytes())
                result = run(*options)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('client evidence', result.stderr)

    def test_each_file_tampered(self):
        for name in self.pins:
            with self.subTest(name=name):
                path = self.root / name
                original = path.read_bytes()
                path.write_bytes(original + b'!')
                with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                    self.verify()
                path.write_bytes(original)

    def test_missing_file(self):
        (self.root / 'client-evidence').unlink()
        with self.assertRaises(FileNotFoundError):
            self.verify()

    def test_empty_file(self):
        (self.root / 'client-evidence').write_bytes(b'')
        with self.assertRaisesRegex(ValueError, 'nonempty regular file'):
            self.verify()

    def test_directory_instead_of_file(self):
        path = self.root / 'client-evidence'
        path.unlink()
        path.mkdir()
        with self.assertRaisesRegex(ValueError, 'nonempty regular file'):
            self.verify()

    def test_symlink_refused(self):
        path = self.root / 'client-evidence'
        target = self.root / 'copy'
        path.rename(target)
        try:
            path.symlink_to(target)
        except OSError:
            self.skipTest('Symlinks unavailable')
        with self.assertRaisesRegex(ValueError, 'Symbolic link refused'):
            self.verify()

    def test_invalid_pin(self):
        self.pins['workload'] = 'not-a-digest'
        with self.assertRaisesRegex(ValueError, 'Invalid evidence pin'):
            self.verify()
