# InfinityExpansion2 storage recovery

Applies to placed `IE_STORAGE_UNIT_1` through `IE_STORAGE_UNIT_6`. Keep the world and block database in the same backup. Test a restored copy before enabling automation. For a SQLite backup taken while the server is running, use a consistent database snapshot. Copying the main database file alone can omit committed WAL data.

## What the core saves

A unit has three different sources of item counts. Add the reserve (`stored_amount`), input (slot 10) and output (slot 16). Slot 13 identifies the stored item and contributes **zero** to the total. Preserve the item metadata and the `void_excess` setting.

Previously a delayed field write could reach disk while both buffers still held their earlier contents. A transfer starting with 731 in reserve, 11 in input and 37 in output should finish with 715 in reserve and 64 in output. A mixed save leaves 763 instead of 779. With a full output slot the reverse failure can repeat a deposit.

For these units the core groups changed slots and pending reserve settings in a single transaction. It checks the block owner, reads back the changed values and commits on the database worker. Pending saves share the location queue with block lifecycle operations. A later mutation stays dirty after an earlier save succeeds. There are no new tables, keys or commands.

Paper coalesces routine capture requests and schedules up to 16 units per tick, checking a one millisecond budget between units. A single expensive item can take longer. Folia schedules region-owned captures separately. Explicit saves, chunk eviction and shutdown follow their own lifecycle. The existing delayed write interval still applies. A crash can return an older complete save. The transaction covers one placed unit. Player inventories, adjacent machines and other plugins have separate save schedules.

## When a unit is held

The companion IE2 change refuses malformed ledgers, ambiguous templates and cache mismatches. Keep automation and player access away from the affected unit. Preserve its location, original database and logs. Compare with a known consistent backup, including both buffers. Avoid breaking and replacing the block, guessing its identity from the output or manually crediting a shortfall. An older mixed save can look valid. There is no automatic refund or replay.

## Verification on a disposable server

Use the [IE2 recovery fixture](https://github.com/wickidcow/SF_InfinityExpansion2/tree/cf2f6a045dd97438d7d37a4e0f4f164c836d4cb4/scripts/runtime/storage_recovery). Test both partial and full outputs. For an abrupt stop, isolate the seven healthy fixture transfers from the placement phase, pause further transfers and terminate the disposable JVM after the delayed write interval but before autosave. Reopen the database and compare the reserve plus both buffers before allowing further ticks. Confirm the damaged rows never change.

The SQL tests stop separate SQLite processes immediately before and after commit under both WAL and rollback journaling. They also check a corrupt write, stale owner, replay of an identical snapshot and a newer withdrawal while an older save is pending.

## Networks Quantum storage in the v86 development build

The same save boundary covers placed Networks Quantum tiers 0 through 14. The balance is a 64-bit count. Add the reserve, input in slot 1 and output in slot 7 when reconciling actual stock. Slot 4 is the display and contributes zero. Keep the void setting and the optional custom capacity with the unit.

For an ordinary save, core captures pending settings and changed slots together on the owning thread. Before committing, it checks the block owner and reads back the ledger and the entire saved inventory. This also protects an unchanged historical template during a reserve-only withdrawal. Removing a custom capacity requires an explicit change. A failed save leaves the menu dirty for retry. The dedicated Quantum Doctor command still compares the original state and writes only the authorized display correction.

This protection starts with the first consistent checkpoint. A stop before the commit can return the last saved checkpoint. For a suspected older split save, pause transfers and compare a copy of the database and world with a known consistent backup. A matching count alone cannot establish which items were transferred. Neither an automatic replay nor a guessed refund is safe. Transfers across two owners and items in player inventories have separate durability boundaries.
