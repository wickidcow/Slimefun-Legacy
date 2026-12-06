# POI #695 — LuckyBlocks or MagicExpansion with one original Bfirst3 partner

**Diagnostic only. No Slimefun Legacy release, error waiver, additive guilt finding or production mutation.**

The original [#710](https://github.com/wickidcow/Slimefun-Legacy/pull/710#issuecomment-7448365824) native experiment found a real on-demand shutdown POI failure when **A22 + InfinityExpansion2 + JustEnoughGuide + LiteXpansion + LuckyBlocks**, or with **MagicExpansion1.1.23** instead. The same A22+Bfirst3+MilitaryArsenal control passed. Errors occur at the exact original chunk coordinates (253,253) and (259,259), following successful command/ticket receipts but after server STOP. The pre-generated 81/81 FULL arms pass. These do **not** prove which addon causes Paper's off-main POI scheduling.

The new [#711](https://github.com/wickidcow/Slimefun-Legacy/pull/711) removed all three InfinityExpansion2/JustEnoughGuide/LiteXpansion additions. Independently checked original A22+LuckyBlocks and A22+published MagicExpansion1.1.23 native runs both **PASS** on demand and pre-generated. Both exact source archives have CRC PASS, all 5 unique complete console receipt hashes match, original core/45-addon bundle identities unchanged and no POI/ERROR/watchdog. This establishes a **conditional interaction** in the observed workloads, not an individual plugin culprit.

## Six disjoint single-partner controls

Hold the exact previously clean A22 cohort, original Paper26.3/273, Slimefun core, Networks1.0.70, FluffyMachines26.2.26, WorldEdit, fixed original seed -5989838413632257055 and one-class Java25 ticket probe. Add only these two other source-pinned B addons:

| Condition | Added to original A22 |
|---|---|
| A_B_LUCKY_IE2 | LuckyBlocks + InfinityExpansion2 |
| A_B_LUCKY_JEG | LuckyBlocks + JustEnoughGuide |
| A_B_LUCKY_LITE | LuckyBlocks + LiteXpansion |
| A_B_MAGIC_IE2 | Published MagicExpansion1.1.23 + InfinityExpansion2 |
| A_B_MAGIC_JEG | Published MagicExpansion1.1.23 + JustEnoughGuide |
| A_B_MAGIC_LITE | Published MagicExpansion1.1.23 + LiteXpansion |

Each test stages exactly 24 other official addons plus the four source-pinned base providers and one minimal helper (29 direct JARs). No other two members of Bfirst3, no additional B cohort, no alternate updated Magic JARs, no historic world/POI/database, and no machine/item-transfer operations.

Every control downloads only the immutable real failed [run 47517682994 attempt 2](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47517682994) Paper and original r160 addon bundle: Paper JAR SHA 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364, core SHA 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31, original ZIP SHA 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9.

Two clean genuine server bootstrap cycles must enable all selected addons. The paired world copies must share the same pre-run level.dat bytes. On-demand performs one synchronous getChunkAt(256,256), one ticket add and one onDisable remove, followed immediately by normal STOP. Prepared first executes 81 individually acknowledged forceload add/remove/query commands and verifies 81/81 FULL NBT chunks with no forced tickets, then performs the identical minimal request/ticket/STOP.

A real off-main POI error, watchdog, missing plugin enable, wrong SHA, incomplete preparation or abnormal stop is a **red** outcome. Save the original complete console and SHA-inventoried stopped-world negative, and do **not retry or suppress genuine failures**. Six conditions use a matrix with max-parallel 2 to avoid unnecessary simultaneous generation loads.

## Limits and next step

One clean pair is not proof of the absence of a nondeterministic fault. If a condition fails, test its two smaller components with the same A22 environment to determine whether the interaction is truly pair-specific; if all six pass, evaluate controlled two-member combinations among Bfirst3 before attributing any single plugin. The original real red #710 case remains immutable.

No production Java, addon bundle release, source version, Doctor identity, v83 tag, master or v84 release gate was changed. Keep [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open, all diagnostic PRs in draft, and **v4.1.84 unpublished**.
