# POI #695 — original Slimefun Core + Networks + FluffyMachines only

**Diagnostic only, never Slimefun Legacy release clearance.**

Independent evidence at the same pinned Paper26.3/273 binary and original failed-world seed -5989838413632257055:

- [PR #701](https://github.com/wickidcow/Slimefun-Legacy/pull/701#issuecomment-7444436446) Paper plus only the minimal ticket plugin: both on-demand and pre-generated clean.
- [PR #703](https://github.com/wickidcow/Slimefun-Legacy/pull/703#issuecomment-7444620976) original Slimefun core plus minimal ticket: both clean, despite 80/81 remote chunks incompletely generated in the on-demand world.
- [PR #702](https://github.com/wickidcow/Slimefun-Legacy/pull/702#issuecomment-7444563208) original core plus all 45 official addons and WorldEdit plus identical minimal ticket: on-demand genuinely fails after STOP with two off-main POI violations at (253,253), (259,259), while the prepared 81 FULL arm passes.

The [original full native R135 #700](https://github.com/wickidcow/Slimefun-Legacy/pull/700#issuecomment-7444122610) has the same red/green split, so targeted item transactions are **not necessary** for that failure. The next question is whether the core plus the two original associated addons are sufficient, or whether other addons and/or aggregate workload are required.

## Exact staged dependency-valid subset

From the SAME genuine failed run **47517682994 attempt 2**, extract only the original Paper26.3/273 server Jar and runtime dependencies, original core Jar SHA256 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31, and these TWO source-hash-validated official addon JARs from the original r160 bundle SHA256 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9:

- SF_Networks1.0.70.jar (plugin name Networks, dependency on Slimefun, other integrations soft)
- SF_FluffyMachines26.2.26.jar (plugin name FluffyMachines, required dependency on Slimefun)

The three production JARs are unchanged official bytes. No WorldEdit, other 43 addons, old world/POI/plugin DB, item recipes in a test fixture, or replacement jars. Build one fresh world with the original seed and require two complete clean boots with **all three** Slimefun, Networks and FluffyMachines exact versions enabled, and the prior clean core shutdown verified on boot two.

Clone that stopped world into two identical arms. Both receive the same one-class Java25 MinimalTicketProbe.jar and must have exactly **four direct plugin JARs** verified by SHA. The only native test command performs the single synchronous getChunkAt(256,256), adds one plugin ticket and removes it during onDisable. It does NOT create a Slimefun barrel, tick it, open a Networks adapter, move items or use Paxel recipes.

On-demand native: send minimal command, record seed/ticket/request/command completion exactly once, normal STOP, check entire final console through Paper's strict POI/ERROR/watchdog classifier.

Pre-generated native: generate the same 9x9 (81 chunks) via individually acknowledged forceload/add/remove/query operations, require 81 of 81 NBT statuses FULL, all forceloads removed and a clean separate stop, then run the identical minimal command with identical plugin bytes and stop.

Any authentic off-main POI thread exception after a command PASS remains a **FAILED** diagnostic even when Java exit is 0. Freeze stopped worlds with exact per-file SHA/size receipts on any native failure. Never retry a real failure, ignore a red console, change the original Paper binary/seed or alter production Slimefun/addon code.

## How to interpret

If this three-plugin subset reproduces the two-coordinate negative, next isolate Networks and Fluffy individually, with the same source IDs and strict startup/stop gates. If it remains clean, other addon(s) or aggregated startup workload/timing must be tested with dependency-valid subsets, not guessed from Java stack text. Even a reproducible failure in a subset does **not** attribute Paper's underlying cross-thread dispatch defect to one plugin without source/task tracing.

Keep [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) OPEN, all stacked diagnostics draft/unmerged, and v4.1.84 UNPUBLISHED.
