"""Synthetic final-publication pair binding controls."""
import copy
import hashlib
from pathlib import Path
import tempfile
import unittest

from scripts import verify_v84_staged_receipt as gate


class RuntimePairTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.core, self.bundle = root / "core.jar", root / "addons.zip"
        self.core.write_bytes(b"tested core")
        self.bundle.write_bytes(b"tested bundle")
        self.source = "a" * 40
        self.receipt = {"schema": 1, "status": "PASS", "source": self.source,
                        "release_inputs": {role: {"bytes": path.stat().st_size,
                                                  "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
                                           for role, path in (("core", self.core), ("bundle", self.bundle))}}
        for key, status in (("native", "PASS_EXACT_RELEASE_NATIVE_PAIR"), ("full_stack", "PASS")):
            self.receipt[key] = {"schema": 1, "source": self.source, "status": status,
                                 **copy.deepcopy(self.receipt["release_inputs"])}
        self.receipt["live_monitor"] = {"source": self.source, "status": "PASS_EXACT_RELEASE_LIVE_MONITOR",
                                        "core_sha256": self.receipt["release_inputs"]["core"]["sha256"]}

    def verify(self, receipt=None):
        gate.verify_runtime_pair(self.receipt if receipt is None else receipt,
                                 self.source, self.core, self.bundle)

    def test_exact_pair(self):
        self.verify()

    def test_substituted_pair_rejected_even_with_fresh_staging_receipt(self):
        for role, path in (("core", self.core), ("bundle", self.bundle)):
            old = path.read_bytes()
            path.write_bytes(b"x" * len(old))
            with self.subTest(role=role), self.assertRaisesRegex(ValueError, role):
                self.verify()
            path.write_bytes(old)

    def test_wrong_source_or_failed_receipt(self):
        for change in ({"source": "b" * 40}, {"status": "FAIL"}, {"schema": True}, {"schema": 2}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "runtime evidence"):
                self.verify(dict(self.receipt, **change))

    def test_bad_pair_identities(self):
        for change in ({"bytes": True}, {"bytes": 0}, {"sha256": "invalid"}, {"bytes": 1}):
            receipt = copy.deepcopy(self.receipt)
            receipt["release_inputs"]["core"].update(change)
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "core"):
                self.verify(receipt)
        receipt = copy.deepcopy(self.receipt)
        del receipt["release_inputs"]["bundle"]
        with self.assertRaisesRegex(ValueError, "pair identities"):
            self.verify(receipt)

    def test_refreshing_only_the_outer_identity_cannot_replace_tested_bytes(self):
        for role, path in (("core", self.core), ("bundle", self.bundle)):
            old = path.read_bytes()
            replacement = b"x" * len(old)
            path.write_bytes(replacement)
            receipt = copy.deepcopy(self.receipt)
            receipt["release_inputs"][role]["sha256"] = hashlib.sha256(replacement).hexdigest()
            with self.subTest(role=role), self.assertRaisesRegex(ValueError, role):
                self.verify(receipt)
            path.write_bytes(old)

    def test_all_collector_results_must_match_the_pair_and_source(self):
        for key in ("native", "full_stack", "live_monitor"):
            original = self.receipt[key]
            changes = [{"status": "FAIL"}, {"source": "b" * 40}]
            if key == "live_monitor":
                changes.append({"core_sha256": "0" * 64})
            else:
                changes.extend(({"schema": True}, {"schema": 2}))
                for role in ("core", "bundle"):
                    row = original[role]
                    changes.extend(({role: None}, {role: dict(row, sha256="0" * 64)},
                                    {role: dict(row, bytes=float(row["bytes"]))}))
            for change in (None, *changes):
                receipt = copy.deepcopy(self.receipt)
                if change is None:
                    del receipt[key]
                else:
                    receipt[key].update(change)
                with self.subTest(section=key, change=change), self.assertRaisesRegex(ValueError, key):
                    self.verify(receipt)

    def test_symlink_rejected(self):
        target = self.core.with_name("other.jar")
        self.core.rename(target)
        self.core.symlink_to(target)
        with self.assertRaisesRegex(ValueError, "Not a regular release file"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
