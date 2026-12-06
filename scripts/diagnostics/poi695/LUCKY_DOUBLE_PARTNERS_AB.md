# POI #695 — LuckyBlocks plus two of the original first three partners

Diagnostic only. The original [#710 red Lucky condition](https://github.com/wickidcow/Slimefun-Legacy/pull/710) had genuine post-STOP off-main POI failures; the [#711 Lucky-only condition](https://github.com/wickidcow/Slimefun-Legacy/pull/711) passed. All three Lucky single-partner jobs in [#712 run 47588491369](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47588491369) completed SUCCESS with typed both-arms-clean results: IE2 job 145889060345, JEG job 145889060286 and LiteXpansion job 145889060302. The Magic jobs are separate and are not assumed to pass.

This next independent matrix holds A22, Slimefun 4.1.83, Networks 1.0.70, FluffyMachines 26.2.26, WorldEdit and LuckyBlocks fixed and stages precisely two Bfirst3 partners:

| Group | Partners |
| --- | --- |
| A_B_LUCKY_IE2_JEG | InfinityExpansion2 + JustEnoughGuide |
| A_B_LUCKY_IE2_LITE | InfinityExpansion2 + LiteXpansion |
| A_B_LUCKY_JEG_LITE | JustEnoughGuide + LiteXpansion |

Each contains 25 extra addons, four original baseline providers and one minimal helper. Use the original Paper26.3/273 SHA, Java25, immutable original core and r160 bundle, seed -5989838413632257055, two clean bootstrap exits, one minimal synchronous getChunkAt(256,256) ticket operation, normal STOP, and a separate 81/81 FULL pregeneration arm. Retain complete console logs, source receipts and every genuine stopped-world negative. No retries, exception suppression, changed runtime pin, or production code.

A red group establishes conditional sufficiency only in this exact tested environment. All three clean would leave a three-partner interaction, workload threshold or nondeterministic timing plausible; neither result proves an individual addon initiated the illegal Paper dispatch. #695 remains open, v4.1.84 remains unpublished, and diagnostics remain draft/unmerged.