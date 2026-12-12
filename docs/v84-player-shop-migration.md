# v84 player-shop migration acceptance

Player shops are required for the numeric Doctor migration; ordinary chest coverage is not proof of shop compatibility. The optional QuickShop-Hikari 6.3.0.3/.4 inspector remains read-only. The new stock guard is an interim admission safeguard, not a shop migration implementation.

The current Hikari source has an independent internal sale item, cached Bukkit YAML, an event-processed item view, a prospective serialized save projection, and a persisted shop record. Its public setItem operation invokes cancellable/modifying events, updates displays/signs and marks the shop dirty. Its update operation returns a future. A setter or a future alone cannot prove the chest stock and saved record were migrated atomically. Never rewrite chest stock alone, globally loosen the item matcher, or replace a whole listing with a newly generated template.

## Required completion and validation

- Resolve the exact installed plugin/API, configured matcher and database/storage provider, stable shop identity, actual physical inventory(s), and any custom inventory wrapper. Include unloaded shops and offline owners; do not force-load arbitrary chunks.
- Prepare all eligible Slimefun sale/buy templates and associated stock against the same approved map and historical aliases, preserving all non-model metadata, quantities, price, currency, type, unlimited status, permissions, owner, shop identity and history. Keep genuinely custom models and unrelated items unchanged. Handle single/double chests, buy/sell shops, stack sales, and shops without physical stock.
- Coordinate with the actual shop owner to exclude trades and competing stock changes during the explicit migration. Capture durable before-images of both shop record and stock, with a verified persistence/recovery protocol. Reject event cancellation, changed identity or serializer loss; preserve original bytes and report deferred boundaries. No direct third-party database mutation without a separately validated owner-specific contract.
- Verify actual persisted record and physical stock on a fresh process, display and configured matcher, old/new stock matching, a real sale and purchase, unchanged price, exact stock/economy conservation, and idempotence. Use same-material different-ID and distinct typed-PDC controls, conflict/rollback/restart tests, loaded and unloaded owner fixtures.
- Audit other installed shop/trade/auction providers individually (e.g. ChestShop, Shopkeepers, VillagerMarket, zAuctionHouse and ShopGUIPlus where present). Do not assume the QuickShop API covers those systems, their stored items or virtual inventories.

The physical stock guard covers numeric refresh, pack installation and removal, and standalone item-model operations. Numeric refresh and standalone item-model operations also check physical containers adopted by stored block and universal menus. A valid menu record cannot authorize a shop chest. Doctor checks the backing region before resolving the tile and stops the visit if a shop marker appears between slots. Only verified virtual cargo menus qualify for the nine-slot filter path. It checks persisted QuickShop markers and a reviewed direct no-chunk-load owner lookup on the primary thread. It defers combined inventories and unreviewed providers. With Hikari absent, a physical half of a double chest is eligible only if both reciprocal tiles are loaded, locally owned and free of Hikari markers. Doctor never loads the neighboring chunk or opens its inventory for that check. Arbitrary third-party inventory wrappers, shop SQL rows, unloaded templates and the ordinary historical-presentation updater remain unqualified. Do not advertise complete player-shop coverage until the owner-specific adapter and native gates pass. Existing published releases and the approved numeric model map remain unchanged.

### Reversible inventory transfer check

The isolated Hikari fixture uses the provider's own inventory transaction and rollback. On each side it moves
24 matching items across two source stacks and checks every slot, including same-material controls, before
migration, after reopening the changed listing and after restoring the original. A selling shop goes from
28 items to 4 and back to 28. A buying shop goes from 28 to 52 and back to 28. The counterparty is a
detached inventory. The connected test below runs independently of this rollback test.

### Partial write and recovery on clean restarts

The isolated transaction test now uses six boots per shop direction. Once the original
round trip passes, it deliberately changes the sale template and the 23 items in slot 0.
The five items in slot 18 retain their old model. The test stops the server cleanly,
opens it again, and checks that only slot 0 matches the updated listing. The SQL row,
owner, price, settings, original backup and all 27 inventory slots must match the
previously observed values for this specific intermediate state.

The test restores the original template and slot 0 through Hikari. It leaves the other
26 slots alone. The final boot repeats the transfer and rollback checks against the
recovered shop. Both shop directions require the same checks. A missing or changed
backup, an unexpected slot or an inconsistent template stops the test.

Partial writes require a separate marker in the disposable transaction fixture.
The commerce fixture and production servers have no access to this test procedure.
A clean restart with a deliberately split listing does not simulate a power failure,
a live trader or a concurrent edit. Doctor continues to defer managed stock.

### Connected commerce on cold copies

The optional `--quickshop-commerce-only` fixture runs on Paper 26.3 build 273 with QuickShop-Hikari
6.3.0.4, VaultUnlocked 2.21.0 and Banco 1.5.0. CI runs it once per listing direction. Each run starts
a fresh loopback server, creates one shop with an offline synthetic owner, admits one non-operator
protocol 777 test client and funds the appropriate account. After a clean stop it copies the server
to preserve the exact initial shop, account and inventory state.

The baseline processes a trade on the original listing. The candidate tests a veto and applies the
paired template and stock update with the player offline. It reopens the shop in a fresh process
before connecting the same player. Both copies use the provider's normal shop manager entry point
with bypass disabled. The fixture checks purchase and currency events, successful settlement, the
offline account, the player's physical wallet, the shop wrapper, every stock slot and the SQL record.

| Shop type | Player action | Shop stock | Player balance | Owner balance |
| --- | --- | --- | --- | --- |
| SELLING | Buys 24 at 27.25 | 28 → 4 | 981 → 327 | 0 → 654 |
| BUYING | Sells 24 at 14.75 | 28 → 52 | 0 → 354 | 531 → 177 |

After another clean restart the client requests eight more items with only four matching items
available. The provider must reject that request despite sufficient funds and extra same-material
controls. For a buying shop the player carries both model variants, so the opposite variant must
also survive intact. The runner compares all four currency and inventory snapshots against the
seed and each other. CI uploads the summary and disposable logs. Private counters, recovery
images, account databases, player files and worlds stay outside the artifact list.

This test uses zero tax, a single loaded chest and a synthetic client. It does not exercise GUI
clicks, displays, tax collection, double chests, concurrent trades, interrupted writes or an
automated production migration. The paired write is confined to the test plugin. Production
Doctor must continue to defer managed stock.

### Opt-in Paper 26.4 fixture

Add `--quickshop-26-4-ci` to exactly one of `--quickshop-numeric-only`,
`--quickshop-transaction-only` or `--quickshop-commerce-only` in
`scripts/resource_pack_doctor_probe.py`. Use a fresh work directory for each mode and shop side.
The default 26.3 checks still use the published Hikari release and Banco.

The runner pins Paper 26.4 build 64 and the Hikari JAR from
[upstream run 47932897852](https://github.com/QuickShop-Community/QuickShop-Hikari/actions/runs/47932897852)
at commit [164ae744](https://github.com/QuickShop-Community/QuickShop-Hikari/commit/164ae744ce692387f49d97057bdec1fdd253e611).
Extract `quickshop-bukkit/build/libs/QuickShop-Hikari-6.3.0.4.jar` from artifact `16109598456`
for `--quickshop-jar`. This CI artifact expires March 7, 2027. The release JAR has the same version
label and a different digest. Supply [VaultUnlocked 2.21.0](https://github.com/TheNewEconomy/VaultUnlocked/releases/tag/2.21.0)
as `VaultUnlocked.jar` and [MeowEco 26.11.1](https://modrinth.com/plugin/meoweco/version/FQMlFyid)
as `MeowEco.jar` under `--quickshop-economy-dir`. The runner verifies all four SHA-256 digests before
every boot and records the upstream commit in `evidence.json`.

Connected commerce uses protocol 778. Both accounts start at zero before the fixture funds the buyer.
It checks both balances through Hikari and directly through MeowEco's public API, and checks every
inventory slot. Results apply only to this disposable combination. Production Doctor still defers shop stock.

### Locationless virtual inventory admission (staged)

The numeric inventory owner policy also defers unknown locationless third-party and holderless inventories before slot inspection, preview or journal writes. Recognized entity and Slimefun backpack owners and explicit authoritative block/universal menus retain their existing admission paths. A caller-supplied identity string is not proof of virtual-storage ownership. This narrow guard is not an adapter for private bags, arbitrary third-party inventories with physical locations, or spoofed entity holders. The ordinary slot-publication proxy tests now explicitly represent an entity-owned inventory, and a negative test covers both foreign and null holders in preview/repair. Require exact-head compilation and native connected-player inventory/ender-chest, physical storage, portable nested and backpack restart tests before integration. Keep offline player files, unqualified bag serializers and shops explicitly deferred until their own persistence contracts are qualified.

### Locked and invisible item frames (owner-required v84 coverage)

Native regular/glow item frames are already traversed as entity-owned stacks, including deferred entity/chunk loading. Retain the entity UUID, facing, attachment, rotation, visibility, fixed/lock state, glow/color/team data, drop chance, typed PDC and unrelated persistent metadata. Never unlock, toggle, remove or respawn a frame to change its displayed Slimefun stack. The staged native fixture now checks ordinary and glow invisible/fixed frames in loaded and initially unloaded chunks, an unknown custom model negative control, synthetic lock-owner/byte-array metadata and scoreboard tags, preview and restart checkpoint preservation, exact per-frame before-image identity and no duplicate journal entries on repeat/resume/restart. These are native and synthetic protection fixtures, not a substitute for testing the actual InvisibleItemFrames build.

AlbionMC's previously recorded custom InvisibleItemFrames 2.16.5-protection2-wg7 (Towny/WorldGuard integration) must be included in owner acceptance using the exact current installed JAR and configuration on a disposable copy. Verify plugin lock/protection ownership before and after numeric-only repair, actual denied remove/rotate/break interaction by an unauthorized connected player, allowed access for an authorized player under the same policy, glow/team settings and restart/deferred-load behavior. Review whether the plugin stores external lock/cache data; do not invent a PDC key or touch any private file/database. Native fixed flags alone do not establish plugin compatibility. Keep the exact approved mappings and all existing release gates. No plugin code or binary is modified or redistributed by this fixture.

### Explicit nested depth coverage (staged)

Numeric refresh counts a nonempty bundle or a container state encountered at the depth-four boundary as a readiness deferral, without enumerating children beyond that boundary. A container state may be counted even when empty. The count is encounters, not a count of missed Slimefun items. The command merges live and persisted readiness-reason counts and makes the bounded coverage/owner-specific limitations explicit. Native fixtures add four-layer (eligible leaf) and five-layer (protected leaf) nested bundles, preview deferral, exact item/quantity/model lanes and restart/resume checks. Do not claim private bag/PDC or full offline player coverage from this change. Fresh compile, formatter and native evidence required.

### BetterChests managed storage admission (staged)

The reviewed BetterChests owner classes `me.mmmjjkx.betterChests.items.chests.SimpleDrawer` and `me.mmmjjkx.betterChests.items.chests.ie.IEStorageUnit` (source d9cd7f22b3a6eb1e2cb05395c3458e927453849e) are explicitly managed, including subclasses through the existing hierarchy traversal. Their independent count/template records and cargo/cache views must not enter generic numeric inventory publication. Ordinary BetterChests classes are not excluded by namespace or item-ID substring. This admission guard does not migrate portable drawers, private cache/ledger records or external display markers; do not count them as repaired. Require the actual addon owner adapter with native conservation, break/place, cargo rollback and restart evidence. DankTech2's portable pack and registry copies remain separate unqualified owners.

### Private portable record admission (staged)

Exact key presence (regardless of primitive type) defers DankTech2 `dank_instance` / `trash_instance` and BetterChests `drawer_portable_item_v2`, `drawer_portable_count_v2`, `item`, `stored`, `display`, `empty` under their actual plugin namespaces. Reviewed source: SF_DankTech2 6246c4ce65e78eaa4a98d100644dca21b4181ef8 Keys.java/plugin.yml; SF_BetterChests d9cd7f22b3a6eb1e2cb05395c3458e927453849e DrawerStorage.java, IEStorageUnit.java/plugin.yml. Even a partial or malformed record is counted as an owner-specific readiness deferral before generic ID or model inspection. No codec, registry or private inventory access; no outer model write. This is intentionally conservative, including empty/display markers; it does not cover unmarked legacy records, private provider files, or qualify an adapter. Ordinary unrelated PDC and lookalike keys remain eligible. Regression tests cover preview/confirm, marked stacks with and without a Slimefun ID, malformed types and unmarked lookalikes. Require exact native portable/registry and restart tests for actual migration.

Native fixture additions: on the existing three-boot numeric refresh test, synthetic typed private Dank/Trash marker containers and BetterChests bytes/long count are preserved exactly in a real chest (including a marked child inside a bundle); a same-named external namespace control must update normally with all other metadata preserved. Preview must explicitly report both provider reasons. These are generic-admission controls on real native ItemStacks, not actual addon ledger/registry transactions or evidence of private migration.
