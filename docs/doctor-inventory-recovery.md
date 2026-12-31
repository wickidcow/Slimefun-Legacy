# Doctor: existing-item upgrades and inventory recovery

## Owner workflow

The Minecraft 1.21.11 runtime floor is not an age limit on saved Slimefun items. Keep the original world, player data, plugin data and matching addon registrations. Do not recreate items from guide templates, change item IDs, regenerate backpack UUIDs or delete an unreadable inventory to make an upgrade appear successful.

Before testing an upgrade, stop the server and make a consistent backup of its worlds/player data, Slimefun and addon data, configurations and database. For external databases, use a consistent database backup as well; a copy of a live SQLite main file alone may omit pending journal/WAL state. Perform the initial upgrade on a disposable server copy with the exact candidate and addon versions. Run only one Slimefun implementation at a time.

Start with these diagnostic commands:

```text
/sf doctor status
/sf doctor storage status
/sf doctor storage recovery
/sf doctor upgrade scan
```

After the read-only scan reports completion, inspect its proposed upgrade routes:

```text
/sf doctor upgrade plan
/sf doctor upgrade providers
/sf doctor addons
```

The existing upgrade workflow distinguishes legacy-ID mappings, same-ID schemas, placed machines and persisted formats. A diagnostic scan is not authorization to rewrite every item. Only use an exact provider's supported repair/execute command with the fresh fingerprint produced by its scan. A missing provider or unknown item ID is not permission to guess a replacement or erase its payload. Restoring the matching addon/preset may be the appropriate remedy; the report cannot determine that from an identity alone.

`/sf doctor repair confirm` is the existing presentation-repair route. It repairs eligible names/lore; it is not a universal decoder repair, recovery-hold reset, forced migration retry or replacement for a missing addon. Resource-pack/model cleanup is a separate explicit operation and is not requested by these diagnostic commands.

## New recovery report

`/sf doctor storage recovery [page]` reports current block, universal and backpack load holds and pending universal migration identities. It requires `slimefun.command.doctor` before collecting identity information. Summary warnings also appear in the standard Doctor and storage-status views, and tab completion includes `recovery`.

The report is read-only. It does not read database records, resolve/load worlds or chunks, retry migrations, create destination IDs, clear guards, touch items or produce repair-authorizing fingerprints. It shows at most 200 sampled entries, 20 per page. Counts include all observed entries but may overlap: a source can have both a load hold and a pending migration. The snapshot is detached and immutable; it is not an atomic view across controllers. In-flight loads may appear, and separate page requests can observe different live states.

Owner keys are retained exactly in the snapshot. Only displayed copies are sanitized for color/control/Unicode line-separator characters and shortened for bounded chat output. A shortened display is not an executable identifier. Consult the original console failure for full details. Missing storage controllers are reported as unavailable, not as an empty healthy report. An empty memory report is not a scan or certification of historical world data.

## Check saved storage and orphaned backpacks

Run `/sf doctor storage recovery scan` with `slimefun.command.doctor`. This separate read-only scan runs on the database read executors and includes saved records in unloaded chunks. It neither loads worlds nor changes items. Run it off peak on a large server. Only one scan runs at a time. Each scope reports totals and up to ten sanitized examples. Use exact keys from the backup when planning a recovery.

- For Networks Quantum tiers 0–14 and InfinityExpansion2 (IE2) storage units 1–6 it checks the reserve, tier capacity, optional Quantum limit, void flag and missing display. For a positive IE2 reserve it checks the count and typed private marker of the native display. Legacy encodings and displays over 1 MiB go to manual review. Doctor checks physical input and output rows even at zero reserve. Duplicate slots and rows with null, empty or oversized payloads need review. An absent buffer row is normal. A completely uninitialized unit is allowed.
- For backpacks it checks saved profiles against players and inventory rows in both directions. It finds orphaned slots even when the parent is missing and reports duplicate, missing or out-of-range slot numbers. Doctor checks every stored backpack ID, including nested ones, without following player items or opening backpacks. A saved item row needs review if its payload is null, empty or larger than 1 MiB. Unused slots have no rows. Use the links scan to check whether items within the size limit decode successfully. A missing physical backpack item, a UUID with no remaining rows, or a broken link inside an item requires separate investigation.
- Pending saves can affect the findings. These counts cannot prove a lost transfer. Check the addon hold messages and use `/sf doctor storage recovery` for current load holds. For unreadable backpack items see the separate quarantine procedure below.

### Trace missing backpack links

Use `/sf doctor storage recovery links` when the profile scan is clean but a backpack cannot open, or before recovering a transfer involving a bag. It requires `slimefun.command.doctor`. This read-only pass is more expensive than `scan`. Run it off peak, pause movement and allow pending saves to finish. It reads saved slots through the database controllers, including storage in unloaded chunks. It does not open bags, load chunks, migrate items or clear holds.

The pass reads the saved backpack inventory, Networks Quantum slots 1, 4 and 7, and IE2 slots 10, 13 and 16. It compares the UUID and owner in each item with the saved profile, and resolves historical lore by owner **and** backpack number. It can locate a reference to a missing profile even after all inventory rows for that profile have disappeared. A malformed or overflowing backpack number cannot resolve to another bag. Conflicting owner tags and ambiguous profiles require manual review. A reference alone cannot reconstruct missing contents.

- If more than one block record claims a storage location, Doctor reports the location once. It inspects each saved buffer and display once, even if both Quantum and IE2 claim the same block. The conflicting rows can identify a missing backpack but cannot prove stock or a duplicate. Check every record at that location against the same backup.
- An invalid storage slot number also prevents Doctor from trusting the unit's stock. Ordinary storage saves reject slots outside 0–53 and damaged values that a database driver could round or truncate. Leave the rows intact for review.
- The structural scan checks every saved backpack slot number, including slots between the first and last. It reports duplicate profiles and missing or ambiguous player records even for empty bags. A unique, valid empty bag is healthy.
- Doctor still inspects the identities in orphaned, duplicate and out-of-range backpack slots. If it cannot verify the parent, owner record, size or slot, the row cannot establish a second copy or a nesting path. Check the structural scan and the saved rows before attempting any repair.
- A bag can be referenced even when it has no slot rows. Doctor checks the target's size and requires one matching player record before counting a link from another backpack, a Quantum reserve or an IE2 buffer. A damaged profile can still conflict with a historical owner and number. Keep both records for review.
- Four linked backpack profiles are supported. A fifth layer or a cycle is reported for review. The graph uses saved IDs and does not open the same inventory recursively. A cycle can also prevent the depth of its descendants from being established.
- Within each row, the scan checks up to four levels of bundles and container snapshots and a budget of 512 nonempty items. It reports unresolved loot, deeper contents, oversized rows above 1 MiB, unreadable items and unverified legacy object streams. Native SF2 items and Base64-wrapped SF2 items can be inspected.
- Only the top-level item in IE2 display slot 13 can use its private display marker as evidence of the reserve. If the marker appears in a Quantum display, a physical buffer, a backpack or a nested item, Doctor reports the slot and still inspects the identities. The marked item and its contents establish neither physical copies nor nesting paths. Keep the item intact for review.
- References include templates. A zero, duplicated, unreadable or over-capacity reserve supplies no physical copy. Doctor also withholds the reserve if the display slot is duplicated, the void setting is missing or invalid, or a Quantum limit is ambiguous. Physical buffers are checked independently. If several rows claim one physical slot, their identities remain visible but none establishes an extra copy. The displayed stack size cannot multiply the reserve. A positive IE2 display needs its private marker and exactly one template item. Unverified displays can still reveal a missing link. An occupied display represents the reserve once, independently of physical input and output slots. Repeated references are evidence to investigate, never authorization to delete items.
- Counts cover saved sources only. Player inventories, loose items, portable addon databases and unsaved changes are outside this pass. A single row may have several findings. Chat shows up to ten examples with sanitized keys and slot paths.

Before migrating declared item IDs inside saved bags, take a stopped backup and run `/sf doctor migrate schemas storage backpacks scan` on a test copy. Doctor defers cached inventories and excludes slots without a verified player, backpack number and size. Resolve those findings separately. The confirmation fingerprint is single-use. Confirming a plan checks the same owner and original bytes for every selected slot. One SQL transaction updates only those existing slots and reads them back before committing. If the outcome is uncertain, stop transfers and compare the saved rows with the backup before considering another scan.

If a reference is missing, retain the containing stack and its complete metadata. Check both reports against a stopped backup. Generic presentation and model repairs defer malformed bindings on recognized backpacks and leave private IE2 and Fluffy displays to the owner-specific update paths. Do not issue a second backpack to compensate for an unresolved link.

### Prepare an offline SQLite recovery copy

1. Pause transfers and stop the server. Retain the complete world, player data, addon data and databases together. Use consistent, standalone SQLite **copies** with no pending journal or WAL. Never remove a journal to make a copy pass. The tool expects the standard unprefixed schema. For MySQL use a separate restored environment and database-specific recovery.
2. Identify a trusted checkpoint from the same server just before the incident. Verify the affected owners, actual item types, slot contents and quantities independently. For a transfer, rule out intervening player, hopper, voiding, machine and third-party inventory changes. If any other movement could explain the difference, stop. Even a perfect match on one side cannot prove the transfer took place.
3. Preview one of the following operations from the repository root using Python 3.10 or newer. Quote the full locations. The first file is the affected copy and the second is the trusted checkpoint. Add `--plain` only if both block databases use plain settings.

```sh
python3 scripts/doctor_storage_recovery.py current/block-storage.db before/block-storage.db \
  --pair 'world;12:64:15' 'world;13:64:15'
python3 scripts/doctor_storage_recovery.py current/block-storage.db before/block-storage.db \
  --unit 'world;13:64:15'
python3 scripts/doctor_storage_recovery.py current/profile.db before/profile.db \
  --chain '2d40ff02-5c1d-4cf6-bc31-aafecef310fa' \
  --blocks current/block-storage.db before/block-storage.db
python3 scripts/doctor_storage_recovery.py current/profile.db before/profile.db \
  --backpack '2d40ff02-5c1d-4cf6-bc31-aafecef310fa' 'f7f1ce79-13f7-47e2-a53a-0015413f95e8'
```

Doctor checks stored stack counts against any explicit `minecraft:max_stack_size` component. Check the material's normal stack limit separately if that component is absent. A malformed limit or an overfull stack stops recovery.

**Backpack profiles**

- A container with unresolved loot cannot prove a parent or block link. Doctor keeps the reference visible when checking for conflicts. Leave the container closed and review the two snapshots before attempting recovery.
- Each parent slot used as evidence must contain exactly one saved row in each snapshot. If an ordinary item and a backpack share a damaged slot, preserve both rows for manual review. The same check applies to block references when you supply block snapshots.

- The saved backpack number and its owner's counter must be whole numbers from 0 to 2,147,483,647. Both owner counters must cover the number in the checkpoint. SQLite can store larger values that Legacy cannot read. If either copy fails this check, compare the owner with a trusted backup. Do not reset or renumber backpacks.
- Existing bags can retain the last valid number. If a loaded counter is negative or has reached the maximum, Legacy refuses to bind a new bag and leaves the item unchanged. If the player profile became unavailable while naming the bag, retry after the profile loads.
- When tracing backpack links, Doctor requires every `minecraft:container` entry to have a unique integer slot from 0 through 255 within its own container. Two entries for one slot could hide a backpack link when the container loads. Bundle contents are ordered lists and have no slot field.
- Start with `--chain` and one known backpack UUID. Doctor follows saved links in both directions, including links inside bundles and container items. It reports the number of profiles checked, the deepest backpack layer and each proposed insert with its owner, number, parent slot, parent item hash and surviving slot count. Check the whole tree, including siblings. The outer backpack is layer one. A fifth layer stops recovery.
- Use `--backpack` to name the missing profiles explicitly. Include every missing profile in each selected tree. Both modes restore only missing profiles in one transaction. They preserve all existing profiles, UUIDs and item bytes. Every orphan slot must match the checkpoint byte for byte. An empty inventory qualifies only if it was also empty before and its original parent link survives.
- Doctor checks every saved backpack inventory in both copies for competing references. An unreadable item anywhere in those inventories can block recovery. A changed or stacked link, conflicting owner or number, ambiguous legacy reference, duplicate or cycle requires manual review. Never issue a replacement bag or remove orphan slots to make a check pass.
- Add `--blocks CURRENT_BLOCKS CHECKPOINT_BLOCKS` to either backpack mode to check the matching block databases from the same two stops. Doctor scans all saved block inventory rows for competing references, including bags in bundles or container items. A nested bag must have no block reference. A single unchanged reference to the outer bag is reported with its location, slot and hash. A changed block, unreadable item, duplicate link or reference in a Networks Quantum or InfinityExpansion2 unit stops recovery for review. Doctor never writes to the block databases during backpack recovery.
- If `block_snapshots_checked` is false, check block storage separately. Always check player inventories, dropped items, unsaved changes and third-party stores before restoring access. The absence of a saved reference cannot establish that a bag is unique across the server.

**Networks Quantum Storage and InfinityExpansion2 storage units**

- IE2 uses a barrier as its empty menu icon. A marked barrier cannot establish a positive reserve, even when the marker has the expected type. Doctor leaves a zero-balance placeholder alone. Offline recovery also rejects air, cave air and void air as physical items.

- `--unit` can restore a missing private display from the checkpoint only when it is the sole change, the reserve is positive and unchanged, and the physical output still matches the template. Check the unchanged output hash and zero balance difference. The tool never replaces an occupied display in this mode. An input alone cannot prove the stored item type.
- `--unit` can also restore one missing or malformed ledger setting when the entire inventory and every other setting match. A readable, different nonnegative quantity blocks recovery even if it exceeds capacity. Doctor recognizes Base64 balances with or without the final padding accepted by Java. An unreadable balance cannot establish how much stock was present. Verify the quantity independently before confirming.
- `--pair` takes Quantum first and IE2 second in either transfer direction. It stages a rollback of a single reserve or input/output change on exactly one side. A Quantum reserve change may also update its generated counter. Inspect balances, fields and slot hashes. A null hash means no slot row. A positive `current_minus_checkpoint` means the affected copy has extra stock. A negative value means it has less. A one-sided difference alone cannot establish that an interrupted transfer caused it.

Recovery checks the pending input even if it is identical in both snapshots. A readable unrelated deposit can stay in place. Private display markers, unreadable inputs and items that require separate container recovery block automatic staging. A link inside a private IE2 display cannot establish a parent or block root for the selected backpack tree. Unrelated private displays do not block other trees.

Storage checks read native SF2 items, including Base64-wrapped records. They compare typed fields including data version, material, Slimefun ID and custom metadata, excluding the stack count and verified display decorations. Quantum status lines must match the checkpoint ledger and IE2 requires its typed display marker. For a transfer, both display templates and each changed physical stack must agree. Unknown formats and backpack or container payloads require manual review. The offline tool never deserializes legacy Java objects. Run a new preview after an upgrade because previous confirmation codes expire.

4. If the preview and independent evidence agree, repeat the same command with `--confirm FULL_FINGERPRINT --output NEW_FILE.db`. The fingerprint binds every input copy, including both block snapshots when supplied, and the selected scope. The tool refuses an existing output. It checks foreign keys, verifies the selected records inside a transaction and reopens the new database to check it again. It never installs the file.
5. Test the candidate with matching world and plugin copies on an isolated server. Check every affected inventory, count input, reserve and output on both sides, inspect nested contents and restart again. Retain the original files. Do not install a stale copy after the production server has resumed accepting changes.

## Recovering an affected inventory

Retain the backup and original records. Identify the exact failure from the console and the relevant addon/preset/ID from the report. Use an applicable supported repair or restore an intact copy while the server is stopped; do not modify the live database alongside running inventory writes. Then use normal complete loading to revalidate the inventory. The existing loader releases its own hold only after that load succeeds. There is no force-clear action for load guards.

### Removed dependency: quarantine unreadable backpack rows

If a backpack is held because Minecraft itself can no longer deserialize one or more stored items after a datapack, mod or plugin registry entry was permanently removed, restoring the exact missing dependency remains the preferred recovery. When that is impossible and the server owner explicitly accepts losing only the unreadable item rows, Doctor provides a narrowly scoped destructive lane:

```text
/sf doctor storage backpacks scan <backpack-uuid>
/sf doctor storage backpacks quarantine <backpack-uuid> <full-fingerprint>
```

The scan reads the stored backpack profile and rows directly without publishing a partial inventory or populating the gameplay cache. It reports every row that fails the same basic slot/payload/usability checks used by the normal backpack reader. Its SHA-256 fingerprint covers the complete stored backpack inventory state, including healthy rows, so unrelated storage changes invalidate the authorization.

Quarantine is allowed only while the backpack still has an incomplete-load hold, is not cached/live and has no active backpack save chain. Execution re-scans first and requires the exact fingerprint. Before deleting anything, it writes the exact raw payload of every targeted unreadable row to `data-storage/Slimefun/recovery/backpacks/` as a ZIP containing a manifest and one binary entry per slot. If the archive cannot be written, no row is deleted. Only the unreadable inventory rows are removed; the backpack profile, UUID, owner, name, size and healthy rows are retained.

The load hold is intentionally not cleared by quarantine. Retry normal loading afterwards and verify `/sf doctor storage recovery`. The existing loader releases the hold only after the remaining backpack contents decode completely. A newly exposed unreadable row requires a new scan and new fingerprint.

For a pending universal migration, record both source and destination IDs. An ambiguous acknowledgement may mean the transaction already committed. Do not remove one side or allocate a new destination. Existing retry logic retains and verifies the same destination identity. Queue-idle/clean-shutdown status alone does not prove that every held inventory recovered.

On the test copy, compare original amounts, typed persistent data, ownership/backpack identities, stored contents, and machine behavior after clean shutdown and restart. Keep real historical-world upgrade evidence separate from fresh fixtures and from plugin-switch tests. Direct rollback to another fork requires an exact-build round trip; native-format overlap with Gugu does not certify an entire world, and the inspected United reader's older format remains a separate compatibility boundary.

## Implementation and verified pre-promotion evidence

This batch adds bounded immutable recovery snapshots to the existing controllers and a permission-gated Adventure component report. It does not change load/save/migration behavior, item IDs, research, recipes, codec output, schema, migration defaults, world data or addon implementations. No production compatibility suppression or dependency allowlist was expanded.

Run [36754557052](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/36754557052) passed the full real Java 25/Gradle build and source invariants. Its downloaded archive SHA-256, actual JUnit XML and ten formatted Java blob hashes were checked independently. The new snapshot suite passed 12 tests, the command suite passed 10, and the existing 10 controller-read cases passed with added hold/recovery assertions. The full report had 465 entries, 464 reported passing, one pre-existing historical-database-fixture skip, no failures/errors. As in the baseline, one passing entry is an empty external-database factory, not external database execution. The explicit javac deprecation/removal report was 0/0.

Tests cover permission-before-capture, invalid arguments, bounded/deterministic sampling, immutable views, raw identity retention, sanitization, component messages, incomplete-vs-unavailable status, unchanged pending UUID/acknowledgement fields, and hold disappearance only after the existing full-load recovery succeeds. They do not certify live Folia interleavings or arbitrary historic worlds.

Artifact `11115723389`, SHA-256 `eda87ec89b11d8aa23799ab4e0412cbf9f80cb4e517cbe710f30e302f91c5b47`. The first attempt was correctly rejected for a new Dough formatting import. The code was changed to native Adventure components, and the dependency guard was retained unchanged. Ten tested Java files and this owner guide are promoted; temporary validation workflow/transport files are excluded. Normal PR checks must independently validate the resulting candidate, including the concurrent master guide-folder fix. No merge or official release is implied by the isolated result.
