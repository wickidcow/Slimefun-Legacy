# Six original InfinityExpansion inventory icons for Geyser

This staging build extends the [cube and singularity review](v84-geyser-cube-icons.md). Six items reuse existing InfinityExpansion 2 inventory icons. The Java pack, item model numbers, 1.0.9 mcpack, UUIDs and Valhalla files stay unchanged. A server already running this exact Java pack and model map needs no Doctor pass for these mappings.

| Item | Java carrier | Model number | IE2 icon number | Next threshold | Priority |
| --- | --- | ---: | ---: | ---: | ---: |
| Infinite Ingot | iron_ingot | 2200606 | 2302058 | 2200615 | 0 |
| Infinity Matrix | nether_star | 2200607 | 2302066 | 2200610 | 10 |
| Void Ingot | netherite_ingot | 2200619 | 2302204 | 2201290 | 0 |
| Infinity Shovel | netherite_shovel | 2200651 | 2305128 | 2201302 | 10 |
| Infinite Machine Circuit | diamond | 2200680 | 2302062 | 2201411 | 0 |
| Void Capacitor | player_head | 2200682 | 2302198 | 2200685 | 0 |

## What the checks cover

The builder verifies the carrier, model numbers, model parent, visible pixels in every Java animation frame and animation metadata in the base pack and both overlays. Each Bedrock inventory icon matches the first frame. Infinity Axe differs in later frames and stays deferred.

Geyser treats these model numbers as lower bounds. Each new range ends at the next Java threshold on its carrier, including any reset to vanilla. The builder rejects additional priority conflicts with existing Slimefun or Valhalla mappings. Diamond Singularity would cover Infinite Machine Core on diamond blocks. Adding both would still cover the vanilla reset at 2200682 on that carrier. The Void Capacitor mapping at 2200682 applies only to player heads.

The [offline Geyser probe](../scripts/runtime/geyser_inventory/README.md) on build 1333 selected all 2,607 Slimefun and 507 Valhalla definitions at their declared values. The probe pins the original and expanded ZIPs independently. The expanded staging ZIP has SHA-256 `0dbd26a736320787b17c6687ac1dd304dea3b0b7f4eb7af0fe1cd5dfd9bc5458`. Of 2,596 assigned IDs, 2,274 have a numeric match and 322 remain unrepresented. Client rendering, live server behavior and rights to distribute the files still require review.

## Reproduce and test

Use Python with Pillow and the three exact #760 archives. The Geyser ZIP SHA-256 starts with `8f3b7a89`. The builder checks all three full digests and requires a new output directory.

```sh
export SFL_CUBE_SET=/path/to/cube-review
python3 scripts/stage_v84_infinity_icons.py --review "$SFL_CUBE_SET" --output infinity-review
python3 -m unittest scripts.test_stage_v84_infinity_icons
```

Inspect `infinity-icons.json` for per-item evidence. The generated manifest stays in staging. For an unchanged #760 test installation, stop the server, back up the mapping directory outside the server and replace only `Geyser-Spigot/custom_mappings/SlimefunLegacy-v84-additions.json`. Follow the archive README for other starting versions.

Restart and check for mapping warnings. Compare each item in inventory and in hand with the IE2 counterpart, the plain carrier and the next threshold. Check skull behavior, Valhalla equipment and any local custom values inside these ranges. To roll back the #760 upgrade, stop the server and restore the saved mapping file.
