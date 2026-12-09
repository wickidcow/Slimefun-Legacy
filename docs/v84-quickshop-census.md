# QuickShop-Hikari 6.3.0.4 census evidence (v84)

This is an offline acceptance helper for #615/#618, NOT an item migration
adapter. It never contacts a running server, changes a shop, loads a chunk,
or interprets a normal update future as persistence evidence.

## Capture on the disposable Paper 26.3 clone

- Verify that shop and economy connections are isolated from production before
  booting. Preserve the stopped-clone database, player/world state and config.
  Inspect `debug.delete-corrupt-shops` before boot; keep it false on the clone.
  Never remove SQLite sidecars by hand to satisfy this helper.
- At a quiescent observation boundary, capture all positive stable Java long
  IDs from Hikari's public `getAllShops()` and `getLoadedShops()`, without
  requesting any shop inventory or loading any chunks. Repeat the capture to
  detect concurrent changes. The runtime exporter is not implemented by this
  script: a reviewed native probe must supply complete same-epoch ID lists.
  A loaded shop flag is not independent proof of a loaded chunk.
- Stop the clone normally and take a consistent standalone SQLite backup from
  the same unchanged shop epoch. Retain before/after database digests and
  capture provenance privately. For a database with WAL, use a proper
  consistent backup procedure; do not simply copy its main file or discard
  its journal. The helper assumes the operator has verified the snapshot.
- Provide the runtime lists as a private JSON file, using decimal strings for
  stable IDs so Java long precision is preserved. Optional availability lists
  must be complete exact world/provider keys from the same observation;
  omit them when unknown. For example, synthetic IDs only:

```json
{"version":"6.3.0.4","registered":["1","2"],"loaded":["1"],
 "available_worlds":["world"],"available_providers":["example-provider"]}
```

```sh
python scripts/quickshop_census.py runtime-private.json --stopped-sqlite-copy clone.db --table-prefix quickshop_
python -m unittest discover -s scripts -p test_quickshop_census.py
```

Use the actual configured table prefix. Without a SQLite snapshot the tool
prints the observed runtime counts and `total_coverage: UNVERIFIED`; it
does not pretend to establish a denominator for MySQL or any other backend.
A successful SQLite census reports `CENSUS_ONLY`, never migration completion.
The report contains counts, not item contents, raw IDs, owners or prices.
Keep input evidence private. Ambiguous IDs, missing tables, oversized input
and invalid runtime subsets refuse rather than truncate or deduplicate.

## Why these counts differ

Hikari 6.3.0.4 DataTables defines shop_map.shop -> shops.id -> data.id.
Use a bounded LEFT JOIN from shop_map to retain broken references that an
inner join may drop. Also count unmapped shop parents separately; these are
not assumed to be active listings or safe to delete. A saved but unregistered
record is not a registered unloaded shop. Where complete availability
evidence exists, classify missing parent/data first, unavailable world next,
then unavailable provider; otherwise report the reason as unknown.
These are observed conditions, not proven exclusive causes of failed loading.

Upstream evidence (exact 6.3.0.4 source):
- [DataTables](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/6.3.0.4/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/database/DataTables.java)
- [AbstractShopManager](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/6.3.0.4/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/AbstractShopManager.java)
  returns the registered map and loaded set, not the database denominator.
- [ShopLoader](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/6.3.0.4/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/ShopLoader.java)
  checks world/provider before registration; corrupt-record deletion can remove
  a mapping. A registered shop in an unloaded chunk follows a different path.
- [ContainerShop](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/6.3.0.4/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/ContainerShop.java)
  returns completed futures on cancellation, incomplete setup and updating
  branches, or returns an existing in-flight future. None proves this write.

## Remaining native acceptance

Use a loaded sell shop, offline owner's buy shop in an initially unloaded
chunk, saved unavailable-world/provider record and unknown/shared inventory
negative control. Keep distinct Slimefun identities and typed PDC controls.
After the actual owner-coordinated transaction is implemented, compare
persisted template and real stock by stable shop ID after restart, confirm
all terms and ownership are unchanged, and run actual non-op buy/sell with
item and currency conservation, no-op second pass, cancellation and
readback-failure controls. Confirm unknown/deferred shops are untouched.
No generic third-party write, forced chunk loading or matcher relaxation.
Green API/boot checks, this census and synthetic SQLite tests do not qualify
the actual shop migration or Albion acceptance.
