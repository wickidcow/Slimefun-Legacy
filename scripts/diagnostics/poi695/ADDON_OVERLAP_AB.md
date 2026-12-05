# POI #695 — source-pinned 33/32 intersecting original addon cohorts

**Diagnostic-only. No plugin/gameplay source changes, no release gate waiver and no v4.1.84 publication.**

## Verified controls and new question

The exact original Paper26.3/273 server and original failed seed -5989838413632257055 have produced the following independently reviewed results:

- #701 one minimal Paper ticket plugin, no Slimefun/addons: clean on demand and prepared.
- #703 original Slimefun core only: clean on demand and prepared.
- #704 original Slimefun+Networks1.0.70+FluffyMachines26.2.26: clean.
- #705 adding the exact original WorldEdit runtime to that clean trio: clean.
- #706 source-pinned **cohort A** (22 other addons) and separately **cohort B** (21 other addons), each added to the same clean quartet: **both pass** in the [exact first-run matrix 47584756103](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47584756103), with full on-demand log checks and 81 FULL prepared chunks.
- **Original red control #702**: *all 45* addons with WorldEdit/core and the same minimal ticket plugin **fails after STOP** in the on-demand arm with two distinct POI off-main events at chunks (253,253) and (259,259); its fully prepared 81 FULL arm is clean, and the real failure world is captured.

A clean 22- or 21-addon arm is a narrow non-reproduction. The full-stack negative may require a cross-cohort interaction or aggregate loaded-plugin workload/timing, not a single addon that deterministically triggers a fault by itself. This follow-up tests **overlapping combinations that each include all 22 cohort-A members, plus half of cohort B**:

- `A_B_FIRST`: A's fixed 22 + the first 11 source-name-sorted B members, **33 other addons** on top of the original core+Networks+Fluffy+WorldEdit quartet.
- `A_B_LAST`: A's fixed 22 + the last 10 B members, **32 other addons** on that same quartet.

Both arms together cover all remaining original 43 addon source keys; both deliberately share cohort A to test whether either B half supplies a needed cross-group interaction. If neither fails, the next question is whether both B halves need to be present together, the overall plugin count is high enough, or the fault is intermittent.

## Immutable provenance and exact operation

Each independent GitHub Actions job downloads only the original successful artifact bundle and original failed-world evidence from **genuine run 47517682994 attempt 2**, never latest Maven or recompiled addons.

Fixed Paper26.3/build273 JAR SHA-256: 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364. Original core 4.1.83 JAR SHA-256: 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31. Original 45-addon r160 bundle SHA-256: 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9. Original seed: -5989838413632257055. WorldEdit and original Networks/Fluffy source JAR hashes checked separately.

No previous world/POI files, plugin databases, damaged config, inventory data or prior test helper are imported. All selected JARs must match the original SHA manifest and valid plugin descriptors; missing/disabled addons fail the bootstrap. Each job requires two real clean Java25 startup/shutdown cycles, with original core/Networks/Fluffy/WorldEdit and **all selected addons** visibly enabled. Two arms clone identical stopped-world data, verified by level.dat SHA.

The ONLY ticket operation is the existing minimal Java25 source from PR #701: one synchronous getChunkAt(256,256), one plugin chunk ticket addition and one removal during disable. Neither R135 item/machine operations nor player tasks are invoked. The on-demand arm then STOPS normally after command receipt. The prepared arm has 81 individually acknowledged vanilla force-load/add/remove/query calls, verifies 81/81 saved chunks FULL and all force tickets cleared, then runs the identical minimal command.

The entire finished console, real process exit, input SHA, plugin enable lines, marker/ticket receipts and 9×9 NBT status map are checked. A genuine POI off-main, watchdog or other ERROR after a helper PASS remains FAILED. Preserve the stopped world and per-file checksum receipt in its own artifact; do not rerun a real failure or suppress it.

## What different outcomes mean

If one 33/32 combination is red and the other green, subdivide the interacting B half with source-pinned control. If both are red, an A interaction or a loaded-count threshold may contribute; next test smaller cross-boundary sets or an explicitly pre-declared cardinality staircase. If both clean, larger combinations or a genuinely multi-addon condition may be needed. A result is never proof that an addon itself performed Paper's illegal cross-thread operation; preserve source-level attribution uncertainty.

No required release CI, core master, addon production Java, historical release, item ID, Slimefun Doctor or v4.1.84 tag is edited. Keep [issue #695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open and all diagnostic PRs draft/unmerged.
