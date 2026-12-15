**[Download QuickShop_Hikari_Repair-0.2.0-rc2.jar](https://github.com/wickidcow/Slimefun-Legacy/releases/download/v4.1.84_QuickShopUpdate/QuickShop_Hikari_Repair-0.2.0-rc2.jar)** · [Source and full instructions](https://github.com/wickidcow/Slimefun-Legacy/tree/baea1ae699a61badd8ec0a8b47294fce8699af74/tools/shoprepair) · [Test results](https://github.com/wickidcow/Slimefun-Legacy/blob/baea1ae699a61badd8ec0a8b47294fce8699af74/tools/shoprepair/TESTING.md)

**One-time repair for existing Slimefun Legacy shops.** Use RC2 if old QuickShop items no longer stack with freshly generated items. If a previous repair already verified successfully, you can skip this update.

### Automatic repair

1. Test on an isolated copy first. Keep a recoverable world and shop database backup. Stop the server, remove older ShopRepair JARs and install only the **RC2** JAR in `plugins/`. Keep Slimefun Legacy and QuickShop-Hikari installed.
2. Start the server. Keep players disconnected and pause stock automation. Once plugins have loaded, run this in the **local server console**:

```text
qsrepair autofix
```

3. Wait for **complete**. Restart, then copy the exact `qsrepair verify` command printed by the plugin. Verify before opening trades. Test a purchase and sale and compare purchases with new items. You can remove the JAR at shutdown after verification.

No scan ID or file editing is needed for autofix. It updates eligible listings and matching stock in place. The automatic rules cover standard formatting, simple models, recognized rune tooltip flags and **68 known text changes across 66 item IDs**. The item ID, old and new text and model values are checked for known text changes. Unknown names and lore are left for review. Extra state and unsupported inventories remain protected.

### Prefer a preview?

Run `qsrepair scan` instead. It prints the exact apply command with the scan number filled in. Optional text changes get separate commands. Check those differences before running a reviewed command. The generated `review.txt` is a report only. Editing it cannot approve a shop. In-game players and RCON cannot run these maintenance commands.

### Recovery and scope

Use `qsrepair stop` to stop between shops. If you see **STOP**, keep trades paused and inspect the affected shop. Each write run saves private records in `plugins/ShopRepair/<run>/`. The printed `qsrepair undo` command is for recovery before stock changes, newest run first. World and database saves are separate.

Direct single chests only. No ongoing background repair. Tested with Paper 26.3 build 273, Java 25, Slimefun Legacy 4.1.84-hotfix.1, QuickShop-Hikari 6.3.0.5 and local H2. **50/50 automatic repairs verified after restart and rolled back** in an isolated test. Live economy transactions, MySQL and other builds remain unverified. No Folia support.

**RC2 SHA-256** `babb40bb31d61a72f9c6c4c3503332160d253a75af22407b5d9ac6dedbcba152`
