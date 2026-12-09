#!/usr/bin/env python3
"""Negative controls for the shared scoped-write source guard; no production mutations."""

from pathlib import Path
import sys
import unittest

if __package__:
    from . import verify_container_storage_correctness as container
    from . import verify_inventory_persistence_correctness as inventory
else:
    import verify_container_storage_correctness as container
    import verify_inventory_persistence_correctness as inventory

ROOT = Path(__file__).resolve().parents[1]
CONTROLLER = "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ADataController.java"


class ScopedWriteSubmissionContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = inventory.scoped_write_code((ROOT / CONTROLLER).read_text(encoding="utf-8"))

    def reject(self, before, after, boundary=None):
        target = self.source if boundary is None else inventory.source_block(self.source, boundary)
        self.assertIn(before, target, "The negative control must still match actual source")
        mutation = target.replace(before, after, 1)
        if boundary is None:
            changed = mutation
        else:
            self.assertEqual(self.source.count(target), 1, "The mutation must select exactly one method body")
            changed = self.source.replace(target, mutation, 1)
        for verifier in (inventory.verify_scoped_write_submission, container.verify_scoped_write_submission):
            with self.subTest(verifier=verifier.__module__, mutation=before):
                with self.assertRaises(SystemExit):
                    verifier(changed)

    def test_actual_controller_and_shared_guard_pass(self):
        self.assertIs(inventory.verify_scoped_write_submission, container.verify_scoped_write_submission)
        inventory.verify_scoped_write_submission(self.source)

    def test_completion_modes_cannot_be_exchanged(self):
        self.reject("return submitScopedWrite(scopeKey, key, task, forceScopeKey, false);",
                    "return submitScopedWrite(scopeKey, key, task, forceScopeKey, true);")
        self.reject("return submitScopedWrite(scopeKey, key, task, true, true);",
                    "return submitScopedWrite(scopeKey, key, task, true, false);")
        self.reject("return queue.queueBlockRecordWithReceipt(key, task);",
                    "queue.queueBlockRecordWithReceipt(key, task); return queue.getCompletionFuture();")

    def test_untracked_success_is_rejected(self):
        self.reject("return queue.queue(key, task) ? queue.getCompletionFuture() : null;",
                    "return CompletableFuture.completedFuture(null);")
        self.reject("return accepted;", "return CompletableFuture.completedFuture(null);")
        self.reject("return completion;", "return CompletableFuture.completedFuture(null);")
        self.reject("return completion;", "completion.complete(null); return completion;")

    def test_completion_must_be_captured_before_each_executor(self):
        capture = "CompletableFuture<Void> completion = enqueueWrite(queuedTask, key, task, individualReceipt);"
        for executor in ("serialWriteExecutor", "writeExecutor"):
            self.reject(capture, f"{executor}.submit(queuedTask); {capture}")

    def test_missing_locks_and_early_unlock_fail(self):
        # Shutdown and completion snapshots also use these locks. Mutate only
        # the submission method whose admission contract the verifier protects.
        boundary = "private CompletableFuture<Void> submitScopedWrite("
        self.reject("synchronized (writeSubmissionLock)", "synchronized (new Object())", boundary)
        self.reject("lock.lock(scopeKey);", "", boundary)
        self.reject("lock.lock(scopeKey); try {", "lock.lock(scopeKey); lock.unlock(scopeKey); try {", boundary)

    def test_rejection_cleanup_keeps_exact_queue_identity_and_failure(self):
        cleanup = ("scheduledWriteTasks.remove(scopeToUse, queuedTask); queuedTask.abort(); "
                   "writeFailureObserved = true; lastShutdownClean = false; throw failure;")
        self.reject(cleanup, cleanup.replace("remove(scopeToUse, queuedTask)", "remove(scopeToUse)"))
        self.reject(cleanup, cleanup.replace("queuedTask.abort(); ", ""))
        self.reject(cleanup, cleanup.replace("throw failure;", "return completion;"))
        self.reject(cleanup, cleanup.replace("writeFailureObserved = true; lastShutdownClean = false; ", ""))
        self.reject(cleanup, "queuedTask.abort(); " + cleanup.replace("queuedTask.abort(); ", ""))

    def test_individual_receipt_rejects_compacted_child_records(self):
        self.reject("if (key.getScope() != DataScope.BLOCK_RECORD)", "if (false)")

    def test_comments_cannot_supply_missing_executable_guard(self):
        self.reject("return queue.queueBlockRecordWithReceipt(key, task);",
                    "return queue.getCompletionFuture(); /* return queue.queueBlockRecordWithReceipt(key, task); */")


if __name__ == "__main__":
    # verify_legacy passes the repository root, not a unittest test selector.
    if len(sys.argv) > 1 and not sys.argv[1].startswith("-"):
        ROOT = Path(sys.argv.pop(1)).resolve()
    unittest.main()
