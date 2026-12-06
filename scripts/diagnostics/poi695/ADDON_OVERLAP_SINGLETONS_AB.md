# POI #695 — one-at-a-time second-triple additions to the clean first triple

**Diagnostic only. Never release approval, exception waiver or a fix attribution.**

## Exact observed contrast

Original pinned Paper26.3/273 and fixed seed -5989838413632257055, original Slimefun Legacy v4.1.83 core, source-identical original 45-addon r160, original WorldEdit and the unchanged minimal Java25 Paper getChunkAt/ticket helper have established these independently reviewed cases:

- [#706](https://github.com/wickidcow/Slimefun-Legacy/pull/706): disjoint A22 and B21 original-addon cohorts each clean on-demand and 81 FULL prepared.
- [#707](https://github.com/wickidcow/Slimefun-Legacy/pull/707): A22+Bfirst11 genuine POI FAIL after STOP at chunks (253,253) and (259,259); A22+Blast10 clean.
- [#708](https://github.com/wickidcow/Slimefun-Legacy/pull/708): A22+Bfirst6 also genuine two-POI FAIL, stopped-world archive checksum verified; A22+Bnext5 clean.
- [#709](https://github.com/wickidcow/Slimefun-Legacy/pull/709): A22+Bfirst3 (InfinityExpansion2, JustEnoughGuide, LiteXpansion) **clean**; A22+Bnext3 (LuckyBlocks, MagicExpansion, MilitaryArsenal) **clean**; all six together from #708 **red**.

These results narrow a conditional combination or workload threshold. There is **no established individual misbehaving addon or proven fix for upstream Paper shutdown dispatch**. The original genuine failure archives and red release gate must remain unchanged.

## Prespecified one-at-a-time factorization

The original official r160 manifest has 45 source repositories, with Networks and FluffyMachines already in the validated base. Sort the other 43 original sources; hold A22 fixed and B's first three fixed, then add precisely ONE from B's following three:

1. **A_B_FIRST3_LUCKY**: A22 + InfinityExpansion2 + JustEnoughGuide + LiteXpansion + LuckyBlocks = 26 additional addons.
2. **A_B_FIRST3_MAGIC**: same first25 + MagicExpansion = 26 additional addons.
3. **A_B_FIRST3_MILITARY**: same first25 + MilitaryArsenal = 26 additional addons.

These three controls must not silently stage a second of the three added addons. They are 26/26/26 original **immutable** official addon JARs, plus the same core+Networks1.0.70+FluffyMachines26.2.26+WorldEdit baseline. All selected addons' **actual source versions must enable** on both real clean bootstrap cycles and each native arm.

The exact original failed-world tar is checked for its pinned SHA256; original Paper26.3/build273 server SHA256 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364. Original Slimefun core JAR SHA256 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31 and r160 official 45-addon bundle SHA256 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9. All files must match their immutable SHA manifest and use fresh world/config/plugin state, **never** previously failed world/POI data.

Each independent GitHub Actions Java25 job clones an identical stopped baseline world. On-demand performs one synchronous getChunkAt(256,256), adds one plugin ticket, then requests normal STOP after its command marker; its onDisable hook removes that same ticket. Prepared generates all 81 surrounding chunks with 81 unique command acknowledgements, verifies 81/81 saved NBT chunks FULL and all force-loaded chunks cleared, then runs **the same** minimal plugin request/STOP. No Networks/Fluffy/Paxel item/machine actions are executed.

Any genuine late POI off-main, ERROR, watchdog, missing addon enable, incorrect jar hash, incomplete 81 FULL preparation, nonclean Java exit or missing ticket-removal receipt remains **FAIL**, even when the helper printed PASS. Failed stopped worlds get separately frozen SHA/byte-inventory artifacts and **no real native failure is retried**.

## Interpretation rules

- One of the 26-addon groups red while other two clean: that one addition may be *sufficient in the A22+Bfirst3 environment* on this seed/run. Repeat with controlled removal and additional seeds for attribution; do **not** automatically call its implementation the source of Paper's illegal worker dispatch.
- All three clean: pairwise/additive interactions involving at least two of Lucky/Magic/Military, aggregate plugin count or nondeterministic timing remain live; the original six-addon red negative still stands.
- Two or three red: core A22+Bfirst3 is near a workload threshold, or more than one addon can trigger the condition; isolate differences under identical existing constraints.

No production code, required full-stack release workflow, core master, existing artifact, saved-item/Doctor migration or v4.1.84 published release was changed. Keep [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) OPEN, every diagnostic PR draft/unmerged and original genuine failures preserved.
