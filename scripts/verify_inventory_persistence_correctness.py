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
    """Follow both public completion routes through their shared locked submission."""
    code = scoped_write_code(source)
    aggregate = source_block(code, "protected CompletableFuture<Void> scheduleWriteTaskWithCompletion("
                             "ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey)")
    if aggregate != "return submitScopedWrite(scopeKey, key, task, forceScopeKey, false);":
        raise SystemExit("Inventory persistence correctness failed: aggregate completion route changed")
    individual = source_block(code, "protected CompletableFuture<Void> scheduleBlockRecordWriteWithReceipt("
                              "ScopeKey scopeKey, RecordKey key, Runnable task)")
    require(individual, "if (key.getScope() != DataScope.BLOCK_RECORD) { throw new IllegalArgumentException(",
            "individual receipts refuse compacted child records")
    require(individual, "return submitScopedWrite(scopeKey, key, task, true, true);", "individual receipt route")
    enqueue = source_block(code, "private static CompletableFuture<Void> enqueueWrite(")
    expected = ("if (individualReceipt) { return queue.queueBlockRecordWithReceipt(key, task); } "
                "return queue.queue(key, task) ? queue.getCompletionFuture() : null;")
    if enqueue != expected:
        raise SystemExit("Inventory persistence correctness failed: aggregate and individual enqueue results changed")

    submission = source_block(code, "private CompletableFuture<Void> submitScopedWrite(")
    locked = source_block(submission, "synchronized (writeSubmissionLock)")
    require(locked, "checkDestroy(); lock.lock(scopeKey); try {", "scope lock before shared submission")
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
    capture = "CompletableFuture<Void> completion = enqueueWrite(queuedTask, key, task, individualReceipt);"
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

    storage = compact(
        read(root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/BlockDataController.java")
    )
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
    # The successor must be reserved under the chain monitor BEFORE any
    # continuation can execute inline. Check the revised structure rather
    # than the historical thenCompose-under-monitor implementation.
    chain_start = storage.find("CompletableFuture<Void> chainInventorySave(")
    chain_end = storage.find("private CompletableFuture<Void> persistInventoryStage(", chain_start)
    if chain_start < 0 or chain_end <= chain_start:
        raise SystemExit("Inventory persistence correctness failed: missing save-chain method")
    chain = storage[chain_start:chain_end]
    reservation = "synchronized (inventorySaveChains) { previous = inventorySaveChains.put(chainKey, next); }"
    # Drop comments only for this narrow structure check.
    raw_storage = read(root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/BlockDataController.java")
    uncommented = compact(re.sub(r"//[^\n]*", "", raw_storage))
    chain_start = uncommented.find("CompletableFuture<Void> chainInventorySave(")
    chain_end = uncommented.find("private CompletableFuture<Void> persistInventoryStage(", chain_start)
    chain = uncommented[chain_start:chain_end]
    require(chain, "var next = new CompletableFuture<Void>()", "private successor barrier")
    require(chain, reservation, "atomic per-owner successor reservation without inline stage execution")
    require_before(
        chain,
        reservation,
        "start.thenCompose(ignored -> saveAttempt.get()).whenComplete(",
        "invoke stage outside the chain reservation monitor",
    )
    require(chain, "previous.handle((ignored, failure) -> null)", "failed predecessor permits exact next save")
    require(chain, "inventorySaveChains.remove(chainKey, next)", "remove only the completed successor identity")
    require(chain, "next.complete(null)", "successful database stage releases internal barrier")
    require(chain, "next.completeExceptionally(failure)", "failed database stage releases barrier exceptionally")
    require_before(
        chain,
        "start.thenCompose(ignored -> saveAttempt.get()).whenComplete(",
        "next.complete(null)",
        "internal success follows actual stage completion",
    )
    require_before(
        chain,
        "start.thenCompose(ignored -> saveAttempt.get()).whenComplete(",
        "next.completeExceptionally(failure)",
        "internal failure follows actual stage completion",
    )
    require(chain, "return next.copy()", "external caller cannot complete or cancel the internal barrier")
    forbid(chain, "return next;", "exposed internal successor future")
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
