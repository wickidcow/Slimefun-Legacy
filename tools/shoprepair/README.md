# ShopRepair

A temporary maintenance plugin for **Slimefun Legacy shops managed by QuickShop-Hikari**. Compare existing listings and direct single-chest stock with the items registered on your server. Correct eligible inconsistencies without rebuilding shops.

**0.2.0-rc2 • Pre-release** | [Test results](TESTING.md) | [Release notes](RELEASE.md)

## Before you start

Use an isolated copy first. The tested setup was Paper 26.3 build 273, Java 25, Slimefun Legacy 4.1.84-hotfix.1 and QuickShop-Hikari 6.3.0.5 with local H2. The version check also accepts Hikari 6.3.0.4. Use the JAR in your plugins folder, keep the dependencies installed, and restart normally. Keep only one ShopRepair JAR. Do not use plugin reloaders.

Use a maintenance window with **zero players**, block new connections, stop automated stock movement and keep a recoverable copy of your worlds and shop database. ShopRepair checks for players but cannot lock all third-party inventory access. It reads existing chunks asynchronously in groups. Chunk loading may activate other plugins. No Folia support.

## One-command repair

Run **`qsrepair autofix`** once in the local server console after startup. This writes eligible repairs immediately and creates recovery records automatically. No prior scan, run number or file editing is required. After restarting, copy the printed `qsrepair verify` command including its run number. Keep trades paused until verification succeeds.

The automatic and standard paths recognize 68 exact display transitions across 66 item IDs. The bundled table contains only item IDs and SHA-256 digests of the ID, old display and new display joined with line feeds. Each display is compact JSON containing the plain name, nonblank lore lines and model floats. Matching still requires a compatible material, amount and remaining metadata. The table contains no shop approvals. Unknown names and lore stay unchanged unless the administrator explicitly uses a reviewed command.

Use the preview path below if you have intentional custom styling or models. The plugin writes review.txt for reference only. Editing that report does not grant approval. Each unrecognized but reviewable shop gets an optional console command with its actual IDs filled in. Check the text before using it. Keep filesystem access to the plugin directory limited to trusted admins.

## Optional preview and selective repair

1. Run `qsrepair status`, then `qsrepair scan`. Wait for **complete**. Scanning writes reports only. Its number is the **scan ID**.
2. Open `plugins/ShopRepair/review-<scan>/review.txt`. Review the listing and stock differences. If shops were skipped, see `deferred.txt` in the same folder. Some items can have identical visible text but different formatting. Intentional custom models may be replaced. Treat these reports and all recovery files as private.
3. Try one standard candidate with `qsrepair apply <scan> <shop>`. Replace placeholders with digits, omitting brackets. Each write command prints a new **run ID**. Keep every run ID.
4. Restart with players still disconnected. Run `qsrepair verify <run>`. Expect all recorded shops processed and zero deferred. Test a purchase against a freshly crafted item and a guide item, then a sale, on your isolated copy. Check quantities, price, balances and a same-material item with a different ID.
5. Scan again after testing or other changes. Apply the remaining standard candidates with `qsrepair apply <scan>`. For selected text changes, use `qsrepair reviewed <scan> <id,id>`. Wait for completion between commands. Restart and verify **each run ID** before allowing trades.

Use a comma-separated list without spaces. Approval is local to your scan. A changed shop, template or inventory can invalidate it. Run a fresh scan and review the new proposal. Never transfer a scan from a test server to production.

| Local console command | Effect |
| --- | --- |
| `qsrepair help` | List commands |
| `qsrepair status` | Check versions, players and active queue |
| `qsrepair autofix` | Repair eligible listings and stock now, leaving uncertain items alone |
| `qsrepair scan` | Preview only. Print ready-to-copy commands for eligible changes |
| `qsrepair apply <scan> [id,id]` | Apply standard changes, optionally only selected shops |
| `qsrepair reviewed <scan> <id,id>` | Apply only explicitly selected [review] text changes |
| `qsrepair stop` | Stop between shops. Earlier writes remain. Interrupted scans cannot authorize writes. |
| `qsrepair verify <run>` | Read back current listing, registered item, chest contents and persisted shop data |
| `qsrepair undo <run>` | Attempt guarded restoration before trading resumes |

All commands require the local server console. Operators in game and RCON cannot run maintenance. No automatic scan or item migration on startup.

## What can change

Standard repairs align display style, blank lore lines, simple model data and the additional tooltip flag on recognized runes with matching effects. The target must retain its Slimefun ID, material and quantity and match the locally registered template. Known name and lore migrations are eligible for automatic repair. Other text changes require explicit review. Read all selected changes, especially translated names, custom descriptions, counters, and addon items where lore stores state. A preview cannot distinguish all player customization from older plugin defaults.

Only existing direct single chests are supported. Unstackable items, extra persistent state on changed stacks, unresolved IDs, shared inventories, loot tables, complex models and other functional differences can be skipped. The tool does not migrate player inventories, machine storage, unrelated chests, recipes or the QuickShop matcher. It does not enforce agreement between all crafting plugins and the registry.

## Recovery

Each write saves a per-shop JSON record under `plugins/ShopRepair/<run>/` before attempting the change. It includes the original and target inventory, listing and shop terms. If you see STOP, leave trades disabled. Preserve that folder and the server log. Check the affected shop and use `qsrepair undo <run>` before trading if reversal is needed. Undo permits original or planned contents per slot and checks recorded terms. It refuses unexpected edits. For multiple runs, reverse in newest-first order. After undo, restart and rescan. Verification tests the repaired state, not the restored old state.

A world save and Hikari database write are separate operations. Recovery records cannot reverse completed transactions, restore missing shops or guarantee crash recovery. If state has diverged, reconcile the specific shop or restore a consistent world/database backup. Once satisfied, stop the server and remove the JAR. Keep recovery files private and out of Git.

## Build from source

Use JDK 25 and Bash on Linux with an initialized Paper server and locally supplied dependency JARs. The build uses absolute paths and does not download or redistribute dependencies.

```bash
export PAPER_HOME=/path/to/paper
export HIKARI_JAR=/path/to/QuickShop-Hikari.jar
export SLIMEFUN_JAR=/path/to/Slimefun-Legacy.jar
bash build.sh
```

Output is `build/QuickShop_Hikari_Repair-0.2.0-rc2.jar`. The code uses Hikari APIs including a deprecated price accessor. Recheck source compatibility before targeting later versions.
