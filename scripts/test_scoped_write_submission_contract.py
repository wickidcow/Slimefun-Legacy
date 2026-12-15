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
SUBMISSION = ("private ScopedWriteSubmission submitScopedWrite("
              "ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey, "
              "boolean individualReceipt, EndpointWriteFence admitted)")
LEGACY_SUBMISSION = ("private ScopedWriteSubmission submitScopedWrite("
                     "ScopeKey scopeKey, RecordKey key, Runnable task, "
                     "boolean forceScopeKey, boolean individualReceipt)")
ENQUEUE = "private static ScopedWriteSubmission enqueueWrite("
LEGACY_RECEIPT = ("protected CompletableFuture<Void> scheduleBlockRecordWriteWithReceipt("
                  "ScopeKey scopeKey, RecordKey key, Runnable task)")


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

    def test_legacy_scoped_route_must_delegate_through_guarded_implementation(self):
        route = "return submitScopedWrite(scopeKey, key, task, forceScopeKey, individualReceipt, null);"
        for replacement in (
            "return submitScopedWrite(scopeKey, key, task, forceScopeKey, individualReceipt);",
            "return submitScopedWrite(scopeKey, key, task, forceScopeKey, individualReceipt, fence);",
            "return new ScopedWriteSubmission(CompletableFuture.completedFuture(null), null);",
            "return null;",
        ):
            self.reject(route, replacement, LEGACY_SUBMISSION)

    def test_writer_fence_must_be_checked_once_inside_the_same_submission_monitor(self):
        fence = "requireWriteFenceAdmission(scopeKey, admitted);"
        self.reject(fence, "", SUBMISSION)
        self.reject(fence, fence + " " + fence, SUBMISSION)
        held = ("synchronized (writeSubmissionLock) { checkDestroy(); " + fence
                + " lock.lock(scopeKey);")
        escaped = (fence + " synchronized (writeSubmissionLock) { checkDestroy();"
                   " lock.lock(scopeKey);")
        self.reject(held, escaped, SUBMISSION)

    def test_completion_modes_cannot_be_exchanged(self):
        self.reject("return submitScopedWrite(scopeKey, key, task, forceScopeKey, false).completion();",
                    "return submitScopedWrite(scopeKey, key, task, forceScopeKey, true).completion();")
        self.reject("return submitScopedWrite(scopeKey, key, task, true, true).receipt();",
                    "return submitScopedWrite(scopeKey, key, task, true, false).receipt();")
        self.reject("new ScopedWriteSubmission(receipt.completion(), receipt)",
                    "new ScopedWriteSubmission(queue.getCompletionFuture(), receipt)", ENQUEUE)

    def test_legacy_future_must_adapt_exact_typed_completion(self):
        adapter = "return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, task).completion();"
        for replacement in (
            "return scheduleWriteTaskWithCompletion(scopeKey, key, task, true);",
            "return submitScopedWrite(scopeKey, key, task, true, false).completion();",
            "return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, task)"
            ".outcome().thenApply(ignored -> null);",
            "return CompletableFuture.completedFuture(null);",
            "task.run(); " + adapter,
        ):
            self.reject(adapter, replacement, LEGACY_RECEIPT)

    def test_typed_carrier_keeps_the_same_exact_entry_receipt(self):
        carrier = "new ScopedWriteSubmission(receipt.completion(), receipt)"
        for replacement in (
            "new ScopedWriteSubmission(receipt.completion(), null)",
            "new ScopedWriteSubmission(receipt.outcome().thenApply(ignored -> null), receipt)",
            "new ScopedWriteSubmission(receipt.completion(), "
            "queue.queueBlockRecordWithExecutionReceipt(key, task))",
        ):
            self.reject(carrier, replacement, ENQUEUE)
        self.reject("var receipt = queue.queueBlockRecordWithExecutionReceipt(key, task);",
                    "var receipt = queue.queueBlockRecordWithExecutionReceipt(key, () -> {});", ENQUEUE)

    def test_record_overloads_preserve_their_legacy_and_typed_runnable_routes(self):
        for return_type, method in (
            ("CompletableFuture<Void>", "scheduleBlockRecordWriteWithReceipt"),
            ("BlockRecordWriteReceipt", "scheduleBlockRecordWriteWithExecutionReceipt"),
        ):
            boundary = f"protected {return_type} {method}(ScopeKey scopeKey, RecordKey key, RecordSet data)"
            route = f"return {method}(scopeKey, key, () -> executeRecordWrite(key, data));"
            self.reject(route, f"return {method}(scopeKey, key, () -> {{}});", boundary)
            self.reject(route, "executeRecordWrite(key, data); " + route, boundary)
            self.reject(route, "return scheduleWriteTaskWithCompletion(scopeKey, key, data, true);", boundary)

    def test_untracked_success_is_rejected(self):
        self.reject("return queue.queue(key, task) ? new ScopedWriteSubmission(queue.getCompletionFuture(), null) : null;",
                    "return new ScopedWriteSubmission(CompletableFuture.completedFuture(null), null);", ENQUEUE)
        self.reject("return accepted;", "return new ScopedWriteSubmission(CompletableFuture.completedFuture(null), null);",
                    SUBMISSION)
        self.reject("return completion;", "return new ScopedWriteSubmission(CompletableFuture.completedFuture(null), null);",
                    SUBMISSION)
        self.reject("return completion;", "completion.completion().complete(null); return completion;", SUBMISSION)

    def test_completion_must_be_captured_before_each_executor(self):
        capture = "ScopedWriteSubmission completion = enqueueWrite(queuedTask, key, task, individualReceipt);"
        for executor in ("serialWriteExecutor", "writeExecutor"):
            self.reject(capture, f"{executor}.submit(queuedTask); {capture}", SUBMISSION)

    def test_missing_locks_and_early_unlock_fail(self):
        # Shutdown and completion snapshots also use these locks. Mutate only
        # the submission method whose admission contract the verifier protects.
        boundary = SUBMISSION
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
        self.reject("new ScopedWriteSubmission(receipt.completion(), receipt)",
                    "new ScopedWriteSubmission(queue.getCompletionFuture(), receipt) "
                    "/* new ScopedWriteSubmission(receipt.completion(), receipt) */", ENQUEUE)
        adapter = "return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, task).completion();"
        self.reject(adapter, "return CompletableFuture.completedFuture(null); /* " + adapter + " */", LEGACY_RECEIPT)


if __name__ == "__main__":
    # verify_legacy passes the repository root, not a unittest test selector.
    if len(sys.argv) > 1 and not sys.argv[1].startswith("-"):
        ROOT = Path(sys.argv.pop(1)).resolve()
    unittest.main()
