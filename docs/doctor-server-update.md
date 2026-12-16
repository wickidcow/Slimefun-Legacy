# Server item update

Use this one-time operation on a restored test server first. It requires the Slimefun Doctor permission. Keep the existing addon versions, language and model configuration loaded for both passes. Do not enable database-only maintenance just for this command.

## Automatic one-time repair

On a restored server copy, install the updated Slimefun core while stopped. The English buffer fix for newly generated FluffyMachines items requires the matching updated addon. Keep only one jar per plugin. Retain your existing data and configuration. Allow registration to finish and keep an enabled numeric model map. Back up worlds, databases and plugins together. Pause trading and automation during maintenance. Use the console command

```text
sf doctor update auto
```

This immediately starts one guarded write pass. It needs no prior scan, review TXT or confirmation code. It ignores existing review files, retires the pending preview and never enables ongoing repair. Check `sf doctor update status` to monitor it. Let it finish before stopping the server. Re-running it later is optional.

The automatic pass accepts formatting changes with the same wording, known numeric model corrections, bundled exact historical text pairs and matching FluffyMachines buffer translations. The registered grant and recipe must agree. Unknown wording, owner-bound tomes, Flight Gems, extra plugin state, unknown models and mismatched recipes stay protected. Changed player names are skipped unless indistinguishable from recognized historical presentation. Menu controls with custom instructions are not converted to stock. Keep the before-image journal printed at startup. Writes are individually guarded and the whole pass is not atomic. Offline and deferred owners need a later visit when available. Never use a hand-edited approval to force machine controls or owner-bound items.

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
4. Review each line. The fields are approval, fingerprint, item ID, optional model label, old text and new text. Text lists show custom name, item name and then lore lines. A dash represents an absent name. An equals sign indicates an unchanged field. Formatting or recognized numeric model changes with identical wording default to YES. Different wording, including translations, defaults to NO. Change only the first word. Keep one decision per fingerprint. Duplicate entries or edited descriptions invalidate the review, including on NO lines. Correct the file before retrying confirmation. Leave player names, custom lore and uncertain entries at NO. Approval applies to **every matching variant** regardless of quantity or location, including stacks encountered during confirmation.
5. Use `/sf doctor update confirm <code>` with the scan code within 30 minutes, on the same server session. This consumes one preview. A fresh scan replaces the pending review. Leave the server running until completion. Keep the reported before-image journal under `plugins/Slimefun/backups/resource-pack-doctor/`. It covers individual writes. The pass is not atomic. For recovery, stop normally and restore the consistent full backup.
6. Repeat the scan after a restart. Check protected items, skipped storage, failures and remaining candidates. Compare representative items with a fresh grant and recipe output. Check counts before and after stacking. A clean pass only describes visited storage.

## Scope

Visits online players and ender chests, loaded eligible inventories, drops and frames, saved backpacks and eligible unloaded Slimefun inventory rows. Ordinary bundles and shulkers are traversed up to four levels. Offline player files and unloaded vanilla containers need a later pass when available. Do not force-load the world. QuickShop, private addon stores, unresolved owners and cold caches remain protected. Shop templates and stock require a coordinated shop migration.

Only items with an exact registered Slimefun identity are eligible. Every projected stack must match the fresh item and recipe metadata, with quantity preserved. Only simple name, lore and approved numeric model data can change. Unknown model overrides, other component differences, damage, enchantment differences, charge, private data and ambiguous identities stay protected. This does not change recipes, pack files, language settings, stack size limits or merge slots. A plugin producing different items will need a separate fix.

## Reading the report (test 2)

The menu placeholder count covers only the three reserved Slimefun input, output and background IDs. They are never converted. Other unavailable IDs remain protected. The top ten protected reasons combine live and saved counts for the same ID and reason. Saved stack updates count items within storage, so one saved row can contain multiple updates. Deferrals count encounters and can overlap with other storage statistics.

After a repair, run `/sf doctor update scan` for a fresh comparison. Use `/sf doctor rp status` separately for saved resource-pack checkpoints. A stale pack sync does not undo a completed item update. Retain the journal and check representative items against newly generated ones. Do not reapply the previous confirmation.
