# Server item update (test build)

Use this one-time operation on a restored test server first. It requires the Slimefun Doctor permission. Keep the existing addon versions, language and model configuration loaded for both passes. Do not enable database-only maintenance just for this command.

## Automatic one-time repair

On a restored server copy, replace the old Slimefun core and FluffyMachines jars with the paired test builds while stopped. Keep only one jar per plugin. Retain your existing data and configuration. Allow registration to finish and keep an enabled numeric model map. Back up worlds, databases and plugins together. Pause trading and automation during maintenance. Use the console command

```text
sf doctor update auto
```

This immediately starts one guarded write pass. It needs no prior scan, review TXT or confirmation code. It ignores existing review files, retires the pending preview and never enables ongoing repair. Check `sf doctor update status` to monitor it. Let it finish before stopping the server. Re-running it later is optional.

The automatic pass accepts formatting changes with the same wording, known numeric model corrections, bundled exact historical text pairs and matching FluffyMachines buffer translations. The registered grant and recipe must agree. Unknown wording, owner-bound tomes, Flight Gems, extra plugin state, unknown models and mismatched recipes stay protected. Changed player names are skipped unless indistinguishable from recognized historical presentation. Menu controls with custom instructions are not converted to stock. Keep the before-image journal printed at startup. Writes are individually guarded and the whole pass is not atomic. Offline and deferred owners need a later visit when available. Never use a hand-edited approval to force machine controls or owner-bound items.

## Optional manual review

1. Stop the server normally and back up worlds, player files, plugins and databases together. Test the restore. Install only one Slimefun core jar on the copy.
2. Start the copy with trading, player access and automation paused. Check registration and `/sf doctor rp status`. Resolve pending recovery first and disable live pack repair with `/sf doctor rp off` if active.
3. Run `/sf doctor update scan`. Use `/sf doctor update status` while it runs. The scan leaves inventory contents unchanged. The private UTF-8 review file under `plugins/Slimefun/doctor-updates/` can contain player text. Keep it private.
4. Review each line. The fields are approval, fingerprint, item ID, optional model label, old text and new text. Text lists show custom name, item name and then lore lines. A dash represents an absent name. An equals sign indicates an unchanged field. Formatting or recognized numeric model changes with identical wording default to YES. Different wording, including translations, defaults to NO. Change only the first word. Leave player names, custom lore and uncertain entries at NO. Approval applies to **every matching variant** regardless of quantity or location, including stacks encountered during confirmation.
5. Use `/sf doctor update confirm <code>` with the scan code within 30 minutes, on the same server session. This consumes one preview. A fresh scan replaces the pending review. Leave the server running until completion. Keep the reported before-image journal under `plugins/Slimefun/backups/resource-pack-doctor/`. It covers individual writes. The pass is not atomic. For recovery, stop normally and restore the consistent full backup.
6. Repeat the scan after a restart. Check protected items, skipped storage, failures and remaining candidates. Compare representative items with a fresh grant and recipe output. Check counts before and after stacking. A clean pass only describes visited storage.

## Scope

Visits online players and ender chests, loaded eligible inventories, drops and frames, saved backpacks and eligible unloaded Slimefun inventory rows. Ordinary bundles and shulkers are traversed up to four levels. Offline player files and unloaded vanilla containers need a later pass when available. Do not force-load the world. QuickShop, private addon stores, unresolved owners and cold caches remain protected. Shop templates and stock require a coordinated shop migration.

Only items with an exact registered Slimefun identity are eligible. Every projected stack must match the fresh item and recipe metadata, with quantity preserved. Only simple name, lore and approved numeric model data can change. Unknown model overrides, other component differences, damage, enchantment differences, charge, private data and ambiguous identities stay protected. This does not change recipes, pack files, language settings, stack size limits or merge slots. A plugin producing different items will need a separate fix.

## Reading the report (test 2)

The menu placeholder count covers only the three reserved Slimefun input, output and background IDs. They are never converted. Other unavailable IDs remain protected. The top ten protected reasons combine live and saved counts for the same ID and reason. Saved stack updates count items within storage, so one saved row can contain multiple updates. Deferrals count encounters and can overlap with other storage statistics.

After a repair, run `/sf doctor update scan` for a fresh comparison. Use `/sf doctor rp status` separately for saved resource-pack checkpoints. A stale pack sync does not undo a completed item update. Retain the journal and check representative items against newly generated ones. Do not reapply the previous confirmation.
