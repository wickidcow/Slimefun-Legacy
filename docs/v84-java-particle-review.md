# v84 Java particle textures

This review follows the [player-head and copper-trim repair](v84-java-fallback-review.md). It changes 21 of 12,381 Java pack entries. Each change adds one particle alias to a model that already has its texture. No images, sounds, selectors, numeric assignments or custom model data ranges changed.

The 17 Magic models have just one texture each. Ten variants inherit the change. The Infinity Workbench, Seared Tank and Smeltery Controller match both the vanilla cube face roles and the original v4.0.0 particle assignments. The SlimeTinker Spout uses its original front face. All three of its historical texture images match the current pack byte for byte.

## Client observations

An unmodified Java 26.4 demo client ran offline with an offscreen SDL display, Mesa llvmpipe, the menu assets and Java 25. A Java Flight Recorder sample in the title screen render method confirmed that startup reached the menu. The harness stopped each successful run there. An intermediate run ran out of resources after loading the atlases and was repeated with a 768 MiB heap.

| Pack SHA-256 prefix | Atlases | Missing model paths | Unresolved particle textures |
| --- | ---: | ---: | ---: |
| 144f4d5d | 12 | 12 | 34 |
| bf19a092 | 12 | 0 | 34 |
| a7cfeb06 | 12 | 0 | 3 |

The remaining models are `magic:other/nothing`, `magic:wands/staff_wolf` and `magic:wands/wandb`. The first has no texture and the wands have multiple choices. The existing sounds file refers to 14 unavailable OGG files, including two music entries. The historical releases provided no matching originals. The menu test did not check audio playback, multiplayer, actual items in hand, equipped armor or server delivery.

## Reproduction

Use the three exact review archives from core revision `5a42d156` in `fallback-set`, the [official Java v4.0.0 pack](https://github.com/wickidcow/SFL_RP_Official/releases/tag/v4.0.0) asset 619311918 as `historical.zip`, and six unmodified clients as described in the fallback review. The scripts verify the input digests. Use new output directories and the repository root.

```sh
python3 scripts/repair_v84_particles.py \
  --source fallback-set/SlimefunLegacyRPv2.zip --client clients/26.4.jar \
  --historical historical.zip --output particles
export SFL_FALLBACK_SET=fallback-set SFL_CLIENTS=clients
export SFL_PARTICLE_JAVA=particles/SlimefunLegacyRPv2.zip
python3 scripts/stage_v84_particle_review.py --review "$SFL_FALLBACK_SET" \
  --java "$SFL_PARTICLE_JAVA" --clients "$SFL_CLIENTS" --output staged
python3 -m unittest scripts.test_repair_v84_particles scripts.test_stage_v84_particle_review
cmp staged/item-models.yml src/main/resources/item-models.yml
cmp staged/proposed-pack-set.json compatibility/v84-pack-set.json
```

The six static reviews cover 437 selectors per client. On 26.4 all 19,449 references resolve. Each layer retains 458 InfinityExpansion2 carrier and model pairs. The model companion changes only its Java checksum comment and checksum file. The Geyser ZIP changes only its provenance record. The same 29 Geyser runtime files and the existing distribution review requirements remain in place.

## Server owners

All 2,596 assignments are identical to the previous review. Servers with those numbers have no reason to run another item repair for these particles. Finish any pending Doctor operation on its matching build before switching. The new checksum comment changes the migration fingerprint, so the new build refuses an earlier staging journal. Keep only one Slimefun Geyser pack installed. This set remains in staging pending the checks recorded in the manifest.
