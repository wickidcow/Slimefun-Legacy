# Portable and placed Quantum Storage in Doctor

Development builds only. Pair this branch with [Networks 8184a5f](https://github.com/wickidcow/SF_NetworksExp/commit/8184a5f4f4b3a65106361bc8ad77b310157ffdc9). The published RC2 pair does not include this integration.

## Testing on a restored server copy

1. Stop the server and make a full backup, including player files, worlds, plugin data and external databases. Install both development builds on an isolated copy. Keep the original backup.
2. Start Networks normally with `database.doctor-maintenance-only: false`. Verify the active item model configuration and registered templates agree. This operation does not install a pack or replace `item-models.yml`.
3. Put a single known portable storage item in a top-level player slot, Ender Chest or loaded ordinary barrel. For placed storage, keep its chunk loaded, wait for the block to tick, pause transfers, empty the input and close the menu. Keep the player online and the inventory still. Record the stored item, count, capacity and settings.
4. During maintenance run `sf doctor update auto` in the console. This runs the usual server-wide automatic update as well. It can change other eligible items. There is no text file to edit. The journal under `plugins/Slimefun/backups/resource-pack-doctor/<operation-id>/items.tsv` contains original items, not a full server backup.
5. Check the completion report and `sf doctor update status`. Restart normally, reconnect and compare the saved contents with the original. Keep backups if anything is deferred or fails. Never clear drawer receipts to force a retry.

## Boundaries

Only the explicit one-time auto pass uses the portable bridge. Neither catch-up nor editable review runs authorize it. No changes to offline player files, unloaded vanilla storage, nested portable items, managed shops or private database drawers are included. Folia is excluded from this bridge pending native validation.

Core supplies the configured numeric model policy. Networks validates the registered owner, single template, aliases, ledger and exact native images. Only the first model number of the stored template can change. Private lore, quantity, owner keys, additional model components and unrelated metadata must survive. Unknown models, ambiguous records, active Item Mover data and unstable images are deferred.

A slot slice yields after a portable item. The disk worker receives serialized originals. On return, Doctor checks the original against the forced journal entry and prepares the change again on the owner thread. A moved item or failed backup cannot authorize a write. If an ownership check fails or throws during publication, Doctor skips the remaining slots on that receipt, even if the inventory becomes available again. A write that Doctor cannot verify receives no repair credit. The separate menu catch-up path also skips the save if a later slot loses ownership after an earlier repair. No performance guarantee is inferred from the synthetic test.

If an inventory setter throws after installing a portable update, Doctor attempts to restore the original only while the slot still holds the exact prepared item. The restore copy must be independent and match the original native bytes. Doctor checks ownership and the slot again after cloning. If a transfer intervenes, Doctor leaves the replacement alone and records a failure. Preserve the backup and inspect the slot before retrying.

### If an ordinary block menu changes during catch-up

Session catch-up keeps the same block menu, inventory and menu generation across scan slices. A replacement needs a fresh visit starting at slot zero. Each slice checks the menu change counter before and after owner checks. A tracked transfer during backup invalidates that slice even if the item count returns to its original value.

If the menu changes while the backup is being written, catch-up reports a deferral and skips the stale edits. If ownership is lost during an edit, Doctor withholds credit and skips the stale save. An earlier edit may still be in memory. Pause transfers and check the live and saved items against the backup before retrying. These checks do not detect every untracked change or authorize catch-up to repair private Networks stock.

## Placed storage

Use normal Networks mode with synchronized machine tickers. Only the one-time auto command can request a change. It processes up to one placed storage per dispatch tick. Doctor never loads a chunk to reach a storage or materializes the stored amount as stacks.

For example, a reserve of 500 and a paid output of 64 represent 564 items. After the update the reserve must still be 500 and the output must still be 64. Check both after a clean restart. Doctor changes only the first model number on a verified template, its display and matching output. It leaves names, lore, capacity, void mode and quantities alone.

Each eligible storage counts once. The journal records original template, display and optional output images with the block key, tier and ledger values. Never give the template or display copies to players. Only the output represents physical items. The backup worker must finish before publication. A different journal receipt, changed model policy, retired cache, changed menu or balance cancels the change. Doctor credits the update only if the save queue acknowledges it while the same menu and recorded change sequence are still current. A queue acknowledgement alone cannot prove durable recovery after a crash.

Core checks the template and display together with any paid output before submitting the backup. All entries must identify the same tier, reserve, capacity and void setting. The template must match the item inspected by the model policy. A different output item or an oversized output stack defers the whole repair. An empty reserve with paid output is valid. For example, 0 in reserve and 64 in output must still total 64 after restart. Networks remains responsible for verifying the live cache, display status and presence or absence of output under its lock.

Doctor also checks the copies it sends to Networks. A change to the first model number can still be wrong if a copy substitutes a different number after approval. Before requesting a backup, Doctor verifies both the retained original and the proposed replacement against their pre-copy native bytes and metadata. After backup it checks a fresh copy of the original before repeating the policy decision. A shared or changed copy defers the update. These three checks add at most six native serializations per placed storage, independent of the reserve. Each source image must fit within 32 KiB.

Doctor checks the copies it receives from Networks before allowing a repair. It takes a private copy of the native bytes before asking for an item clone, up to three images of 32 KiB each. Reuse of a serialization buffer cannot change that evidence. A copy that shares a stack with its source or another row, loses metadata or changes before encoding defers the whole group. This also checks the full paid output count. A copy of 64 items reduced to one could otherwise pass the per-item comparison. No extra images go to the disk worker.

Doctor compares the full paid stack with the template before making a one-item copy. The comparison ignores the count but checks the item type, addon metadata and model components. If making the copy would hide a different tag or flag, Doctor defers the entire group before writing any journal rows. The existing native comparison still checks the one-item copy. This adds no serialization or reserve scan.

Doctor stages the template, display and optional paid output as one group. If their combined encoded journal rows reach 256 KiB, Doctor defers that storage without submitting any of its rows or changing the cache or inventory. This limit counts the encoded identities and payloads, including separators. It does not depend on the reserve quantity. If encoding fails, Doctor discards the partial group and reports a failure. Keep the full backup and review the original metadata. Repeating the command with the same oversized records will defer them again.

Before submitting the group, Doctor decodes each placed backup row and checks the item and its model components against the original. Encoding that copy again must produce identical storage bytes. A mismatch in any row stops the whole group before the cache or paid output can change. Even a harmless change in encoding order can trigger this safeguard. Preserve the backup and investigate on a restored copy. Doctor also compares the decoded row’s native bytes with the private copy from Networks. A serializer that changes the count or metadata while encoding could otherwise pass a round trip of the changed item. This final comparison adds at most one native serialization per row, independent of reserve size. The worker receives the same journal format.

Closed, initialized menus must belong to the exact cached block. Unloaded or unstable owners, externally backed or locked menus, mismatched stock, active viewers and unverified private data stay protected. If a save fails, stop transfers and investigate with the full backup and journal before further writes. Never restore an old reserve on top of later transfers.

### If the cached block or chunk retires

A menu can still appear in the cache after its block or chunk has stopped accepting saves. Doctor checks the same storage owner before editing a placed menu and when saving it. The Networks callback repeats the check after the backup, alongside its own reserve, output and cache checks. A completed backup cannot authorize a retired owner. Defer the repair until the current block and its inventory are fully loaded and stable.

The check uses in-memory state and does not reserve a slot or lock out transfers. If retirement happens after an edit, keep the backup and follow the save failure guidance below. Never copy the old output back into a running machine.

### If Doctor stops during a repair

Doctor binds each placed storage update to its own backup receipt. On the inventory thread it checks that the same run is active and the chunk and menu are still current, both before and after checking the model policy. Networks repeats the guard under its cache lock. Each guard checks the run, chunk, menu, backing inventory, lock and change sequence both before and after the holder and cache lookups. A tracked transfer during either lookup defers the repair even if the slots look unchanged. A stopped run cannot reuse a receipt to retry a deferred update.

Doctor also remembers the menu's inventory generation before Networks prepares the backup. A reset in place or a switch to another inventory and back invalidates that receipt, even when the same 64 items are visible again and the recorded edit count has not changed. This check compares an in-memory token. It adds no slot scans, disk reads or chunk loads. Keep transfers paused and use a fresh backup for a new attempt. A deferred receipt cannot be reused.

If the edit already happened, let the save finish. A late save acknowledgement cannot clear a candidate from a completed report. A review count alone cannot tell you whether the edit reached disk. Preserve the journal and compare the saved reserve, display and paid output on a restored copy before retrying. Do not refund items from the journal.

### If the active backup changes

Keep the backup directory in place throughout the pass. Before another append, the writer checks the previous file length, file identity where available and up to 64 bytes from the end of the last write. Missing or changed evidence stops further appends to that file. Receipts belong to the writer that forced the backup. Reopening the same path cannot authorize an old receipt. Replacing the file does not reset the running writer.

After a worker detects an item journal failure, Doctor refuses outstanding receipts and rechecks the failure flag while publishing each physical or player slot. If the failure becomes visible during a write, Doctor stops the batch and withholds credit for the interrupted slot. A setter that already ran may have changed that slot. Doctor leaves it in place to avoid overwriting a newer transfer.

Placed Quantum Storage also checks the flag during menu ownership validation. If Networks already applied the update, Doctor still submits its save. A detected journal failure by the time of acknowledgement prevents repair credit. These checks read an in-memory flag and do not hold a disk lock across an inventory change.

Stop transfers, preserve the journal and full backup, and reconcile any changes already applied on a restored copy. Do not replay output items. The check is local to one writer and runs during appends. It does not scan the full file, watch for edits after the last append or detect every change between restarts. Reopening still checks for an incomplete final line. A fresh batch must journal the current contents again.

### If the menu changes while a save waits

Doctor saves the exact block menu and Bukkit inventory it inspected. A replacement can appear between a Networks edit and the save request, even when the cached block is still current. Doctor checks both identities before taking the slot snapshot and again after encoding. An empty replacement must never count as a withdrawal, and a new menu cannot inherit credit by reusing the old inventory. A failed check leaves the repair for review. Keep the journal and compare the current owner with the saved data before retrying.

For placed Quantum Storage, Doctor remembers the menu generation before preparing the backup. A reset inside the Networks callback invalidates the save even if the same inventory returns before the callback finishes. Doctor skips the snapshot and withholds credit. The live edit may already have happened. Keep transfers paused and reconcile the reserve and paid output before retrying.

On core `33d0c6f`, a SQLite test simulated a reset between the edit and save request. Doctor accepted the rebuilt menu, deleted the saved row when the rebuilt slot was empty, or overwrote the row when a replacement restored the original inventory with 12 items instead of 37. The regression requires all three stale requests to fail before reading slots, preserves the original bytes after reopening the database and checks that a fresh save still works.

Before queuing a block inventory save, Doctor checks each stack copy against its source and checks the comparison snapshot against the staged contents. A null copy of an occupied slot, a copy that returns the source itself, or a change in material, amount, emptiness or Bukkit-visible metadata stops the save. This leaves the previous database rows intact for that attempt and keeps the menu dirty. Preserve the backup and journal, then reconcile the live inventory before retrying.

Doctor also rejects a contents array shorter than the attached menu or longer than the 54 persisted slots. A missing tail could otherwise delete saved items. Both rounds of copying must produce independent stacks across all slots. Equal items may occupy separate slots. Doctor compares the completed snapshot with both the source and the staged copies before queuing writes. This adds bounded in-memory checks to Doctor saves only.

After encoding the rows, Doctor checks both sets of stacks against the snapshot again. It decodes each occupied row on the inventory owner thread and compares its type, count and Bukkit-visible metadata with the staged item. A mismatch rejects the entire save before any rows enter the queue. This costs at most one extra decode per occupied slot in a Doctor block save, up to 54 slots. Ordinary saves and universal menus are unchanged.

Before queuing the save, Doctor rechecks ownership and reads the attached inventory once more on the owner thread. A direct slot replacement during encoding can leave both the captured array and the menu change sequence unchanged. Doctor compares up to 54 slots with the staged snapshot, excluding preset controls and requiring empty padding beyond the menu. A mismatch stops the save without restoring older items over a transfer. This check cannot detect an untracked edit made after that final read.

SQLite tests inject a missing item, an extra item, a preset control, an item beyond the menu and direct replacements during encoding that change the count or addon capacity. They check that the previous rows survive, the live menu stays dirty and a fresh retry saves the latest bytes after reopening the database.

In a SQLite test on core parent `832401f8`, a simulated faulty serializer saved 1 or 64 items while the menu held 37, or dropped the addon identity and capacity keys. The menu was marked clean. Regression tests now require the original rows to survive, the changed menu to stay dirty and a fresh retry to persist the exact updated bytes. They also cover a changed model and a stack edited during encoding. The tests inject these failures. The behavior of the live Networks serializer still requires separate verification.

A SQLite regression uses two slots holding 37 and 7 diamonds. A faulty provider reused a single mutable copy and the old save wrote 7 to both slots, or 37 to both when reversed. The test checks that rejected saves preserve the prior database rows and leave the live menu dirty. A fresh save with independent copies must preserve each slot's count after reopening the database.

Doctor checks that the same block menu is still attached and its recorded change sequence is unchanged before submitting a queued inventory snapshot. A missing menu, replacement or recorded edit blocks the stale save. A genuinely empty slot in a present menu can still be saved. After submission, the database can still finish writing the earlier snapshot. If a transfer edits the same menu before acknowledgement, Doctor reports `MENU_CHANGED_AT_QUEUE_COMPLETION` and withholds repair credit, even if the amount returns to its original value. A replacement menu or retired block also prevents credit. Newer changes remain dirty for a subsequent save. Doctor does not replay the transfer or refund output.

Doctor also tracks resets of the inventory behind the same block menu. Clearing it in place with `reset(true)`, rebuilding it with `reset(false)` or assigning a different inventory with `setInventory` invalidates a waiting save, even if the original inventory is put back. Assigning the same inventory without a reset is safe. The database worker compares a token without reading live slots.

If a reset happens after submission, a successful write still updates the stored baseline. Doctor withholds credit and leaves the menu's dirty flag alone. In the SQLite regression, a submitted count of 36 can reach disk after a reset. A fresh save must then persist the live count, even when it returns to the original 37 or the slot is now empty. Verify the reserve and output before retrying. These tests use a simulated menu and do not establish crash safety for live Networks storage.

Compare addon metadata as well as item counts. The SQLite regression keeps the same 37 items while changing only a 64-bit addon capacity field. It checks both a save waiting behind an earlier operation and a write already submitted. In the second case the older value can reach disk. The test requires the newer value to stay dirty in memory and checks the exact saved bytes after a fresh save and database reopen. This exercises a simulated menu and the real storage controller. It does not simulate a server crash or a live Networks transfer.

Keep transfers paused and compare the current reserve, output and saved inventory before retrying. A rejected save does not undo a change already made in memory. The check cannot detect edits that bypass menu change tracking or guarantee that the Networks reserve and inventory survive a crash together.

### If storage enters recovery during a save

Doctor checks for unloaded block data, pending removal and inventory recovery holds at the same location before taking a snapshot, before submitting it to the writer and when the writer finishes. A hold can belong to a different inventory at that location. The first two checks prevent submission, including deletion of a stored row for an empty slot. At completion, Doctor can withhold success but cannot cancel an already submitted write. These in-memory checks can miss a hold that starts and ends between checks.

Keep the backup and leave recovery holds in place. Pause transfers and compare the live inventory, cached reserve, paid output and saved data before trying a fresh repair after recovery. Doctor does not automatically retry the rejected snapshot.

Nine controlled cases used an ordinary simulated block menu and a file-backed SQLite database to test the shared Doctor save path. They cover blocked deletions, fresh retries and loss of ownership during a write. The following server results are from earlier builds and do not validate this change with live Networks transfers.

## Placed storage test results

On core parent `dd95acc3`, four MockBukkit cases let an older receipt authorize an edit after a menu rebuild. They cover clearing and refilling the same inventory, restoring its original reference, resetting during the policy check and resetting during the final cache lookup. The regression uses a real BlockMenu and a simulated Networks callback. It requires zero edits in those cases, one edit for an unchanged inventory, a single-use receipt, three journal rows and all 64 paid items intact. The test does not establish live addon or crash recovery behavior.

On `fd115db0`, a simulated encoder reused one byte array for the authorized template and the stored template. The second read erased a one-byte difference and Doctor accepted the group. Doctor now copies the first image before reading the second and rejects missing or empty images. The mismatch test leaves no journal rows or sealable batch. The matching control saves all three rows, including 64 paid items at zero reserve. This tests the core comparison in MockBukkit. It does not establish that a live Networks build reuses buffers.

On core parent `78f08ff5`, three simulated cases admitted inconsistent backups. They changed a paid stack from 64 to one during encoding, altered metadata during encoding, or reused the original byte buffer. Regression tests require refusal of the whole group with no sealable receipt or journal rows. The control checks the exact stored bytes of all 64 paid items at zero reserve. These are MockBukkit cases. The earlier server trials below predate this check.

Local Java 25 builds used the changes to core parent `99901f440fd1e883a53d64facea1e2b6fef443cd` and Networks `8184a5f4f4b3a65106361bc8ad77b310157ffdc9`. Core JAR SHA-256 `3800053e76bca7094e7e4739f942df36cff943f138be10034d67d550de133f5b`. Networks JAR SHA-256 `954e17884580dd1ac90ecd63076ee4858b23021c1254b178510d1a03660c98be`.

- Paper 26.4 build 64 updated 100 eligible placed storages and two portable items. One placed storage with unrelated paid output and one unstable portable item were deferred. All 300 placed journal identities were distinct. A second command made zero changes. Both passes reported zero failures. All 101 placed storages were checked again in a fresh JVM.
- The isolated first pass measured 121 server ticks with median 6.49 ms, 95th percentile 12.98 ms and maximum 41.69 ms. The repeat measured 120 ticks with maximum 23.00 ms. These measurements exclude fixture setup and do not predict TPS on a busy server.
- Paper 26.3 build 277 updated two placed and two portable owners. Both Paper versions preserved the 7,000,000,123 reserve and the output-only case across restart. The tests also rejected a racing withdrawal, changed output, detached cache and mismatched ledger. They used synthetic data without a production addon stack.
- After withdrawing all seven paid units from a zero-reserve storage, a third JVM on each version found zero reserve, empty output and refused another withdrawal. Two local 26.3 startup attempts were killed before the check. A fresh copy of the same saved data passed after freeing workspace memory and lowering the test heap.
- An independent check decoded all 102 sets of placed journal images across the two versions. Output NBT matched the corresponding template byte for byte after accounting for count.

## Earlier portable acceptance evidence

Core base `f9017976f653651406267cc7ad51a50ae6ff2cf1` with this branch's code, Java 25. Local core SHA-256 `6a9fe7cd002ac2ed0b1d6e435e4dde1b904f36e0d780283f778a59c9fc7210d9`. Local Networks SHA-256 `0ac410a2e34476fe63bbe2da2a46d5378efdd37e19469602fee8fe05c30722fd`.

- Paper 26.3 build 277 and 26.4 build 64 each passed 43 initial and 15 restart checks in disposable servers. Each actual auto command repaired two eligible barrel items with zero failures. The unstable owner and unrelated diamonds stayed protected. Tests also covered changing slots, ownership loss, failed journal writes, receipt reuse and invalid metadata.
- A separate Paper 26.4 build 64 run with two non-operator protocol clients checked one portable item per player inventory and Ender Chest, plus the barrel. Six eligible owners were repaired, six exact originals were found in the journal, and all were verified after reconnecting to a fresh JVM.
- These tests used synthetic data and did not load any production world. No client rendering, live TPS, full addon matrix or offline migration was established.
