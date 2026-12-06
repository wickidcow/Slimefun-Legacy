# POI #695 — Magic/Lite near-full, equal-size controls

The source-pinned #712 A22 + published MagicExpansion 1.1.23 + LiteXpansion 1.0.3 condition genuinely failed on shutdown. #715 with A22 removed, #716 with either disjoint A11 half, and [#717](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47663363584) with one quarter removed all passed their respective native controls. Four #717 jobs emitted typed both-arms-clean results. The original red remains immutable.

The next matrix holds the same original quartet and Magic/Lite pair fixed. Retain exactly 21 of the original A22 members, omitting one representative of each of the four prior quarters (no claim that these particular addons are defective).

| Group | Omitted original member | A addons retained | Extra addons including pair |
| --- | --- | --- | --- |
| A_MINUS_ALCHIMIA_MAGIC_LITE | SF_AlchimiaVitae | 21 | 23 |
| A_MINUS_EXTRAHEADS_MAGIC_LITE | SF_ExtraHeads | 21 | 23 |
| A_MINUS_FLOWERPOWER_MAGIC_LITE | SF_FlowerPower | 21 | 23 |
| A_MINUS_HOTBARPETS_MAGIC_LITE | SF_HotbarPets | 21 | 23 |

The reviewed pinned source descriptors for these four omitted addons require Slimefun; remaining plugins must still pass actual enable/clean-bootstrap checks. Optional integrations may change. All conditions have equal counts, but load weight and timing are not necessarily equal. Explicit roster, per-JAR hash and full original bundle checks remain mandatory. Keep exact Paper26.3/273, Java25, original seed and single-ticket/STOP operation, strict completed-log classifier, separate 81/81 FULL prepared control, and frozen worlds for genuine failures. None of these runs repeats the original negative. A red near-full subset may permit further reduction; four clean results would support (but not prove) a high-order or timing/load-dependent condition. No production change, pin change, retry of genuine negatives, or release clearance.
