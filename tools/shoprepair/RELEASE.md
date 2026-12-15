**[Download ShopRepair-0.2.0-rc1.jar](https://github.com/wickidcow/Slimefun-Legacy/releases/download/v4.1.84_QuickShopUpdate/ShopRepair-0.2.0-rc1.jar)** · [Instructions and source](https://github.com/wickidcow/Slimefun-Legacy/tree/dcacd740f567c69e20f505dd75565db60dfed029/tools/shoprepair) · [Test results](https://github.com/wickidcow/Slimefun-Legacy/blob/dcacd740f567c69e20f505dd75565db60dfed029/tools/shoprepair/TESTING.md)

Use this optional, standalone maintenance tool if items from an existing QuickShop no longer stack with fresh Slimefun items. It compares the shop listing and matching chest stock with your server’s registered Slimefun item and updates eligible stacks in place. **If your shops already work, skip this tool.**

Use only the versioned **0.2.0-rc1** JAR above. The older unversioned attachment is a server-specific test build. Remove any older ShopRepair JAR before starting. Keep Slimefun Legacy and QuickShop-Hikari installed.

### Run once from the local server console

1. Test on an isolated copy first. Keep a recoverable world and database backup. Stop the server, put the JAR in `plugins/`, and restart. Keep all players disconnected and pause stock automation until verification is complete.
2. Run `qsrepair status` and then `qsrepair scan`. Wait for **complete**. The scan writes a report without changing any items.
3. Read `plugins/ShopRepair/review-<scan>/review.txt`. Replace placeholders with the numbers printed in your console. Try one standard shop with `qsrepair apply <scan> <shop>`. Record the new **run ID**.
4. After testing, run a fresh scan. Use `qsrepair apply <scan>` for standard repairs. For names, translations or changed lore marked **[review]**, choose the shop IDs yourself with `qsrepair reviewed <scan> <id,id>`. Wait for each command to finish. Keep each run ID.
5. Restart and run `qsrepair verify <run>` for **each write run**. Check the counts, buy and sell a sample item, and compare it with freshly crafted stock on your test copy. After successful checks, you can remove ShopRepair at shutdown.

### Recovery and limits

`qsrepair stop` stops between shops. If you see **STOP**, keep trading offline. Recovery records are under `plugins/ShopRepair/<run>/`. Before any stock changes, `qsrepair undo <run>` can restore matching records, newest run first. World and database saves are separate. Keep recovery files private.

Supports direct single chests. Unstackable equipment, extra item state, unsupported inventories and unresolved items can be skipped. No background migration or player inventory edits. Each server creates its own approvals.

**Tested** on Paper 26.3 build 273, Java 25, Slimefun Legacy 4.1.84-hotfix.1 and QuickShop-Hikari 6.3.0.5 with H2. All 52 repairs in a 57-shop test passed restart verification and rollback. Hikari 6.3.0.4 is accepted but was not tested with this release candidate. Live economy transactions, MySQL and other server builds remain unverified. No Folia support.

**SHA-256** `e9fa84906b7c0caa77941142b5743a686008a8d29169fc1ab10edd12535e714e`
