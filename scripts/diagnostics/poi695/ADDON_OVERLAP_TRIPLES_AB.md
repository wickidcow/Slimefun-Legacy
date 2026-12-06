# POI #695 — split the genuine six-addon interaction into three and three

**Diagnostic only. This does not release v4.1.84 or change any production Slimefun/addon code.**

## Exact negative evidence

The original full45-plus-WorldEdit minimal Paper API ticket test on Paper26.3/273 genuinely failed at shutdown with two distinct off-main POI worker events at chunks **(253,253)** and **(259,259)**. Earlier source-pinned A22-only and B21-only cohorts independently passed. Combining A22 with the first B11 reproduced the exact original fault, whereas A22 with B-last10 passed.

Next [PR #708 exact 28/27 split](https://github.com/wickidcow/Slimefun-Legacy/pull/708) retained immutable original source and seed. The **A22 + first six B** (28 additional addons) native test **genuinely FAILED** with two primary POI errors at those same exact chunks on Paper Common Worker #0 after STOP, while its 81/81 FULL prepared control passed. Its first-fault archive has **201/201** SHA and byte-size-inventoried files verified independently. In this specific run the POI errors were logged just *before* the minimal plugin's successful ticket-removal line, unlike the earlier real failures where the removal preceded the POI logs. This is a real scheduling variation and should not be omitted or attributed to ticket release.

The companion **A22 + B entries 7–11** (27 additional addons) passed both arms with 0 POI errors and 81 FULL prepared chunks.

The implicated six B addons, in source-name order, are:

1. InfinityExpansion2.
2. JustEnoughGuide.
3. LiteXpansion.
4. LuckyBlocks.
5. MagicExpansion.
6. MilitaryArsenal.

**This is a conditional group interaction with A22, not evidence any listed addon itself illegally accessed POI off-thread.** The six together are sufficient for the observed red test, and another five are not sufficient in the same baseline, but an individual candidate has not been isolated.

## Prespecified source-bisect

To test a smaller interaction, both independent CI jobs keep the **same A22 addons** and the exact original four-provider baseline (Slimefun core v4.1.83 + Networks v1.0.70 + FluffyMachines v26.2.26 + WorldEdit runtime), and add only:

- **A_B_FIRST3**: InfinityExpansion2 + JustEnoughGuide + LiteXpansion (25 additional official addon JARs including A22).
- **A_B_NEXT3**: LuckyBlocks + MagicExpansion + MilitaryArsenal (also 25 additional addon JARs including A22).

Each selected addon must match the original r160 manifest SHA and actually enable. Each independent run starts from an identical fresh world generated with original seed **-5989838413632257055**, using the original Paper 26.3/273 JAR SHA **2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364**, the original Slimefun core SHA **9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31**, and official bundled addon ZIP SHA **9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9**.

Both arms use the byte-identical one-class Java25 minimal Paper plugin: **one synchronous getChunkAt(256,256), one plugin chunk ticket addition, one removal during onDisable and normal STOP**. The prepared arm generates 81 individually acknowledged surrounding chunks, requires 81/81 FULL saved NBT statuses and clean preparation STOP, then repeats the same minimal operation. The original native console error/POI/watchdog gate remains unchanged. A real post-command error causes an immediate red result even after Java exit0, and preserves the stopped world with hash-inventory verification. No item/machine operations or Slimefun code rewrites occur, and **no genuine failure is retried**.

## How to interpret outcomes

If one triple produces the genuine negative and the other stays clean, divide only the implicated added three into smaller source-pinned subgroups while keeping A22 fixed. If both triples stay clean, all six together or a plugin-count/startup scheduling threshold may be needed. If both fail, isolate individual additions or workload boundaries before attributing fault. Even a uniquely reproducing plugin subset is not proof that the plugin is responsible for Paper's actual off-thread POI dispatch.

Keep [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) **OPEN**, all diagnostic PRs **draft/unmerged**, and **Slimefun Legacy v4.1.84 unpublished**. The original immutable failed-world captures and mandatory full-stack release gate are not modified.
