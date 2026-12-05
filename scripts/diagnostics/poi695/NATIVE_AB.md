# POI #695 — exact full-addon native fixed-seed A/B

**Diagnostic only. This is NOT a v4.1.84 release or compatibility gate.** The original true Paper 26.3/273 failure at [run 47517682994, attempt 2](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47517682994) is immutable. Its first real frozen-world capture is artifact **15933826190**.

## Exact input pairing

The new workflow retrieves **two original artifacts from the same failing run**: the stopped-world capture and the full-stack-addon-bundle. The source checks the capture tar SHA-256 ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe, the exact 55,322,066-byte Paper 26.3/273 JAR SHA-256 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364, core JAR 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31, and 45-addon bundle 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9.

Only Paper runtime libraries/versions and 47 exact direct plugin JARs (45 official addon JARs + the core + WorldEdit) are extracted. The original test helper JAR, **all previously generated world data**, plugin databases, config, broken POI files and old results are **excluded**. Every included addon must match the immutable revision-160 manifest SHA-256. A fresh server uses original failure seed **-5989838413632257055** and a new world, so this does not merely replay a contaminated world.

Two real clean start/stop cycles must enable Slimefun 4.1.83 and all 45 addons; the second verifies the previous clean shutdown. An audit receipt, not an arbitrary bypass, is written only after both. Both arms are then cloned from this **identical stopped baseline** (including matching level.dat hash).

## Arms and unmodified native code

1. **On-demand native:** execute the exact compiled [R135FluffyNetworksProbe](../../runtime/r135_fluffy_networks/R135FluffyNetworksProbe.java), its Paxel and Networks/Fluffy item-conservation checks, existing one synchronous getChunkAt(256,256), one plugin ticket and release. Run through the original run_probe.py and its complete-log error classifier.
2. **Pre-generated native:** on a separate identical copy, generate chunks 252–260 in both axes with 81 individually acknowledged vanilla forceload/add/remove/query operations. Verify all **81/81 saved chunks** are minecraft:full and every forced chunk ticket has been removed. Only then execute the **same** R135 Java helper in the same native runner and strict failure gate.

Both native runs pass through build/full-stack-26.3 **sequentially**. This is required by the original fail-closed stopped-world collector. The completed runtime and any frozen failure archive are immediately moved to arm-specific subdirectories; neither run can overwrite the other. The original collector's exact disposable-path guard is unchanged.

On-demand execution is **not retried** if its real post-stop POI failure returns. The prepared arm is still attempted to measure a different intervention. Both retain the original server binary, seed, source/plugin/JAR hashes, item-conservation and Paxel criteria, trace parser, console analysis and process-exit checks. A new failure capture retains the actual stopped world and restored-config evidence. A PASS requires both arms clean; a genuine thread error always leaves the diagnostic workflow red.

## Interpretation

A clean prepared arm alongside a failing on-demand arm would support a **generation-lifecycle hypothesis**, not prove upstream Paper ownership, plugin innocence or a fix. A clean result from both also cannot cancel the original red run. Failed preparation, missing native output, wrong input hash, abnormal stop, watchdog, thread error or missing trace is never PASS. No production code, release asset, bundle pin, core master, historical tag, error allowlist or required full-stack workflow is modified.

Never merge diagnostic branches into the v4.1.84 release just because this separate experiment happens to pass. Keep [core #695](https://github.com/wickidcow/Slimefun-Legacy/issues/695), [PR #698](https://github.com/wickidcow/Slimefun-Legacy/pull/698) and [PR #699](https://github.com/wickidcow/Slimefun-Legacy/pull/699) under their own review gates.
