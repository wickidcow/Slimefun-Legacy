# Server item update

Use this one-time operation on a restored test server first. It requires the Slimefun Doctor permission. Keep the existing addon versions, language and model configuration loaded for both passes. Do not enable database-only maintenance just for this command.

## General Doctor scan and repair

Run `/sf doctor scan` and wait for both phases. The first phase checks existing presentation, block and storage issues. If it finishes without failures, a second batched pass compares reachable stacks with the loaded item definitions, recipe results and enabled mappings in `plugins/Slimefun/item-models.yml`. The scan writes no items and issues no review code. It leaves existing review files alone.

Review the totals and protected reasons. Back up worlds, player data, databases and plugins together. Pause trading and automation. Run `/sf doctor repair confirm` during maintenance. The second phase uses the automatic rules below. It keeps a before-image journal and checks each item again. With all numeric mappings disabled, verified lore and style corrections can still run. Check `/sf doctor update status` for phase two and `/sf doctor status` for pending writes. Run a fresh scan to verify the result.

Doctor never combines stacks or deletes an unknown component to force a match. Different IDs, charge, custom lore, enchantments, private data or a stack limit of one can still keep items separate. Stored IE2 oscillator and mob cards get only a verified numeric correction in this phase. Their target, material and enabled registration must agree. This preserves the generic crafted ID. A guide variant can have a different ID from the crafted item. Missing, disabled and conflicting mappings remain protected.

The second phase skips offline players, unloaded vanilla containers, managed shops and private storage templates. Loaded inventory items, nested containers and saved backpack contents use the existing guarded traversal. Review the separate Networks report and use the relevant storage owner’s commands below. An active migration or live repair can block phase two. Resolve the reported condition before scanning again.

## Automatic one-time repair

On a restored server copy, install the updated Slimefun core while stopped. The English buffer fix for newly generated FluffyMachines items requires the matching updated addon. Keep only one jar per plugin. Retain your existing data and configuration. Allow registration to finish and keep an enabled numeric model map. Back up worlds, databases and plugins together. Pause trading and automation during maintenance. Use the console command

```text
sf doctor update auto
```

This immediately starts one guarded write pass. It needs no prior scan, review TXT or confirmation code. It ignores existing review files, retires the pending preview and never enables ongoing repair. Check `sf doctor update status` to monitor it. Let it finish before stopping the server. Re-running it later is optional.

The automatic pass accepts formatting changes with the same wording, known numeric model corrections, bundled exact historical text pairs and matching FluffyMachines buffer translations. The registered grant and recipe must agree. Unknown wording, owner-bound tomes, Flight Gems, extra plugin state, unknown models and mismatched recipes stay protected. Changed player names are skipped unless indistinguishable from recognized historical presentation. Menu controls with custom instructions are not converted to stock. Keep the before-image journal printed at startup. Writes are individually guarded and the whole pass is not atomic. Offline and deferred owners need a later visit when available. Never use a hand-edited approval to force machine controls or owner-bound items.

## Checking addon storage

Run `sf doctor update scan` to preview eligible repairs. The read-only `sf doctor scan` and `sf doctor rp sync scan` also compare loaded storage templates with registered items. A difference can include custom state that Doctor will protect. Wait for the separate Networks summary as well as the Slimefun result. A missing, skipped or incomplete report leaves coverage unknown.

| Owner | What the scan checks | How to update |
| --- | --- | --- |
| FluffyMachines Barrel and Mini Barrel | Loaded reserve plus actual stacks in output slots 24 and 25. The keyed display contributes no stock. | Use the storage option below. The display, output stacks and reserve must agree. Mini Barrels need their saved capacity. |
| BetterChests SimpleDrawer | A loaded v2 template and its ledger count. The cargo offer mirrors that count. | The storage option requires a paired BetterChests build with the guarded drawer update method. Older builds can only report. |
| BetterChests IE storage unit | A loaded, safe cache with a matching saved balance and marked display. | Inspection only. |
| Networks | Its own Doctor reports loaded Quantum Storage, the drawer catalog and available InfinityExpansion2 templates and buffers. | Use the separate quantum preview below or offline drawer maintenance. IE2 inspection is read-only. |

### Updating barrels and BetterChests drawers

1. Stop transfers, close menus, make a consistent backup and work on a restored copy first. Keep the target chunks loaded. Run `sf doctor update scan` and follow the manual review instructions below.
2. In the **local server console**, use `sf doctor update confirm <code> storage`. This includes ordinary approved inventory changes too. Approval applies only to the block, menu and inventory instances that were scanned. If any are replaced, including during a chunk reload, scan again even if the stock looks identical. A changed template, reserve, output slot or cargo offer also invalidates the affected storage preview. Doctor checks the menu change counter as well. Withdrawing and replacing an identical stack or opening the menu can require a new scan. A save alone does not. Keep transfers paused because direct edits by plugins can bypass this counter. Up to 4,096 candidate owners can be reviewed per pass. Scan again for deferred owners.
3. Alternatively, `sf doctor update auto storage` immediately writes eligible ordinary and storage changes under the narrower automatic rules. It does not create a review. Plain confirmation, `auto`, catch-up and resource-pack sync do not authorize these storage writes.
4. Inspect the loaded owner summaries. Each saved template counts once regardless of quantity. Keep the original item payloads in `items.tsv` and reserve records in `storage.tsv` alongside the full backup. Check failures and deferrals, restart normally and compare the count and a test withdrawal against a fresh item before reopening gameplay. Individual writes can complete before a pass stops.

Private storage checks require supported addon builds on the primary server thread. Folia, busy or unloaded owners, portable payloads, legacy drawer encodings and unknown layouts stay protected. Never force-load a world for this operation.

### Updating Networks Quantum Storage

With Networks 1.0.76, both `networks doctor scan` and `sf doctor scan` report loaded Quantum caches and physical outputs separately, including slot 7 when the reserve is zero. The general repair commands `networks doctor repair confirm` and `sf doctor repair confirm` also request a storage report. Wait for the separate Networks summary. A presentation difference identifies a candidate for review. Private storage changes still require an explicit preview and confirmation.

On this core, `sf doctor repair quantum` accepts the same arguments as `sf doctor update quantum`. Networks also accepts `networks doctor repair quantum` and `networks doctor quantum`. Use one command path at a time because a new preview invalidates the previous token.

`sf doctor scan` checks loaded Quantum displays and physical outputs for IE2 singularities.
The display in slot 4 is an icon. Count the reserve and the physical output in slot 7 once
each. A zero reserve can coexist with a full output. Earlier Networks item reports omitted
that output. A skipped cache or zero bulk candidates cannot establish that the stock matches.
IE2 storage units have their own separate template and buffer report.

Use `/sf doctor identity compare` on an existing sample and a fresh item of the same type.
An item report marked “presentation differs” can include the name, lore or model. A numeric
preview cannot establish which of those fields differs. Keep transfers paused if the stored
display, output or balance is inconsistent. Paired builds can reject an unsettled display
before publishing a live model. This check leaves the final database comparison in place.

Use a Networks build that supports `networks doctor items` and the quantum commands in normal gameplay mode. The scan requires `networks.commands.doctor` or `networks.admin` in addition to Slimefun Doctor access. From the local console after the other scans finish, run `sf doctor update quantum bulk [world]` or `sf doctor update quantum <world> <x> <y> <z>`. Back up first and verify the listed items. Confirm the exact batch with `sf doctor update quantum confirm <token>` within 60 seconds. Networks owns the single-use token, limits a batch to 16 loaded caches and rechecks each owner. Only eligible numeric model corrections apply. Repeat the preview for additional batches. The server update code cannot approve quantum changes.

**Keep transfers paused through a normal restart.** Back up the world, all databases and plugin data together. Record each location, template, count and output buffer before confirming. For a newly placed or recently changed store, let it save and restart normally before previewing.

With this core and Networks 1.0.72, a successful Doctor save of a placed Quantum display also requires database verification. The storage worker compares the saved owner, quantity, void setting, optional capacity, empty input, output and previous display. It can update only the numeric model on the existing display in slot 4. It checks those rows inside the transaction and reads them again after commit. A missing baseline, pending inventory changes, a different byte encoding or a changed owner can stop the batch. Ordinary gameplay saves and transfers are separate.

**After a crash, timeout or failed verification**, keep access and automation paused. A queued save may still finish. Networks updates the live cache before submitting the save, so a failed receipt does not tell you which model survived. Preserve the original backup and logs, restart on a copy and compare the stored item, quantity and output with the recorded values. Run `networks doctor items` and preview the specific location again. If only the old model remains, use a fresh preview and token. If any stock or identity differs, stop and investigate the complete backup. Never refill, refund or replay a quantity based on a missing model. The barrel and drawer journals do not cover Quantum Storage.

After restart, check the same loaded stores individually with the coordinate preview. Compare the count and item metadata with the original record before reopening transfers. If only the intended model change is missing, review a fresh preview before confirming again. If the count or other metadata differs, keep the store idle and investigate on a restored copy. Never add replacement stock based on a missing model.

### Repair an older Quantum template that stopped stacking

This is a separate console operation for a **placed, already loaded** store. It requires the matching Legacy and Networks builds with lore repair support. Translation only changes what players see. Leave it out of storage recovery. An upgrade alone cannot reconstruct formatting already lost from a saved template.

1. Pause automation and player access. Take a matched backup of the stopped world, databases and plugins. Record the reserve, buffered output, settings and item identity. Rehearse on a copy first.
2. Start with no players online. Wait for the store to load normally, with no viewer or input. Keep the original output in place. Run `sf doctor update quantum lore <world> <x> <y> <z>`. This previews one location. With Networks 1.0.76, use `sf doctor repair quantum bulk-lore [world]` to preview up to 16 loaded stores. Review every entry. Each gets its own database read and verified save. The original `bulk` command remains model-only.
3. Compare the ID, location, reserve and output count. If everything agrees, run `sf doctor update quantum confirm <token>` within 60 seconds. Wait for successful save and readback. Keep access paused through a clean restart and check the count and stacking again. For the historical diamond example the total is 16 in reserve plus 64 in the output, with the display counting as zero.
4. If refused, preserve the store. Never replace or top up its output to make a preview pass. If a save is uncertain, follow the failed-verification procedure above before any further changes.

Networks proves that changing only the lore on the existing template would give the exact registered item, recipe result and buffered output. Legacy checks the saved display against the historical flat-color conversion, including its unchanged status lines. An empty buffer, extra metadata, unrecognized formatting or changed stock prevents approval. Only the display slot is eligible for the verified database write. The item count, physical buffers and settings are never repair targets.

On confirmation, Doctor checks the saved owner, chunk, tier, reserve, void setting, optional capacity and both item slots in one asynchronous database read before changing the live template. Unexpected slots, missing output, ambiguous rows and a mismatched balance stop the repair. If the inventory read fails, leave the store paused and compare the saved data with your backup before trying again.

A server upgrade may change the native root `DataVersion`. The old payload must be reproducible byte for byte by changing only that integer back. The write transaction checks the owner, settings, balance and original slot bytes again and verifies the output after commit. The first read does not reserve the store. Keep automation and logins paused through restart. If verification fails after submission, the live display may still be saved at shutdown. Follow the failed-verification procedure above.

## 🧰 Networks drawers

A normal `/sf doctor update scan` previews eligible inventory items. Its totals exclude the private Networks drawer database, even if it finds Networks items in ordinary inventories. A zero candidate count does not establish that drawer templates are current. Neither confirming the scan nor running catch-up grants access to private drawers.

Both paths verify the applied metadata against the approved recipe template at the original stack count before reporting a repair. A refused or mismatched result counts as a failure. Keep the original journal and investigate the failed item before retrying.

Use the **paired core and Networks builds with drawer item updates** on a restored Paper server first. The original 4.1.84 RC2 pair supports numeric drawer sync only. This separate, one-time command operates on shared templates in an existing `plugins/Networks/CargoStorageUnits.db`. It covers placed and portable drawer stock without iterating through every item in a stack.

1. **Stop and back up the whole server together**, including both plugin folders, worlds, databases and sidecar files. Keep players offline. Install both JARs and keep the intended language, addons and enabled model map in place.
2. In `plugins/Networks/config.yml`, set `doctor-maintenance-only: true` inside the existing `database` section. Leave your Expansion setting alone. Start the server and wait for Networks to report maintenance mode.
3. In the local server console run `sf doctor update networks` once. It writes eligible changes without a TXT review. Use `sf doctor update status` to check progress.
4. Wait for **Networks private drawer item update Doctor verified** and successful core completion. The first count measures changed templates. `NOT_TARGET` counts templates excluded during the final check. If either verification is missing, keep gameplay closed.
5. Stop normally, restore `doctor-maintenance-only: false` and restart. Check counts and test a withdrawal against a fresh item before allowing players back. Run `sf doctor update auto catchup` separately in normal mode if you also need ordinary inventories.

Only the automatic rules above apply. Networks independently checks the proposed text and numeric model, the serialized metadata, drawer matches and the stock ledger. Ambiguous matches halt maintenance. Unknown items, sterile maintenance definitions, private state and unrecognized wording stay untouched. This command does not rewrite Quantum Storage, filters, machine menus, QuickShop listings or other plugins’ private storage.

### Interrupted drawer update

Keep both builds, settings, all SQLite files and receipts, `plugins/Networks/doctor-drawer-backups/` and `plugins/Slimefun/backups/resource-pack-doctor/`. Never delete a pending marker. A pass is batched and can commit some changes before stopping. A large database can reach the ten-minute grant limit.

After fixing the cause, restart in maintenance mode and use **`sf doctor update networks resume`** in the local console for an interrupted drawer item update. Use `sf doctor rp status` for a resource-pack operation instead. If the original checkpoint cannot be verified, keep the server closed and restore the full consistent backup on a separate copy before retrying.

## Returning players and naturally loaded storage

Use `sf doctor update auto catchup` to run the automatic pass and request a catch-up window after a successful sweep. Check that the console reports **Catch-up ON** before reopening player access. If the sweep already ran, `sf doctor update catchup` starts just the window. It is independent of resource-pack live repair, and does not require Networks drawer mode. A busy database or a failed sweep prevents automatic activation.

* Players who were offline get a delayed inventory and ender chest visit when they next join while the window is active. Players who joined before activation need a later visit. Player files are never edited offline.
* Existing chunks are visited when loaded by normal gameplay. A chunk can be skipped if it unloads again. The loader never takes a chunk ticket or opens a loot table. Eligible Slimefun block menus get another opportunity after normal database hydration. Managed shops, unsupported private storage, cargo filters and inaccessible inventories are protected.
* Use `sf doctor update status` for queued work, verified updates, deferrals and failures. Queued counts exclude in-flight operations. Watch failures and retain all journals. On standard Paper a rolling average tick time of 45 ms or higher pauses new dispatch. Folia uses the owning schedulers without a global timing assumption. The bounded queues can defer work during bursts. A visit is an opportunity, not a guarantee of complete world coverage.
* Use `sf doctor update off` before other maintenance. This cancels pending activation or stops new catch-up work. It does not undo changes or cancel the initial pass. A clean restart also turns catch-up off. Re-enable with `sf doctor update catchup` if more players or chunks are expected. A player who never joins or a chunk that never loads is untouched.

## Optional manual review

1. Stop the server normally and back up worlds, player files, plugins and databases together. Test the restore. Install only one Slimefun core jar on the copy.
2. Start the copy with trading, player access and automation paused. Check registration and `/sf doctor rp status`. Resolve pending recovery first and disable live pack repair with `/sf doctor rp off` if active.
3. Run `/sf doctor update scan`. Use `/sf doctor update status` while it runs. The scan leaves inventory contents unchanged. The private UTF-8 review file under `plugins/Slimefun/doctor-updates/` can contain player text. Keep it private.
4. Review each line. The fields are approval, fingerprint, item ID, optional model label, old text and new text. Text lists show custom name, item name and then lore lines. A dash represents an absent name. An equals sign indicates an unchanged field. Formatting or recognized numeric model changes with identical wording default to YES. Different wording, including translations, defaults to NO. Change only the first word. Keep one decision per fingerprint. Duplicate entries or edited descriptions invalidate the review, including on NO lines. Correct the file before retrying confirmation. Leave player names, custom lore and uncertain entries at NO. For ordinary inventories, approval applies to **every matching variant** regardless of quantity or location, including stacks encountered during confirmation.
5. Use `/sf doctor update confirm <code>` with the scan code within 30 minutes, on the same server session. This consumes one preview. A fresh scan replaces the pending review. Leave the server running until completion. Keep the reported before-image journal under `plugins/Slimefun/backups/resource-pack-doctor/`. It covers individual writes. The pass is not atomic. For recovery, stop normally and restore the consistent full backup.
6. Repeat the scan after a restart. Check protected items, skipped storage, failures and remaining candidates. Compare representative items with a fresh grant and recipe output. Check counts before and after stacking. A clean pass only describes visited storage.

## Scope

Visits online players and ender chests, loaded eligible inventories, drops and frames, saved backpacks and eligible unloaded Slimefun inventory rows. Ordinary bundles and shulkers are traversed up to four levels. Offline player files and unloaded vanilla containers need a later pass when available. Do not force-load the world. QuickShop, unsupported private addon stores, unresolved owners and cold caches remain protected. Shop templates and stock require a coordinated shop migration.

Only items with an exact registered Slimefun identity are eligible. Every projected stack must match the fresh item and recipe metadata, with quantity preserved. Only simple name, lore and approved numeric model data can change. Unknown model overrides, other component differences, damage, enchantment differences, charge, private data and ambiguous identities stay protected. This does not change recipes, pack files, language settings, stack size limits or merge slots. A plugin producing different items will need a separate fix.

## Reading the report (test 2)

The menu placeholder count covers only the three reserved Slimefun input, output and background IDs. They are never converted. Other unavailable IDs remain protected. The top ten protected reasons combine live and saved counts for the same ID and reason. Saved stack updates count items within storage, so one saved row can contain multiple updates. Deferrals count encounters and can overlap with other storage statistics.

After a repair, run `/sf doctor update scan` for a fresh comparison. Use `/sf doctor rp status` separately for saved resource-pack checkpoints. A stale pack sync does not undo a completed item update. Retain the journal and check representative items against newly generated ones. Do not reapply the previous confirmation.

## Backpacks and embedded containers

`/sf doctor scan` previews item presentation. `/sf doctor rp sync scan` previews model changes against the loaded mapping. Both are read-only. Each stored backpack has its own database UUID. The server pass enumerates those records independently, so a chain of four linked backpacks can be checked without recursively opening links or visiting a cycle forever. A link does not grant ownership of another inventory. On Folia, a backpack held by gameplay is deferred by the global maintenance pass. Close it and retry after gameplay releases it.

Within a slot, Doctor can inspect four layers of ordinary bundles or shulkers. Deeper contents and unresolved loot are left alone. Presentation repairs use detached copies and verify the enclosing item before counting child repairs. A failed child prevents the prepared changes in that container from being published. Keep backups of the profile database together with the world and plugin data. This traversal does not load offline player files, invent missing backpack records or enable new backpack nesting rules.

If Doctor reports `stacked container requires individual inspection`, multiple copies
share one set of contents. Even a custom stack limit can allow this. Doctor leaves the
container and its children untouched. Check the stack with the plugin that created it
before splitting or moving anything. Individual containers in other slots remain eligible.
The item-model cleanup command also leaves private InfinityExpansion2 and FluffyMachines
display records with their storage owners.

The [disposable backpack test](../scripts/runtime/backpack_doctor/README.md) verifies linked records, read-only previews, repair and restart.
