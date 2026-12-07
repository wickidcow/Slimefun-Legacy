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

    controller = compact(
        read(root, "src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ADataController.java")
    )
    require(
        controller,
        "protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(",
        "completion-returning scoped write submission",
    )
    require(
        controller,
        "return queuedTask.getCompletionFuture()",
        "existing queue completion returned while submission lock is held",
    )
    require_before(
        controller,
        "CompletableFuture<Void> completion = queuedTask.getCompletionFuture()",
        "writeExecutor.submit(queuedTask)",
        "new queue completion captured before executor submission",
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
