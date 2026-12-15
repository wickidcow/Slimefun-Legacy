# Slimefun shop refresh for an isolated restore

This is a **test plugin** for [historical shop compatibility](https://github.com/wickidcow/Slimefun-Legacy/issues/615).
Keep it off the public server. It is separate from Slimefun Doctor and the addon bundle.
The current resource pack commands leave QuickShop stock protected.

QuickShop-Hikari can deliver copies of its saved listing. Changing the resource pack or restocking a chest
can leave the buyer with an older item. The comparator checks the registered Slimefun grant and recipe output.
It never copies the guide's decorative icon, replaces an entire item by ID, or changes QuickShop matching rules.

## Test on a copy

1. Shut down normally. Save a **complete, consistent backup** of the worlds, plugin data, QuickShop,
   Slimefun, and economy. Restore into a new directory on an isolated test machine. Keep the original offline
   backup intact. Disconnect all live databases, proxies, cross-server sync, webhooks and other external integrations.
   Disable automated stock transfers, hoppers feeding shops and competing repairs. Use only local copies.
2. Use Java 25, Paper 26.3, Slimefun Legacy v84 and the same addons, configs and item map as the server.
   The test target is Paper 26.3 build 277, core 4.1.84-hotfix.1, QuickShop-Hikari 6.3.0.5 with local H2.
   Keep QuickShop's `debug.delete-corrupt-shops` false. Retain the original matcher.
   In the copy set `server-ip=127.0.0.1`, `white-list=true` and `enable-rcon=false` in server.properties.
   Use separate local directories for the world, QuickShop and the test plugin without links to live files.
3. Put `SFShopRefresh-0.1.0-test.1.jar` in the copy's plugins folder. Start normally for a read-only pass.
   Run `qsrefresh scan` in the server console after all addons and shops have loaded. Inspect
   `plugins/SFShopRefresh/scan-<code>.csv`. Keep reports and recovery files private.
4. To test changes, stop the isolated copy and add `-Dsfshoprefresh.mode=isolated-copy` **before**
   `-jar` in its Java command. In this mode the tool rejects logins. Repeat `qsrefresh scan`.
   A scan collects registered listings without requesting unloaded chunks. Check the count against an independent
   stopped database snapshot. An unloaded or unregistered shop can still need work.
5. Review all READY rows. If every proposed change is acceptable, run `qsrefresh apply <code>`
   with the new scan code within ten minutes. A new scan invalidates the previous code.
   Application is sequential. Wait for the console to report completion. Keep the original batch code.
6. Stop normally and start the same copy in the same mode. Use `qsrefresh verify <code>` with that batch code.
   Verification requires a fresh JVM. It compares the saved record, settings, matcher, location, current grant
   and all 27 slots. Re-run `qsrefresh scan` to check for any further candidates.
7. After verification, stop, remove this plugin and its JVM option, and restart the isolated copy.
   Test purchases and sales with the normal QuickShop setup. Compare actual items, quantities, prices, payment,
   seller balances, taxes and displays before and after a clean restart. Keep the test copy isolated.

**On any interrupted or failed write, discard the test copy and restore everything together.**
World saves and H2 updates are independent. The tool stores private before-images and a pending marker.
They help diagnose an interruption and cannot replace a complete backup. Do not delete the marker, transplant
a shops database, or roll individual chests back separately. The plugin cannot establish that a server is a copy.

## Reading a scan

| Result | Meaning |
| --- | --- |
| READY_STYLE | The visible name and lore match. Only component formatting needs to change. |
| READY_MISSING_MODEL | The v84 map, grant and recipe agree on an absent numeric model. Formatting may also change. |
| READY_ALIAS | The exact Slimefun ID and old and new model numbers match the approved alias table. |
| READY_STOCK_ONLY | The listing is current and eligible physical stock needs the same checks. |
| CURRENT | The listing is already current and the inspected stock needs no conversion. |
| OTHER | No Slimefun ID. |
| Other results | Deferred. Inspect wording, ID, model, ownership, state or storage separately. |

Mode suffix 0 means selling and 1 means buying. The stock column counts changed slots, not item units.
This tool only admits active, loaded single chests under the built-in Hikari provider. It compares every
same-ID stock stack independently. An unexpected matcher result, renamed text, private variant, conflicting
model, extra state, quantity mismatch or unstable serialization blocks a proposal. Unlimited shops never
receive stock writes. A plan can change same-wording custom styling. Inspect the proposed shop IDs first.
In isolated mode the scan also checks each proposed record in the local database. As in Hikari 6.3.0.5,
a null legacy state means active and an empty legacy QuickShop YAML section means no custom settings.
On save Hikari can write the explicit active state and empty JSON format marker. Unrecognized differences
between the projected settings and the saved record defer the shop.

The scan bounds each tick to at most eight entries and checks elapsed time between entries.
The API still copies the registered shop list once. Plans stop at 1,000 shops or 32 MiB of serialized
proposals. Larger or unregistered populations require a separate completeness check. No Folia, MySQL,
26.4, custom storage, crash recovery or production qualification is implied.

## Build and controls

Run `bash build.sh SERVER CORE_JAR HIKARI_JAR` from an empty output directory using the script's full path.
Use a Java 25 JDK and a stopped Paper 26.3 build 277 fixture with its populated libraries folder.
The script checks the two plugin hashes and compiles the native fixture separately.
For an isolated fixture call `local.refresh.RefreshChecks.run()` from a JavaPlugin in the same package
after Slimefun and InfinityExpansion2 finish loading. Compile the fixture with ListingPolicy and RefreshChecks
in the fixture JAR. The test plugin itself contains no fixture command or startup repair.

Release acceptance still requires the actual stock on a restored server and normal commerce checks.
See [the migration checklist](../../docs/v84-player-shop-migration.md).
