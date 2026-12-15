# QuickShop-Hikari 6.3.0.5 direct lookup

The [6.3.0.5 release](https://github.com/QuickShop-Community/QuickShop-Hikari/releases/tag/6.3.0.5)
can use the same read-only location check as 6.3.0.4. This lets Doctor distinguish an
ordinary unmarked single container from a registered shop. A deferral counts a check,
so a large total does not establish the number of shops or affected items.

## Reviewed behavior

- [AbstractShopManager](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/d932d0b86a04edfafeb0728debce16e1b5c3b89d/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/AbstractShopManager.java#L342-L360)
  skips the block check for `getShop(location, true)`. It looks up the world and chunk,
  normalizes the block coordinates on a copy and reads the location map.
- [ShopLoader](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/d932d0b86a04edfafeb0728debce16e1b5c3b89d/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/ShopLoader.java#L223-L232)
  registers each accepted shop before checking whether its chunk is loaded. Ordinary
  [unload](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/d932d0b86a04edfafeb0728debce16e1b5c3b89d/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/shop/AbstractShopManager.java#L146-L163)
  removes the active entry and retains the location index. Explicit unregistration
  removes the index entry. A missing world or rejected database row can prevent registration.
- On 2026-12-15, the official 6.3.0.4 and 6.3.0.5 JARs matched their release SHA-256 digests.
  JDK 25 `javap -p -c` showed matching instructions after normalizing constant-pool indices
  for direct location lookup, registration, unregistration, unload and chunk and world
  load/unload handlers. Verify each release digest and public signatures with
  `python3 scripts/verify_quickshop_hikari_api.py --jar QuickShop-Hikari-6.3.0.5.jar`.

## Limits

The lookup requires the enabled provider and primary thread outside Folia. Marked stock,
registered shops, shared containers and failed lookups stay protected. Unreviewed versions
remain unresolved. The release digest check applies to the verification script. The runtime
checks the provider version. This review does not qualify trade matching, private stock
changes, missing listings or historical database recovery.
