# Optional resource-pack support

Slimefun Legacy supports custom item model IDs independently from resource-pack delivery. Legacy-specific delivery settings live in `configSFLAddons.yml`.

For the exact native Doctor test matrix, reproduction steps and remaining validation
limits, see [resource-pack Doctor validation](resource-pack-doctor-validation.md).

## Enable Slimefun textures

> [!IMPORTANT]
> **Back up your server first.** Include the worlds, player data, plugin files, original `plugins/Slimefun/item-models.yml` and all databases. Test restoration on a disposable copy with separate databases and economy data. A Doctor journal covers affected items only. A full rollback requires the matching worlds, files and databases together.

1. Get the Java pack for your Slimefun version. For v84, the player pack is `SlimefunLegacyRPv2.zip`. Keep the configuration archive `SlimefunRP-item-models-yml.zip` on the server.
2. Open `plugins/Slimefun/configSFLAddons.yml`. Edit the existing `resource-pack` section. Leave the unrelated top-level `enabled` switch alone.

   | Who sends the pack? | Settings under `resource-pack` |
   | --- | --- |
   | Slimefun Legacy | Set `ownership-mode: legacy`, `enabled: true` and `url` to the matching direct Java ZIP. If set, `sha1` must match that exact ZIP. |
   | ItemsAdder, Oraxen or another pack manager | Set `ownership-mode: external` and `enabled: false`. Merge the matching assets and model definitions into the combined pack, rebuild it and distribute it through that manager. |

3. Restart normally, reconnect and accept the pack. [Check a new item and an existing copy](#do-i-need-to-update-item-modelsyml). Fresh servers and artwork-only updates need no server-wide repair.
4. If existing stacks need new model numbers, choose [sync](#sync-existing-inventories-with-item-modelsyml) or [refresh](#v84-numeric-texture-refresh). Use only one workflow for the v84 numeric pack. Skip older `item-models enable-pack` instructions in saved configuration comments. The `rp install` command is for the separate identity-based pack.

## Default behavior

Resource-pack delivery is **disabled by default**. Slimefun Legacy does not upload, host, download or force a resource pack unless a server owner explicitly enables the external sender in `plugins/Slimefun/configSFLAddons.yml`. The resource-pack section is independent of the top-level Curiosities/additions `enabled` switch.

This is intentional for servers that already use ItemsAdder, Oraxen, a proxy-level pack, or their own server resource-pack workflow.

```yaml
resource-pack:
  ownership-mode: auto
  enabled: false
  # RECOMMENDED (GitHub): https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip
  url: 'https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip'
  sha1: ''
  required: false
  prompt: 'Slimefun Legacy resource pack'
```

When `enabled` is `false`, Slimefun Legacy sends no pack request at all. The **recommended** URL is the latest Slimefun Legacy resource-pack release at `https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip`.

The retired Modrinth default is no longer recommended. On upgrade, known retired built-in URLs (including the old Modrinth URL) are rewritten in `configSFLAddons.yml` to the recommended GitHub release URL. Any SHA-1 associated with a retired pack is cleared during that rewrite so Minecraft does not validate the replacement ZIP against an obsolete checksum. Custom HTTP(S) pack URLs are preserved.

Minecraft changed the item-model resource-pack format substantially in the modern 1.21.x line. A pack built for an older item-model layout can load successfully while still showing vanilla, missing, or misplaced guide/item visuals. Packs that select numeric models must match the server's configured `item-models.yml` values.

## Client pack vs. server model map

For packs that select numeric models, these two separate files must stay synchronized:

- **Player/client download:** `https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip`
- **Server mapping:** `plugins/Slimefun/item-models.yml`

Minecraft clients receive only the ZIP. The YAML is never sent as the resource pack; Slimefun reads it on the server and applies the matching model IDs to item stacks.

Starting with v4.1.84, **genuinely fresh installations initialize the bundled numeric model IDs automatically**, including guide and UI mappings. This is done before templates are constructed, and only when there is no prior Slimefun configuration or storage evidence. Entries without a bundled mapping remain `0`. On existing installations, missing mappings still default to `0`, even if `item-models.yml` was deleted, and all existing saved zero and non-zero values are preserved. Pack delivery remains a separate opt-in; enabling the sender never changes model metadata on an established server. Fresh servers do not need Doctor to adopt the bundled numeric map before creating items.

Resource packs can instead match an item's existing `slimefun:slimefun_item` identity using modern client component predicates. Such a pack does not require model-number adoption or a saved-item conversion. This requires a compatible pack and client; it does not retroactively fix mismatched metadata already on items. The companion pack preview must pass its own client testing before a stable release.

### Do I need to update item-models.yml?

**Only change the file if an enabled model number is missing or differs from the number your pack expects.** Compare a newly crafted Slimefun item with an older copy of the same item using the updated pack.

- **Both look correct.** Keep the file and skip Doctor. Artwork changes with unchanged numbers only require distributing the updated pack.
- **Only the old copy looks wrong.** Keep the file. For a server-wide repair, [sync existing inventories](#sync-existing-inventories-with-item-modelsyml).
- **The new copy looks wrong too.** Check that the client loaded the intended pack, including any combined ItemsAdder pack. Compare the affected entry in `plugins/Slimefun/item-models.yml` with the pack's assignment. Doctor cannot supply missing artwork.

For the official v84 pack, the matching map is inside `SlimefunRP-item-models-yml.zip`. A custom pack can use different numbers. Back up your file and merge only the assignments you intend to change. Preserve deliberate zeros. Restart normally after editing the YAML, then check a new item again before running a server-wide sync.

If you want Doctor to prepare the official v84 mappings for you, keep the original file and follow [numeric refresh](#v84-numeric-texture-refresh). Refresh can enable zero mappings. Choose this path only when adopting the paired pack.

## Versioned config safety notes

`configSFLAddons.yml` now has its own independent `config-version`. This is a configuration-schema version, not the Slimefun Legacy plugin version.

Normal plugin updates do **not** rewrite the file on every start. When the config schema itself changes, Legacy performs a one-time migration, advances `config-version`, and can inject new operator notes without repeatedly replacing the server owner's file.

Config version 1 added the resource-pack safety guide directly above the `resource-pack:` section. Config version 2 adds an explicit `resource-pack.ownership-mode` so Doctor can distinguish who is expected to deliver Slimefun textures without guessing from the sender toggle.

The supported ownership modes are:

- `auto` — backwards-compatible behavior; infer delivery from `resource-pack.enabled`.
- `legacy` — Slimefun Legacy owns delivery of the configured official/custom ZIP.
- `external` — ItemsAdder, Oraxen, a proxy, server-level pack system, or another combined-pack manager owns delivery.
- `none` — the server explicitly declares that no Slimefun-textured pack is intended.

Changing ownership never rewrites `item-models.yml` or stored ItemStacks. `external` deliberately supports **Legacy sender OFF + Slimefun mappings ON**. `none` may cause Doctor to recommend reviewing unused bundled mappings, but cleanup remains a separate confirmed Doctor action.

Disabling `resource-pack.enabled` only disables Legacy's sender. It does not rewrite `item-models.yml` and does not strip CustomModelData from stored items. This is important for servers that stop using Legacy's sender but continue serving the matching models through ItemsAdder, Oraxen, a proxy pack, or another combined-pack manager.

## External pack delivery

To let Slimefun Legacy add an externally hosted pack on player join:

1. Make sure the hosted pack supports the Minecraft client generation used by your players.
2. For numeric packs, make sure the Slimefun model IDs match `plugins/Slimefun/item-models.yml`. A compatible identity-based pack can read existing Slimefun IDs with mappings left at zero.
3. Set `resource-pack.enabled` to `true`.
4. Leave `resource-pack.url` at the included Slimefun Legacy GitHub release URL, or replace it with another direct HTTP(S) ZIP URL.
5. Set `resource-pack.sha1` to the 40-character SHA-1 of that exact ZIP when possible.
6. Leave `required: false` unless the server should reject players who decline the pack.
7. Restart the server or reload the Slimefun configuration through the supported server workflow.

Slimefun Legacy uses Minecraft's additive resource-pack API so an explicitly enabled Slimefun pack can coexist with another server pack rather than replacing it. The implementation targets the modern API available on Minecraft 1.21.11+ / current Paper server lines.

## ItemsAdder servers

If ItemsAdder already builds and sends the server's combined pack, declare external ownership:

```yaml
resource-pack:
  ownership-mode: external
  enabled: false
```

The Slimefun item-model mappings can still be used. ItemsAdder can include the matching models/textures in its generated pack while Slimefun Legacy supplies the configured model value on the item's modern custom-model-data component. Alternatively, merge compatible identity-based item definitions into the combined pack without adopting numeric mappings. Multiple packs that override the same vanilla item definition still require a deliberate merge.

## Modern CustomModelData compatibility

Slimefun's existing `item-models.yml` format intentionally remains numeric for addon compatibility. On modern Paper/Minecraft, Slimefun Legacy stores that number as the **first float** in the custom-model-data component, which is the platform-defined equivalent of the old integer CustomModelData value.

This preserves existing Slimefun/addon numeric mappings while avoiding the deprecated integer item-meta API. Additional component floats, flags, strings, and colors supplied by other integrations are preserved.

## Guide and UI textures

The guide is not a separate rendering engine. Guide buttons are ordinary item stacks with Slimefun IDs such as:

- `_UI_BACKGROUND`
- `_UI_BACK`
- `_UI_MENU`
- `_UI_SEARCH`
- `_UI_WIKI`
- `_UI_PREVIOUS_ACTIVE` / `_UI_PREVIOUS_INACTIVE`
- `_UI_NEXT_ACTIVE` / `_UI_NEXT_INACTIVE`

Guide books use the existing `slimefun:slimefun_guide_mode` persistent key; `SLIMEFUN_GUIDE` is their numeric texture-mapping name. An identity-based pack should recognize both `SURVIVAL_MODE` and `CHEAT_MODE` using that key.

If the selected pack relies only on numeric models, zero mappings do not select those guide textures. A compatible identity-based pack can select them without numeric model data. Copying numbers from a different pack can make the wrong model appear in a guide slot; preserve an existing working mapping unless deliberately changing pack ownership.

## Paxel model compatibility

The established Slimefun resource-pack mapping uses model ID `2201302` for the FluffyMachines Paxel. Slimefun Legacy intentionally maps both IDs to that same model:

```yaml
PAXEL: 2201302
ADVENTURERS_PAXEL: 2201302
```

The IDs remain distinct to avoid a Slimefun registration collision when FluffyMachines and Adventurer's Curios are both installed/enabled.

The v84 pack also uses `2201302` for the 3×3, 5×5 and 9×9 Deepcore Paxels. The client selects the netherite artwork for all three tool forms. Startup preserves your saved numbers even if you only copied a few entries into your own file. Older versions could reset these three numbers when the previous migration marker was missing. Existing zeros stay off.

With the official number, Doctor recognizes the core Adventurer’s Paxel in its diamond or netherite pickaxe, axe and shovel forms. Deepcore Paxels use only the three netherite forms. Doctor updates the model while keeping the tool in its current form. For a custom model number, a different tool form still counts as a conflict.

If you installed an earlier v84 test build, check the three `ADVENTURERS_DEEPCORE_PAXEL_` entries. If you want the bundled artwork and they are zero, back up the file, stop the server, set just those three numbers to `2201302`, then restart and test a new item. Preview `/sf doctor rp sync scan` for older copies. Leave intentional overrides alone.

## AdvanceTexture

The optional sender and model-mapping workflow were designed with the same server-owner use case addressed by the community AdvanceTexture project (`m1919810/AdvanceTexture`), but Slimefun Legacy does not bundle or require that plugin. The Legacy implementation uses its own existing custom-texture service and current Paper APIs so the feature can remain optional and dependency-free.


## Repairing stale model data after disabling mappings

If a server previously ran with the bundled Slimefun Legacy model map and later returns affected IDs to `0` in
`plugins/Slimefun/item-models.yml`, items created while the mapping was active can still carry that old model
value. That can make otherwise identical Slimefun items fail normal stacking or strict addon item comparisons.

Use the guarded Doctor workflow:

```text
/sf doctor item-models scan
/sf doctor item-models repair confirm
```

The repair only considers currently registered Slimefun IDs whose current configured mapping is `0`, and only
when the stack's first CustomModelData float exactly matches the bundled Slimefun Legacy value for that same ID.
It removes only that bundled float, preserving any additional floats, flags, strings, or colors from other
integrations. If the bundled float was the only custom-model-data content, the component is removed completely.

This repair is never automatic. Run the scan first, make an offline backup, and use the explicit repair command
only after reviewing the candidate counts.

## Model-map synchronization

The official client pack is published separately at:

`https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip`

For numeric packs, match the client ZIP to the server’s `plugins/Slimefun/item-models.yml`. Fresh installations receive the bundled IDs. Existing installations keep saved mappings unless you deliberately change them. See [when to update the file](#do-i-need-to-update-item-modelsyml). The separate ID-pack preview below uses existing item identities with mappings at zero.

## Slimefun Legacy release mirror

Slimefun Legacy 4.1.83 provides the official Java pack as a **separate** `SlimefunLegacyRP.zip` asset beside the core JAR and addon archive.

For 4.1.84, choose the file for the system you are updating.

| File | Where it belongs | What to do |
| --- | --- | --- |
| `SlimefunLegacyRPv2.zip` | Java client or server pack host | Give this file to players. At publication the official `SlimefunLegacyRP.zip` download must match this file byte for byte. |
| `SlimefunRP-item-models-yml.zip` | Slimefun server | Read the included guide and [compare your existing mappings](#do-i-need-to-update-item-modelsyml) before changing anything. Keep a backup of your current YAML. |
| `SlimefunLegacyRP_Geyser.zip` | Optional Geyser server | Install the matching mappings and mcpack together. Skip this archive if you only serve Java players. |

### Updating Geyser to pack 1.0.11

1. Stop Geyser and back up its packs and custom mappings. Move the previous Slimefun generation outside the active folders. Keep unrelated packs and mappings intact.
2. Copy the matching files from the archive's `Geyser-Spigot` directory into the corresponding Geyser directories. Keep one Slimefun mcpack active. The old and new packs share a UUID.
3. Restart Geyser fully. Check for duplicate registration or mapping errors. Reconnect a Bedrock client and inspect the armor icons. The standalone check confirms that Geyser loaded the files. Connected Bedrock rendering remains unverified.

An artwork-only update needs no Doctor pass. The Geyser ZIP belongs on the server. Java players receive only the Java resource pack.

### Release verification

For 4.1.84 the release workflow uses `compatibility/v84-pack-set.json` and `compatibility/v84-texture-bundle.json`. It checks the stable official tag, all four source asset IDs, byte sizes and hashes, and compares the hosted Java alias with the v2 ZIP. The release carries the three files above alongside the core JAR and addon archive. The alias stays on the official pack repository.

The auxiliary mirror workflow uses `compatibility/resource-pack-release.json` for its historical Java baseline. It retains that ZIP as a CI artifact and leaves published assets untouched. Existing senders can keep the official `releases/latest/download/SlimefunLegacyRP.zip` URL.

On modern Paper/Minecraft, Slimefun Legacy stores the historical numeric model ID as the first float in Minecraft's CustomModelData component. Additional component floats, flags, strings, and colors supplied by other integrations are preserved.

## Configuration migration

On upgrade, an existing `resource-pack:` section in `plugins/Slimefun/config.yml` is copied into `configSFLAddons.yml` without overwriting values already configured there. The old core-config section is removed only after the addon config has been saved successfully.

After that migration, known retired Slimefun Legacy pack URLs are normalized to the recommended GitHub release URL and persisted back to `configSFLAddons.yml`. This includes the retired Modrinth URL. A saved SHA-1 is cleared only when one of those known retired URLs is replaced; custom URLs and their hashes are left alone.


### v4.1.52 storage compatibility recovery

v4.1.52 briefly upgraded existing zero item-model placeholders to the bundled hosted-pack map. That behavior has been removed. Affected servers can audit with `/sf doctor item-models remove-resourcepack-texture-ids` (the historical `rollback-v52` alias still works); after an explicit confirmed rollback and clean restart, use `/sf doctor item-models scan` followed by `/sf doctor item-models repair confirm` to normalize reachable stored ItemStacks. Custom non-matching model values are preserved.

## Doctor install and uninstall using existing item IDs

The ID pack reads existing Slimefun identity data. These commands reset exact bundled numeric mappings to `0`
and remove matching stale first model floats, preserving custom mappings and the remaining item metadata.
They never replace items with fresh templates.

```text
/sf doctor resource-pack install scan
/sf doctor resource-pack install confirm
/sf doctor resource-pack uninstall scan
/sf doctor resource-pack uninstall confirm
/sf doctor resource-pack status
/sf doctor resource-pack resume
```

Omitting the mode starts a read-only scan. `confirm` saves authorization for initial cleanup, restart continuation
and future join/load cleanup. Ordinary resource-pack delivery toggles do not authorize item changes.
Use a maintenance window and a full server backup before confirming.

Install pins the official GitHub `v4.1.0-id-preview.1` ZIP with SHA-1
`0d667fe74db4a9456aa5a603d71921bfc5a0d6fe`. That preview still needs client and combined ItemsAdder testing.
An existing `external` pack owner remains external with Legacy delivery disabled; merge the ID definitions through
that manager. Confirming either operation also resets matching Legacy mappings used by a numeric combined pack.
Uninstall removes only Legacy's resource-pack UUID and its eligible numeric metadata.

If runtime item or guide templates still contain old bundled values, Doctor pauses and saves an `awaiting-restart`
checkpoint. Stop normally and restart. The authorized cleanup resumes after registration with fresh templates.
Later restarts and `resume` retry cleanup without overwriting subsequent sender, ownership or URL choices.

| Storage | Coverage |
| --- | --- |
| Online players | Inventories including armor/offhand, ender chests, cursor and open backpacks |
| Loaded containers | World containers, inventory-holder entities and dropped items |
| Slimefun backpacks | All persisted profiles, cache ownership guard and acknowledged saves |
| Slimefun machines/storage | Loaded block/universal menus and guarded rewrites of unloaded inventory rows |
| Nested items | Bundles and container item metadata, up to four nested levels |
| Offline players | Deferred until join; player files are not rewritten |
| Unloaded vanilla containers | Deferred until chunk load; generated chunks are not force-loaded |
| Addon-private storage | Requires its owning addon's adapter; arbitrary private databases are untouched |

Unavailable IDs and unreadable records remain intact. Unfinished/pending-removal inventories are preserved and
reported for a later resume. On Folia, gameplay-owned cached backpacks require an online owner's open inventory;
ownerless mutation requires an exclusive maintenance guard. Loaded universal and virtual menus without a safe
owner are deferred on Folia. Unloaded universal rows remain eligible for the guarded database pass.
Item-frame/display/equipment-only entities and deeper nesting are outside this inventory traversal.

Each changed item is backed up before mutation in
`plugins/Slimefun/backups/resource-pack-doctor/<operation-id>/items.tsv`. Exact binary/text database before-images
are journaled in `rows.tsv`; configuration snapshots share that directory. The durable checkpoint is
`resource-pack-doctor.yml`. Backup failure prevents the affected change. Stale, loaded or missing database rows
are skipped and reported. These journals support manual recovery and do not replace a complete world backup.

### Native verification

`scripts/resource_pack_doctor_probe.py` creates a disposable server directory from a cached Paper installation's
code dependencies and runs synthetic fixtures across three normal boots. It refuses to replace an existing
directory. The fixture plugin is for this probe only and must not be installed on a production server.

The final candidate passed on Paper `26.3-143-ff3655a` with Java `25.0.4.1`: read-only preview, restart checkpoint,
install, nested containers, backpack and unloaded SQLite inventory rewrites, deferred chunk cleanup, uninstall,
and preservation of later external ownership. Native item equality checks preserve opaque ItemsAdder-style PDC,
charge, identity, quantities and unrelated model-component lanes. This does not validate client rendering, a real
ItemsAdder installation, historical production-world data, or the Folia/Purpur/minimum-version runtime matrix.


## Networks drawer maintenance

For historical names, lore and stacking, use the [separate drawer item update](doctor-server-update.md#-networks-drawers) with the paired builds. The following pack commands affect only numeric models.

**With Networks installed, use a matching maintenance build for numeric repairs.** Read the
[Networks 1.0.71 instructions](https://github.com/wickidcow/SF_NetworksExp/blob/411416714c0d257a54193610f20f72067258bf09/docs/releases/1.0.71.md#before-updating-drawer-models)
before confirming sync or refresh. A preview cannot verify private drawer stock.

1. Stop the whole server. Back up worlds, plugins, databases, sidecar files and model settings together.
   Test the restore on a separate copy first.
2. Set `database.doctor-maintenance-only` to `true` in Networks. Start without players. Never reload plugins in place.
3. With the intended mappings loaded, review `sf doctor rp sync scan` at the console. For a new sync,
   run `sf doctor rp sync confirm`. For an interrupted pass, keep the original backup and settings,
   leave the pending marker intact and use `sf doctor rp resume` instead.
4. Check `sf doctor rp status` and the final verified template count in the Networks log. If either
   confirmation is missing, keep players out and preserve all backups and receipts.
5. After both checks pass, stop normally, set `database.doctor-maintenance-only` back to `false`
   and restart. Check placed and portable drawer balances before admitting players. Keep `doctor-drawer-backups`.

### If a menu is unavailable during maintenance

Networks deliberately leaves gameplay menus offline. A request for a stored Networks inventory can
therefore find an enabled item without a menu preset. The maintenance build keeps the saved rows
locked and reports the deferral. Check `sf doctor storage recovery` for current holds. Unreadable
items, missing ordinary presets and errors that persist on a normal boot need separate investigation.
Keep the affected blocks and storage files intact.

A preview makes no repair. If only a preview ran and there is no pending operation or receipt,
stop normally, keep a backup, switch the maintenance setting off and restart to verify the
inventories. Leave the Expansion setting unchanged. If a pass started, follow the verification
and recovery steps above before returning to normal play. A historical sync that Doctor says
cannot resume must remain inactive. Keep its backup.

To check the numeric models in the loaded YAML, use `sf doctor rp sync scan`. The separate
`install` preview targets the ID pack. Confirming that operation can reset numeric mappings.
The preview counts each unready inventory and limits repeated warnings. A deferred target still
needs review even when the scan reports zero failures.

## Sync existing inventories with item-models.yml

Use this when new items already look right and saved stacks still show older models.
Doctor uses the **loaded** mappings. If you edited the YAML, restart normally so the registered
templates use those values. Test on a separate copy and make a full server and database backup.

1. Run `/sf doctor rp sync scan`. Review the candidates, preserved conflicts and deferred owners.
2. During maintenance, run `/sf doctor rp sync confirm`. One pass starts immediately. Doctor backs
   up originals and leaves the YAML and pack delivery settings alone.
3. Check `/sf doctor rp status`. Wait for the **Last pass** result for the sync repair. Review the
   failure and deferral counts, then repeat `/sf doctor rp sync scan`. Check remaining deferrals
   before concluding that an inventory is current.

Only a positive integer that the model component can represent exactly qualifies. A **configured
zero** disables sync for that ID. A **stored zero** can be filled when the ID has a positive
mapping and the registered template agrees. Doctor also fills missing values and recognizes the
same item's bundled and listed historical values. It preserves other nonzero overrides, quantities,
identity, lore, charge and additional model data. Mob cards require the matching registered mob variant.
A missing addon or mismatched template can prevent repair. Use the matching pack on the client.

**Upgrading from an earlier v84 test build?** Finish any pending refresh on the matching build before replacing the JAR.
This build updates the Java pack checksum comment in the bundled map. All 2,596 model numbers stay the same.
Doctor keeps earlier backups and leaves live repair off. An older checkpoint cannot authorize a new pass.
If the items already look right, no further action is needed. Otherwise, check `/sf doctor rp status` and
preview the operation you need before confirming again.

Confirmation creates a new checkpoint. `/sf doctor rp resume` repeats that authorized pass.
Changes to the loaded positive mappings require a new scan and confirmation. Sync stays idle on
restart. On servers without Networks, see the temporary live repair option below for returning players.
The same ownership checks, coverage limits and tick budget apply to sync and refresh.

## v84 numeric texture refresh

On a new server, leave live repair off. Slimefun assigns supported numeric models when it creates items.
If you only changed the artwork, update the pack and reconnect before considering a repair.

Use refresh when adopting the paired v84 pack and its bundled numeric mappings. Refresh can enable
zero mappings. To keep your current assignments, use sync above. Make a complete backup of the server and databases. Use an isolated copy first.
Keep the original `item-models.yml` so Doctor can recognize historical values and preserve custom mappings.

1. Run `/sf doctor rp refresh scan` to preview eligible changes. Check conflicts and deferred owners.
2. During maintenance, run `/sf doctor rp refresh confirm` to journal the old mappings and prepare the update.
3. Stop normally and restart. Doctor attempts one pass after registration. Check `/sf doctor rp status`
   and the console, then repeat the read-only scan. The checkpoint and backup remain available.
4. Run `/sf doctor rp resume` for another authorized pass if needed. An active numeric checkpoint
   from an older development build also waits for this explicit command on later boots.

### Read the progress display

During a pack pass, `/sf doctor status` and `/sf doctor rp status` show the operation, preview or
repair mode and elapsed time. The starting chunk and universal entries can reveal more inventories.
A count of zero waiting for dispatch can still leave work in flight. The backpack counter tracks
IDs left to process, including skips. The database phase reports rows visited and remaining once
the snapshot is ready. A busy retry starts a new attempt with a fresh snapshot.

After the pass, `/sf doctor rp status` keeps the most recent summary until another pass finishes
or the server restarts. The saved operation is separate. For example, previewing sync can leave
a refresh checkpoint in place. Resume uses the saved operation. Previewing alone creates no
checkpoint. A database row can contain several nested stacks, so count saved rows and verified
model repairs separately. Deferrals count encounters and may include repeated visits.

### Temporary live repair

**With Networks installed, skip live repair.** Follow [Networks drawer maintenance](#networks-drawer-maintenance) with players offline.

When players or chunks return after the upgrade, `/sf doctor rp live confirm` enables eligible join,
open, pickup, chunk, frame and supported storage callbacks for this server session. Wait for the first
pass to finish. This switch does not start a new sweep. Use `/sf doctor rp off` to stop admitting live
work. A normal restart also turns it off. Existing changes and backups remain. A pass already requested
can finish independently. Disabling live repair cannot undo a migration.

**Visit a build and a player shop while live repair is on.** Check the items in regular and glow item frames as the area loads. Compare the shop display and listing with its physical stock. QuickShop-managed stock requires a coordinated listing and inventory update. Doctor also leaves stock with uncertain ownership alone. Avoid manually replacing shop items just to clear a counter.

Use the same read-only preview again after checking. If candidates equal repairs on a completed pass, Doctor reports a repair for each candidate it counted. Readiness and ownership deferrals are separate encounters. A single inventory can appear more than once. An updated display alone cannot verify every stored stack.

Numeric sweeps dispatch up to four top-level targets per tick, counting outstanding callbacks and saves
against the limit. If two scheduled runs are at least 75 ms apart, the sweep reduces its limit to one.
It adds one slot back after each 20 consecutive shorter intervals until it reaches four. Lower
`stability.item-doctor.inventories-per-tick` values still apply. This uses the sweep scheduler's
timing and cannot measure every region or guarantee a particular TPS. Live chunk callbacks
process up to four tile or entity entries per chunk slice.

During live repair, physical containers, player inventories (including armor and offhand), Ender
Chests and cursor items share a limit of four pending backup batches across the server. Each visit
yields after four occupied slots or about 2 ms of inspection. One complex item can take longer.
Doctor writes the backup on a worker and checks the owner, inventory and exact original slot on
the owner's thread before applying each change. The one-time sweep uses this batch size for
ordinary physical containers. Other storage and pickup paths can still perform synchronous work.

Repeated opens share pending player work. Closing a view cancels changes tied to that view.
Disconnecting, turning live repair off or opening a new live session prevents stale player writes.
If the server is busy, a slot changes or a player leaves, eligible items may need another visit.
See the live player slot counts in `/sf doctor rp status` for repairs, deferrals and failures
since startup. These counters describe events, so the same item can appear more than once.
A backup entry alone does not mean the item changed. Check `/sf doctor rp status` for deferrals and
failures, then scan again during maintenance if needed.

Large nested items, player inventories, pickups, database saves and other backups still have variable
costs. Monitor tick times during upgrades and keep a large sweep in maintenance.
The separate English repair settings under `stability.item-doctor` retain operator choices on upgrade.

This operation is distinct from install/uninstall (which remove legacy numeric overrides).
It preserves resource-pack delivery settings, changes only missing, zero or recognized first numeric model
values, and does not replace items, reset quantities, change material, or remove other metadata.
The same registered Slimefun ID, correct material, current canonical template, and exact paired
mapping must match. Unknown custom nonzero values are preserved and reported. The historical
allowlist covers the 105 differing IE2 IDs from the supplied earlier numeric reference and the explicit
Infinity Sword alias `2305143` → `2302210` (106 entries total), not arbitrary IDs. Supreme Sword
retains `2201900`; the paired Java/Bedrock selectors support both Infinity numbers with separate
Supreme artwork. Existing custom values remain protected.
Offline players and unloaded vanilla storage can remain pending. Recheck after the next authorized
pass or live repair window. Unsupported private storage, unresolved IDs and custom values need separate
review. Changes to numeric mappings or historical aliases invalidate saved authorization. The corrected
pack checksum comment preserves the same 2,596 rows and recognizes only the exact preceding map digest
paired with the same aliases.
Use the Java pack and model map from the same release. Test migrations on a restored copy first.

IE2 infuser cards and cards placed by the SmartSpawner conversion use the generic
`IE_MOB_DATA_CARD` ID. The mob type lives in the card's persistent data. A guide variant
can have a different ID, extra lore and additional keys. With the chamber card in the main
hand, `/sf doctor identity compare` checks it against its matching recipe output when the
stored mob, carrier and enabled registration agree. A chestplate tooltip alone cannot
establish which model the client rendered. Never rerun the spawner conversion to fix a card.

For a server-specific pack, check both `IE_MOB_DATA_CARD` and the per-mob entry
in `item-models.yml`. Starting with the 4.1.92 development build, fresh infuser recipes use the
per-mob number when both loaded models agree with the server's exact positive
integer settings. The generic and per-mob numbers must be distinct and representable
as model floats. Disabled, stale or ambiguous mappings and explicit item models
leave the recipe output alone. Restart after editing mappings so the infuser can
register fresh recipes. A server model number still needs matching artwork in the
player's active resource pack.

Use `/sf doctor rp sync scan` for a read-only preview. A new, explicit sync can recognize
the bundled generic icon on a matching per-mob ID when the generic mapping is still enabled
at its official value. Old checkpoints and live upgrades retain their earlier scope. This
changes only the first numeric model value. It preserves the card ID, mob, quantity and
other metadata. Ordinary name and lore repair cannot do this. Rehearse on a restored copy,
review the full preview and use a matched backup before any confirmation.

IE2 crafted mob cards retain their generic Slimefun ID and exact mob-data PDC. Numeric refresh resolves
only an exact registered per-mob template with a matching carrier and PDC. The generic inventory scan
does not rewrite IE2 private display-marker templates; the owning storage adapter must validate and
commit the encoded slot and in-memory template together, leaving the balance and void setting alone.
The owner preparation API returns a detached candidate only after the actual encoded slot is journaled.
Unknown variants, custom model values, old carriers and unqualified adapters remain reported conflicts.

The explicit resource-pack traversal also visits ordinary and glow item frames on their owning entity thread, including deferred chunk loads. It journals the contained item before changing its model metadata and preserves frame placement, rotation, flags and entity data. Test custom frame protections and authorized access on a restored copy before using them on a live server.

The dedicated numeric-refresh native workflow reuses the exact same compiled core JAR as the existing
resource-pack Doctor migration workflow. Separate disposable Paper 26.3 and Folia 26.3 worlds exercise
read-only scan, explicit confirmation, the restart barrier, current and conflicting model values,
additional component lanes, nested items, loaded and unloaded machine/universal rows, ordinary/glowing
frames (including an unloaded region), idempotence and another normal restart. Entity-load events
supplement terrain chunk-load events for frame continuation. This core-only fixture is not proof of
IE2, Networks, Cargo, FluffyMachines private storage or other addon-specific production behavior.
