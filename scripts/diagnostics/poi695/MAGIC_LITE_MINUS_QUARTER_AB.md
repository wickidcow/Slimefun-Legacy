# POI #695 — original Magic/Lite pair plus A22 minus one quarter

[PR #712](https://github.com/wickidcow/Slimefun-Legacy/pull/712) A22 + published MagicExpansion 1.1.23 + LiteXpansion 1.0.3 had a genuine post-STOP POI failure. #715 removed all A22 and passed the two singletons and pair. [#716 run 47611321278](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47611321278) passed both disjoint 11-member halves with the original pair held fixed (jobs 145961424064, 145961424505; typed both-arms-clean logs). This round tests four distinct cross-half conditions by removing a smaller block from the original genuine negative, rather than rerunning it.

| Condition | Omitted original A22 entries (one-based, inclusive) | A addons kept | Extra addons including fixed pair |
| --- | --- | --- | --- |
| A_MINUS_Q1_MAGIC_LITE | 1–5 | 17 | 19 |
| A_MINUS_Q2_MAGIC_LITE | 6–11 | 16 | 18 |
| A_MINUS_Q3_MAGIC_LITE | 12–16 | 17 | 19 |
| A_MINUS_Q4_MAGIC_LITE | 17–22 | 16 | 18 |

The omitted blocks are disjoint and exhaust the original ordered A22 roster; every retained set includes members of both prior clean halves. Full original A22 source identity and Magic/Lite pair identity are validated before staging, with unchanged 45-addon bundle SHA, per-JAR SHA, Paper26.3/273, Java25, original core/quartet and seed -5989838413632257055. Each condition has two clean actual bootstrap stops and exact plugin enable receipts, one synchronous minimal getChunkAt/ticket/STOP, and independent 81/81 FULL prepared control. True post-STOP errors remain failures with stopped-world capture. Missing dependencies/enables or infrastructure faults are not native clean results.

Counts differ by one between the five- and six-omission groups: comparisons at equal counts are particularly useful, but source identities and optional integrations also change. A failing subset narrows conditional sufficiency; passing subsets cannot rule out nondeterministic timing, larger workload or higher-order interaction. No causal assignment, retries of genuine negatives, pin changes, production code, release waiver or master changes. Keep #695 open and v4.1.84 held pending qualification.