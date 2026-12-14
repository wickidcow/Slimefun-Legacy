#!/usr/bin/env python3
"""Negative controls for shutdown custody source guard; never mutates real data."""

from pathlib import Path
import unittest

from scripts.verify_enchantment_restart_safety import verify_pending_writer_accounting

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ADataController.java"


def mutate_owned_method(source: str, before: str, after: str) -> str:
    first = "    public int getPendingWriteTaskCount() {"
    following = "    public boolean isShuttingDown() {"
    if source.count(first) != 1 or source.count(following) != 1:
        raise AssertionError("Controller fixture changed before the negative control")
    front, suffix = source.split(first, 1)
    method, back = suffix.split(following, 1)
    if method.count(before) != 1:
        raise AssertionError(f"Mutation target is missing or ambiguous: {before}")
    return front + first + method.replace(before, after, 1) + following + back


class EnchantmentShutdownWriterCountTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = SOURCE.read_text(encoding="utf-8")

    def reject(self, before: str, after: str):
        changed = mutate_owned_method(self.source, before, after)
        with self.assertRaises(SystemExit):
            verify_pending_writer_accounting(changed)

    def test_real_source_passes_strict_shutdown_custody(self):
        verify_pending_writer_accounting(self.source)

    def test_every_write_class_is_mandatory(self):
        for fragment in (
            "scheduledWriteTasks.size()",
            "abortingWriteTasks.size()",
            "genericWriteTasks.size()",
            "endpointWriteFences.size()",
        ):
            with self.subTest(missing=fragment):
                # Zero one executable term without relying on formatting or breaking Java syntax.
                self.reject(fragment, "0")

    def test_write_count_must_stay_under_the_real_admission_monitor(self):
        self.reject("synchronized (writeSubmissionLock)", "synchronized (new Object())")
        self.reject("synchronized (writeSubmissionLock) {", "if (true) {")
        self.reject(
            "synchronized (writeSubmissionLock) {",
            "if (true) { synchronized (writeSubmissionLock) {}",
        )

    def test_duplicate_or_forged_custody_is_not_accepted(self):
        self.reject(
            "+ endpointWriteFences.size();",
            "+ endpointWriteFences.size() + endpointWriteFences.size();",
        )
        self.reject(
            "+ endpointWriteFences.size();",
            "; // + endpointWriteFences.size();",
        )
        self.reject(
            "+ endpointWriteFences.size();",
            "; /* + endpointWriteFences.size(); */",
        )

    def test_wrong_scope_never_passes_as_long_as_expected_comment_remains(self):
        self.reject(
            "return scheduledWriteTasks.size()",
            "return 0; // return scheduledWriteTasks.size()",
        )


if __name__ == "__main__":
    unittest.main()
