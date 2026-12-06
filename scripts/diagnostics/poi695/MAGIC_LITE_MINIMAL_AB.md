# POI #695 — Original MagicExpansion/LiteXpansion without A22

Diagnostic only. The exact source-pinned A22 + MagicExpansion 1.1.23 + LiteXpansion 1.0.3 condition in [#712](https://github.com/wickidcow/Slimefun-Legacy/pull/712) emitted a genuine POI failure (job 145889060273), with preserved world artifact 15961664439. A22 + Magic + IE2 and A22 + Magic + JEG passed. All three Lucky single-partner and all three [#713](https://github.com/wickidcow/Slimefun-Legacy/pull/713) Lucky double-partner conditions passed. Neither addon is proven to initiate the illegal Paper dispatch.

This next matrix removes the entire A22 cohort. Hold the original four providers (Slimefun 4.1.83, Networks 1.0.70, FluffyMachines 26.2.26 and WorldEdit) fixed and select exactly one of these original manifest-pinned conditions:

| Group | Original additions |
| --- | --- |
| B_MAGIC_ONLY | MagicExpansion 1.1.23 |
| B_LITE_ONLY | LiteXpansion 1.0.3 |
| B_MAGIC_LITE | MagicExpansion 1.1.23 + LiteXpansion 1.0.3 |

Both source plugin descriptors declare Slimefun as their only hard dependency. Optional dependencies are deliberately not introduced; a failed enable is a setup failure, not a clean native result. Source selection is fail-closed on roster, JAR hash and exact runtime enable receipts.

Keep the original Paper 26.3/273, Java 25, core/bundle SHA, seed, two clean bootstrap cycles, unchanged single-ticket operation, strict complete-log post-STOP classifier and separate 81/81 FULL control. Preserve genuine negative worlds and never rerun genuine failures. A red minimal pair would narrow conditional sufficiency to the quartet + pair; a clean pair would leave A22-dependent interactions or timing plausible. No production changes or release clearance.
