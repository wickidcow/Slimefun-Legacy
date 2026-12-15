# Resource pack checks for Slimefun Legacy 4.1.84

On December 15, 2026, the [official staging job](https://github.com/wickidcow/SFL_RP_Official/actions/runs/49566723858) packaged the files from [fbd36540](https://github.com/wickidcow/SFL_RP_Official/commit/fbd36540992e7ea725c8c9c2b6f5b67793e0a419). Artifact 16892909907 had SHA-256 `eccde67c873ab791dd91cbb707abb553e068afafbc8bfabe53881b8d2156741a`. All three downloaded ZIPs and the review record matched the approved local files byte for byte.

The comparison used [core run 49461675516](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49461675516), artifact 16843335561. Its JAR had SHA-256 `a2790370eacfc85053dbc5bb2617242152a859cf72fb9e9df492b3548e82def4`. The test merge `210411d4` and integration branch head `8c0c8153` shared tree `01a2e55891ec2d9bc67b0c853e3f917b26769919`.

## What passed

- The source, embedded and companion copies of `item-models.yml` matched. The map contains 2,596 assignments. The JAR also carries the reviewed Doctor aliases.
- Both Java layers resolved 1,249 direct player-head models. Another 37 entries use the vanilla skull base. The checks covered 106 original IE2 IDs, 67 additional datacards and 458 exact carrier and model combinations per layer. The four repaired machines are part of the original 106.
- The armor check covered 127 routes. The Geyser member review covered all 32 outer files. The 23 mapping files and the complete 1.0.11 mcpack retained their reviewed bytes through metadata finalization.
- [Standalone Geyser 2.12.2 build 1333](https://github.com/wickidcow/SFL_RP_Official/actions/runs/49565619450) loaded 2,734 mapping rows and 90 skulls, registered 2,825 items including its built-in item, and shut down cleanly. No client or backend connected. This run made no claim about a 26.4 backend.

The [Java report](https://github.com/wickidcow/SFL_RP_Official/blob/5b5619ad7ad2be2b024c52ea10bd4cceec4f958f/review/evidence/v84-owner-java-visual-acceptance.md) describes the owner's observations on AlbionMC. The receiving ZIP digest, client version and pack order were unrecorded. The [Bedrock visual deferral](https://github.com/wickidcow/SFL_RP_Official/blob/5b5619ad7ad2be2b024c52ea10bd4cceec4f958f/review/evidence/v84-owner-bedrock-visual-deferral.md) applies only to these runtime files. Connected Bedrock rendering, tint, trims, animation and worn armor remain unverified.

## Repeat the offline comparison

Extract the official staging artifact into a clean directory and supply the unmodified core JAR. Run from the repository root with the following variables set.

```sh
export SFL_V84_FINAL_PACK_DIR=/path/to/extracted-staging
export SFL_V84_JAVA_ZIP="$SFL_V84_FINAL_PACK_DIR/SlimefunLegacyRPv2.zip"
export SFL_V84_CORE_JAR=/path/to/Slimefun-Legacy-candidate.jar
python3 -m unittest scripts.test_verify_v84_pack_set scripts.test_verify_v84_companion_metadata scripts.test_verify_v84_texture_bundle
python3 -O -m unittest scripts.test_verify_v84_pack_set scripts.test_verify_v84_companion_metadata scripts.test_verify_v84_texture_bundle
```

## Public download verification

[Publisher run 49576032950](https://github.com/wickidcow/SFL_RP_Official/actions/runs/49576032950) released [v4.0.4](https://github.com/wickidcow/SFL_RP_Official/releases/tag/v4.0.4) from the same reviewed commit. Release 483447474 was the stable latest release before and after downloading all four public files. The hosted alias and Java v2 were byte-identical. The three archives matched staging byte for byte. The [manifest](../../compatibility/v84-pack-set.json) records all four asset IDs, the source commit and the reviewed hashes. Repeat the five-file checks against the final core and addon archive before publishing Slimefun Legacy.
