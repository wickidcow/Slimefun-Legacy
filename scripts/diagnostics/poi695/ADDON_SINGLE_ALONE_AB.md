# POI #695 — original A22 + LuckyBlocks or MagicExpansion, no Bfirst3

**Diagnostic-only, source-pinned regression isolation. Never a v4.1.84 release or exception waiver.**

## Why this is the next contrast

The authentic Paper26.3/273 shutdown POI failures at chunks (253,253) and (259,259) have repeatedly reproduced in the original full45-addon loaded environment with the same minimal one-class getChunkAt+ticket plugin and a generated remote chunk, while a pre-generated 81-full region remains clean.

The original source-pinned A22 cohort alone and B21 cohort alone were clean. A22 + Bfirst6 genuinely failed; A22 + Bfirst3 (InfinityExpansion2, JustEnoughGuide, LiteXpansion) and A22 + Bnext3 (LuckyBlocks, MagicExpansion, MilitaryArsenal) were each clean. [PR #710](https://github.com/wickidcow/Slimefun-Legacy/pull/710#issuecomment-7448365824) then held A22+Bfirst3 fixed and added one B-next3 member at a time:

- **+ LuckyBlocks**: genuine on-demand two-POI failure after STOP, prepared 81 FULL clean, frozen world 201/201 hashed files intact.
- **+ MagicExpansion**: another genuine on-demand two-POI failure after STOP, prepared 81 FULL clean, frozen world 201/201 SHA and size receipts intact.
- **+ MilitaryArsenal**: clean on demand and prepared.

**Neither failure proves LuckyBlocks or MagicExpansion itself illegally touched Paper's POI data.** The red condition is conditional on A22+Bfirst3; the first three B addons have not yet been independently removed from these one-addition negatives. This test removes all Bfirst3 together and asks whether the previous conditional failures require them.

## Two predeclared 23-additional-addon controls

Keep the original stable Slimefun core v4.1.83, Networks1.0.70, FluffyMachines26.2.26, WorldEdit and original frozen 22 cohort-A addons, and add **only one** of:

- `A_B_LUCKY_ONLY`: LuckyBlocks (23 other original addons loaded; **no** InfinityExpansion2/JustEnoughGuide/LiteXpansion/MagicExpansion/MilitaryArsenal).
- `A_B_MAGIC_ONLY`: MagicExpansion **original official v1.1.23** (23 other addons loaded; no InfinityExpansion2/JustEnoughGuide/LiteXpansion/LuckyBlocks/MilitaryArsenal).

This is a dependency-valid split with all selected original manifest JAR bytes unmodified. The source requires the original complete r160 45-addon manifest and verifies each selected JAR's source repo/commit, SHA-256 and actual enable in two clean bootstrap cycles.

Original failed-source run47517682994 attempt2 inputs are immutable: Paper26.3/273 SHA256 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364, core JAR SHA 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31, original r160 addon bundle SHA 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9, recorded seed -5989838413632257055. No earlier generated world, POI region, plugin database, stale config, inventory state or newer/alternate addon release is imported.

Each Java25 job clones two identical stopped-worlds after genuine clean bootstrap boots. Both arms run the exact one-class minimal getChunkAt(256,256), add plugin ticket, remove on disable operation; no actual Fluffy/Networks machine transactions. The prepared arm first individually generates, releases and checks all **81** surrounding chunks at status minecraft:full, with 81 unique console receipts and no remaining forced tickets. The on-demand arm requests the fresh remote chunk and then normally stops after command completion. All original full console lines are checked after JVM exit0 or failure; any real off-main POI, ERROR, watchdog, missing ticket or addon enable, wrong source SHA, incomplete preparation or forced kill remains a **red** result. Its stopped world is preserved with an independent per-file size/SHA inventory. Never retry a genuine POI failure.

## Interpretation

If one of these A22+one JAR groups reproduces the error, the Bfirst3 additions are unnecessary in that one fixed-seed workload, but no plugin bug or upstream responsibility is established. If both are clean, interactions between that one addon and one or more of Bfirst3 (or aggregate plugin load) remain necessary under this configuration, and further single-addition tests can isolate which background combination matters. Even a clean run does not cancel earlier genuine negative evidence.

Core master, required native release gates, addons, Doctor histories and published Slimefun v4.1.83 artifacts are unchanged. [Core #695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) remains OPEN, diagnostic PRs draft/unmerged, and **v4.1.84 unpublished**.
