#!/usr/bin/env python3
"""Verify acknowledgement-aware block and universal inventory persistence."""

from __future__ import annotations

import re
import sys
from pathlib import Path


def read(root: Path, relative: str) -> str:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"Inventory persistence correctness failed: missing file {relative}")
    return path.read_text(encoding="utf-8")


def compact(text: str) -> str:
    return re.sub(r"\s+", " ", text).strip()


def require(text: str, needle: str, label: str) -> None:
    if needle not in text:
        raise SystemExit(f"Inventory persistence correctness failed: missing {label}: {needle}")


def forbid(text: str, needle: str, label: str) -> None:
    if needle in text:
        raise SystemExit(f"Inventory persistence correctness failed: forbidden {label}: {needle}")


def require_before(text: str, first: str, second: str, label: str) -> None:
    first_at = text.find(first)
    second_at = text.find(second)
    if first_at < 0 or second_at < 0 or first_at >= second_at:
        raise SystemExit(
            f"Inventory persistence correctness failed: ordering violation for {label}: "
            f"expected {first!r} before {second!r}"
        )


def verify_reserved_chain(storage: str) -> None:
    """Require serialization without invoking inline continuation under the global monitor."""
    # Match only the actual method, remove line/block comments before inspecting
    # its lexical structure (comments must not satisfy a safety assertion).
    source = re.sub(r"/\*.*?\*/|//[^\n]*", "", storage, flags=re.S)
    chain = re.search(
        r"CompletableFuture<Void>\s+chainInventorySave\s*\([^{}]*\)\s*\{"
        r"(?P<body>.*?)\n\s*\}\s*\n\s*private CompletableFuture<Void> persistInventoryStage",
        source, flags=re.S,
    )
    if chain is None:
        raise SystemExit("Inventory persistence correctness failed: missing reserved-chain method")
    body = compact(chain.group("body"))
    reservation = (
        "var next = new CompletableFuture<Void>(); CompletableFuture<Void> previous; "
        "synchronized (inventorySaveChains) { previous = inventorySaveChains.put(chainKey, next); }"
    )
    require(body, reservation, "reserve successor under monitor before executing a stage")
    predecessor = (
        "CompletableFuture<Void> start = previous == null "
        "? CompletableFuture.completedFuture(null) : previous.handle((ignored, failure) -> null);"
    )
    require(body, predecessor, "serialize behind predecessor even after failed stage")
    stage = "start.thenCompose(ignored -> saveAttempt.get()).whenComplete((ignored, failure) -> {"
    require_before(body, reservation, predecessor, "reserve before constructing predecessor continuation")
    require_before(body, predecessor, stage, "invoke stage outside closed reservation monitor")
    require(body,
            "synchronized (inventorySaveChains) { inventorySaveChains.remove(chainKey, next); }",
            "conditional successor cleanup")
    require_before(body, stage, "next.complete(null)", "successful stage completes internal future")
    require_before(body, stage, "next.completeExceptionally(failure)", "failed stage completes internal future")
    require(body, "return next.copy();", "prevent external cancellation/completion from releasing internal stage")
    forbid(body, "return next;", "expose internal chain future")
    if body.count("saveAttempt.get()") != 1:
        raise SystemExit("Inventory persistence correctness failed: unexpected duplicate save-stage invocation")


def scoped_write_code(source: str) -> str:
    """Normalize executable Java, excluding comments and quoted diagnostic text."""
    tokens = r'//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\''
    source = re.sub(tokens, lambda match: " " if match[0].startswith("/") else '""', source, flags=re.S)
    return re.sub(r"\(\s+", "(", compact(source))


def source_block(source: str, marker: str) -> str:
    """Select one balanced method/lock block in already normalized source."""
    require(source, marker, "scoped write source boundary")
    start = source.find("{", source.index(marker))
    depth = 0
    for index in range(start, len(source)):
        depth += (source[index] == "{") - (source[index] == "}")
        if depth == 0:
            return source[start + 1:index].strip()
    raise SystemExit(f"Inventory persistence correctness failed: unclosed block after {marker}")


def verify_scoped_write_submission(source: str) -> None:
    """Follow aggregate, legacy exact-entry, and typed routes through the same locked submission."""
    code = scoped_write_code(source)
    aggregate = source_block(code, "protected CompletableFuture<Void> scheduleWriteTaskWithCompletion("
                             "ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey)")
    if aggregate != "return submitScopedWrite(scopeKey, key, task, forceScopeKey, false).completion();":
        raise SystemExit("Inventory persistence correctness failed: aggregate completion route changed")
    legacy = source_block(code, "protected CompletableFuture<Void> scheduleBlockRecordWriteWithReceipt("
                          "ScopeKey scopeKey, RecordKey key, Runnable task)")
    if legacy != "return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, task).completion();":
        raise SystemExit("Inventory persistence correctness failed: legacy receipt must adapt typed entry completion")
    individual = source_block(code, "protected BlockRecordWriteReceipt scheduleBlockRecordWriteWithExecutionReceipt("
                              "ScopeKey scopeKey, RecordKey key, Runnable task)")
    require(individual, "if (key.getScope() != DataScope.BLOCK_RECORD) { throw new IllegalArgumentException(",
            "individual receipts refuse compacted child records")
    expected_individual = ("if (key.getScope() != DataScope.BLOCK_RECORD) { throw new IllegalArgumentException(\"\"); } "
                           "return submitScopedWrite(scopeKey, key, task, true, true).receipt();")
    if individual != expected_individual:
        raise SystemExit("Inventory persistence correctness failed: typed receipt must use exact-entry submission")
    for return_type, method in (
        ("CompletableFuture<Void>", "scheduleBlockRecordWriteWithReceipt"),
        ("BlockRecordWriteReceipt", "scheduleBlockRecordWriteWithExecutionReceipt"),
    ):
        record_route = source_block(code, f"protected {return_type} {method}("
                                    "ScopeKey scopeKey, RecordKey key, RecordSet data)")
        if record_route != f"return {method}(scopeKey, key, () -> executeRecordWrite(key, data));":
            raise SystemExit(f"Inventory persistence correctness failed: record data bypasses {method} runnable route")
    require(code, "private record ScopedWriteSubmission(CompletableFuture<Void> completion, "
            "BlockRecordWriteReceipt receipt) {}", "shared completion and typed receipt carrier")
    enqueue = source_block(code, "private static ScopedWriteSubmission enqueueWrite(")
    expected = ("if (individualReceipt) { var receipt = queue.queueBlockRecordWithExecutionReceipt(key, task); "
                "return receipt == null ? null : new ScopedWriteSubmission(receipt.completion(), receipt); } "
                "return queue.queue(key, task) ? new ScopedWriteSubmission(queue.getCompletionFuture(), null) : null;")
    if enqueue != expected:
        raise SystemExit("Inventory persistence correctness failed: exact entry receipt and queue completion were mixed")

    # There are now two overloads: the legacy entry delegates without changing
    # receipt semantics; the six-argument implementation owns exact endpoint
    # fencing and both queue registration locks. Inspecting the first overload
    # alone would miss the real admission boundary.
    legacy_marker = ("private ScopedWriteSubmission submitScopedWrite("
                     "ScopeKey scopeKey, RecordKey key, Runnable task, "
                     "boolean forceScopeKey, boolean individualReceipt)")
    legacy_dispatch = source_block(code, legacy_marker)
    if legacy_dispatch != (
        "return submitScopedWrite(scopeKey, key, task, forceScopeKey, individualReceipt, null);"
    ):
        raise SystemExit("Inventory persistence correctness failed: legacy route bypasses guarded admission")
    scoped_marker = ("private ScopedWriteSubmission submitScopedWrite("
                     "ScopeKey scopeKey, RecordKey key, Runnable task, "
                     "boolean forceScopeKey, boolean individualReceipt, EndpointWriteFence admitted)")
    submission = source_block(code, scoped_marker)
    locked = source_block(submission, "synchronized (writeSubmissionLock)")
    require(
        locked,
        "checkDestroy(); requireWriteFenceAdmission(scopeKey, admitted); lock.lock(scopeKey); try {",
        "endpoint fence verified under write submission monitor before scoped lock",
    )
    if submission.count("requireWriteFenceAdmission(scopeKey, admitted);") != 1:
        raise SystemExit("Inventory persistence correctness failed: duplicate or missing fence admission")
    require(locked, "} finally { lock.unlock(scopeKey); }", "scope lock released only after submission")
    scoped = source_block(locked, "try {")
    require(scoped, "var queuedTask = scheduledWriteTasks.get(scopeKey)", "registered scope lookup")
    require(scoped, "if (queuedTask == null && scopeKey != scopeToUse) { "
            "queuedTask = scheduledWriteTasks.get(scopeToUse); }", "record-scope queue fallback")
    accepting = source_block(scoped, "if (queuedTask != null)")
    require(accepting, "var accepted = enqueueWrite(queuedTask, key, task, individualReceipt); "
            "if (accepted != null) { return accepted; }", "existing queue completion returned under both locks")
    require(source_block(scoped, "protected void onSuccess()"),
            "scheduledWriteTasks.remove(scopeToUse, this);", "completed queue removes only its own registration")
    capture = "ScopedWriteSubmission completion = enqueueWrite(queuedTask, key, task, individualReceipt);"
    registration = "scheduledWriteTasks.put(scopeToUse, queuedTask);"
    require_before(scoped, capture, registration, "capture exact completion before queue publication")
    for executor in ("serialWriteExecutor", "writeExecutor"):
        submit = f"{executor}.submit(queuedTask)"
        require_before(scoped, capture, submit, f"capture completion before {executor} admission")
        require_before(scoped, registration, submit, f"publish queue before {executor} admission")
        require_before(scoped, submit, "return completion;", f"return captured completion after {executor} admission")
    rejected = source_block(scoped, "catch (RejectedExecutionException failure)")
    remove = "scheduledWriteTasks.remove(scopeToUse, queuedTask);"
    require_before(rejected, remove, "queuedTask.abort();", "rejected queue removed by identity before abort")
    require_before(rejected, "queuedTask.abort();", "throw failure;", "rejected queue aborted before original failure")
    require(rejected, "writeFailureObserved = true; lastShutdownClean = false;", "rejected writes mark shutdown unclean")
    if re.findall(r"\breturn\s+([^;]+);", submission) != ["accepted", "completion"]:
        raise SystemExit("Inventory persistence correctness failed: scoped submission has an untracked return")
    for path in (individual, submission):
        forbid(path, "CompletableFuture.completedFuture(", "unconditional scoped write success")
        forbid(path, ".complete(null)", "acknowledgement before write execution")


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()

    menu = compact(
        read(root, "src/main/java/me/mrCookieSlime/Slimefun/api/inventory/DirtyChestMenu.java")
    )
    require(menu, "private long changeSequence = 1", "monotonic menu change sequence")
    require(menu, "private long acknowledgedChangeSequence", "menu acknowledgement sequence")
    require(menu, "public synchronized long captureChangeSequence()", "captured menu save token")
    require(menu, "public synchronized void acknowledgeChanges(long persistedSequence)", "menu persistence acknowledgement")
    require(menu, "changes = (int) Math.max(0L, (long) changes - newlyAcknowledged)", "later mutations remain dirty")

    block_menu = compact(
        read(root, "src/main/java/me/mrCookieSlime/Slimefun/api/inventory/BlockMenu.java")
    )
    require(block_menu, "saveBlockInventory(blockData)", "BlockMenu controller persistence handoff")
    forbid(block_menu, "changes = 0", "pre-persistence BlockMenu clean acknowledgement")

    verify_scoped_write_submission(
        read(root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ADataController.java")
    )

    storage_source = read(
        root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/BlockDataController.java"
    )
    storage = compact(storage_source)
    require(storage, "private final Map<String, CompletableFuture<Void>> inventorySaveChains", "per-inventory save chains")
    require(storage, "private final Set<String> uncertainInventoryBaselines", "failed inventory baseline marker")
    require(storage, "public CompletableFuture<Void> saveBlockInventoryAsync", "async block inventory save")
    require(storage, "public CompletableFuture<Void> saveUniversalInventoryAsync", "async universal inventory save")
    require(storage, "ItemStack[] contents = copyInventoryContents(", "immutable inventory content copy")
    require_before(
        storage,
        "long changeSequence = menu == null ? 0L : menu.captureChangeSequence()",
        "ItemStack[] contents = copyInventoryContents(",
        "dirty token captured before inventory staging",
    )
    require(
        storage,
        "Map<Integer, InventoryWrite> stagedWrites = stageInventoryWrites(",
        "caller-thread inventory serialization staging",
    )
    require(
        storage,
        "data.put(FieldKey.INVENTORY_ITEM, item)",
        "ItemStack serialization before async save chain",
    )
    verify_reserved_chain(storage_source)
    require(storage, "InvSnapshot acknowledged = invSnapshots.get(snapshotKey)", "last acknowledged snapshot baseline")
    require(
        storage,
        "scheduleDeleteTaskWithCompletion(scopeKey, write.key(), true)",
        "delete write completion tracking",
    )
    require(
        storage,
        "scheduleWriteTaskWithCompletion(scopeKey, write.key(), write.data(), true)",
        "set write completion tracking",
    )
    require(
        storage,
        "CompletableFuture<Void> batch = CompletableFuture.allOf(",
        "exact inventory write batch barrier",
    )
    require(
        storage,
        "if (failure == null) { acknowledgeInventoryStage(",
        "inventory acknowledgement only on successful batch",
    )
    require(
        storage,
        "uncertainInventoryBaselines.contains(snapshotKey) ? new HashSet<>(stagedWrites.keySet())",
        "failed inventory baseline forces every staged slot to reconcile",
    )
    require(storage, "int size = 54", "full legal chest inventory staging range")
    require(
        storage,
        "contents == null || slot >= contents.length ? null : contents[slot]",
        "higher slots staged as explicit deletes after menu shrink",
    )
    require(
        storage,
        "ItemStack item = snapshotInventoryItem(inv, slot)",
        "delayed inventory writes snapshot the live slot before serialization",
    )
    require(
        storage,
        "return item == null ? null : item.clone()",
        "delayed inventory slot snapshot clones the ItemStack",
    )
    require(
        storage,
        "if (item == null || item.isEmpty())",
        "delayed inventory writes delete Paper-empty stacks",
    )
    require(storage, "StoredInventoryReader.read(", "complete stored inventory decode")
    require(storage, "private final Set<String> incompleteInventoryLoads", "incomplete read save guard")
    require(storage, "requireCompleteInventoryLoad(snapshotKey)", "queued write read-safety guard")
    forbid(storage, "uncertainInventoryBaselines.add(blockData.getKey())", "corrupt block read reconciliation")
    forbid(storage, "uncertainInventoryBaselines.add(uniData.getKey())", "corrupt universal read reconciliation")
    require(
        storage,
        "invSnapshots.remove(snapshotKey)",
        "failed inventory batch invalidates acknowledged snapshot",
    )
    require(
        storage,
        "uncertainInventoryBaselines.add(snapshotKey)",
        "failed inventory batch marks persisted baseline uncertain",
    )
    require(
        storage,
        "uncertainInventoryBaselines.remove(snapshotKey)",
        "successful inventory batch clears uncertain baseline",
    )
    require(
        storage,
        "menu.acknowledgeChanges(changeSequence)",
        "menu dirty token acknowledged after persistence",
    )
    require_before(
        storage,
        "awaitInventorySaveChains()",
        "super.shutdown()",
        "inventory save chains drain before controller shutdown gate",
    )
    forbid(
        storage,
        "lastSave = invSnapshots.put(",
        "snapshot advancement before database completion",
    )
    forbid(
        storage,
        "changed.forEach(slot -> scheduleDelayedBlockInvUpdate",
        "mutable delayed block-inventory save handoff",
    )
    forbid(
        storage,
        "changed.forEach(slot -> scheduleDelayedUniversalInvUpdate",
        "mutable delayed universal-inventory save handoff",
    )

    backup = compact(
        read(root, "src/main/java/io/github/thebusybiscuit/slimefun4/core/services/BackupService.java")
    )
    require(backup, "Files.createDirectories(directory.toPath())", "shutdown backup directory creation")
    require(
        backup,
        'candidate.getName().endsWith(".zip")',
        "shutdown backup ZIP-only retention listing",
    )
    require(
        backup,
        'matches("^\\\\d{4}-\\\\d{2}-\\\\d{2}-\\\\d{2}-\\\\d{2}\\\\.zip$")',
        "timestamped ZIP retention matcher",
    )
    require(
        backup,
        "for (int i = MAX_BACKUPS; i < matchedBackups.size(); i++)",
        "backup retention ceiling enforcement",
    )
    require(
        backup,
        "Files.deleteIfExists(matchedBackups.get(i).toPath())",
        "old backup deletion after newest-first ordering",
    )

    data_utils = compact(
        read(root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/util/DataUtils.java")
    )
    require(
        data_utils,
        "itemStack.isEmpty()",
        "Paper-native ItemStack emptiness guard before serialization",
    )
    require(
        data_utils,
        'if (isEmptyItemStack(itemStack) || isPaperEmptyItemSerializationFailure(e))',
        "native empty-stack serialization race normalization",
    )
    require(
        data_utils,
        '"Empty itemstack cannot be serialized".equals(exception.getMessage())',
        "exact Paper empty-stack exception signature",
    )

    print("Inventory persistence correctness verification passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
