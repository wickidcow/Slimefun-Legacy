# Geyser inventory icons for the original InfinityExpansion items

This staging revision adds six cube icons and 15 static singularity icons as new mappings to the optional Geyser server archive. The existing 1.0.9 mcpack, its UUIDs, the Java pack, and all model numbers are unchanged. Servers already testing this exact Java map do not need another Doctor pass for this change.

| Original item | Java carrier | Model number | Existing Bedrock inventory icon |
| --- | --- | ---: | --- |
| Compressed Cobblestone 1 | andesite | 2200639 | sfl_legacy.andesite_2302014 |
| Compressed Cobblestone 2 | andesite | 2200624 | sfl_legacy.andesite_2302016 |
| Compressed Cobblestone 3 | stone | 2200641 | sfl_legacy.andesite_2302018 |
| Compressed Cobblestone 4 | stone | 2200634 | sfl_legacy.stone_2302020 |
| Compressed Cobblestone 5 | polished_andesite | 2200636 | sfl_legacy.stone_2302022 |
| Machine Core | iron_block | 2200631 | sfl_legacy.iron_block_2302084 |

The additional singularities cover aluminum, coal, copper, emerald, gold, iron, lapis, lead, magnesium, netherite, quartz, redstone, silver, tin and zinc. All visible pixels in both animation strips match the IE2 equivalents. The Bedrock inventory icons match the first displayed frame. Diamond Singularity would mask Infinite Machine Core on diamond blocks. Infinity Singularity has different art. Both stay deferred.

## Threshold checks

Geyser 2.12.2 treats a legacy number as a lower bound. The first trial of Machine Core at 2200631 also selected its icon for Silver, Tin and Zinc Singularities. The final review adds their own thresholds. The builder rejects a lower mapping if it would take over another explicit non-default Java item before the next Geyser threshold.

The original pack had 64 priority overrides that prevented 96 Slimefun and 174 Valhalla rows from winning at their own thresholds. Restoring the default priority for those 64 rows retains 104 other overrides. The [native reader and comparator test](../scripts/runtime/geyser_inventory/README.md) on build 1333 selected all 2,601 Slimefun rows and all 507 Valhalla rows at their declared values. The comparison leaves fallback values between thresholds unverified.

## Staging instructions

Back up the Geyser folder outside the active server before testing. If the preceding 444f5e74 set is already installed unchanged, stop the staging server and replace the seven files listed at the end of the archive README under Geyser-Spigot/custom_mappings/. Keep the seven files together. Keep a single copy of the Slimefun mcpack active. On a fresh test server follow the installation guide in the optional archive. Preserve local customizations and unrelated packs.

Restart and check startup for conflicts. Inspect each original item alongside its IE2 equivalent and a plain vanilla carrier. Inspect the quartz block fallback at 2200636 separately. This Java reset has no corresponding Geyser row. Verify that each tier remains distinguishable in inventory and that existing item quantities are unchanged. Roll back by restoring the seven prior mapping files with the server stopped.

## Verification

The offline check resolves the base and both Java overlays, excludes fallback resets, checks the exact carrier and number, and rejects animated or nonuniform models. Each static cube texture of 16 by 16 pixels must match its IE2 equivalent and the existing Bedrock atlas icon in all RGBA channels. The Valhalla definitions do not use these carriers. The verifier checks all 21 new identifiers for collisions.

The archive now has 2,601 Slimefun mappings. Of 2,596 assigned IDs, 2,268 have a matching number. The other 328 still lack a number. This count alone cannot establish carrier parity, client rendering, block geometry, in-hand behavior or permission to redistribute the assets.

## Reproduce

Extract the three exact 444f5e74 review archives into a directory. Use Python with Pillow installed. The script checks input digests and requires a fresh output directory.

```sh
export SFL_PARTICLE_SET=/path/to/444f5e74
python3 scripts/stage_v84_cube_icons.py --review "$SFL_PARTICLE_SET" --output cube-review
cmp cube-review/proposed-pack-set.json compatibility/v84-pack-set.json
python3 -m unittest scripts.test_stage_v84_cube_icons
```
