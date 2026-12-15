# Review of v84 Java model fallbacks

A static check of the staged Java v2 pack found 12 missing model paths in every tested client. The two player-head selectors use a missing base for 33 reset thresholds each. The copper chestplate selector uses 11 missing trim paths in the default and 92 resets. Only one player-head selector applies to a given client, so each client encounters 1,056 unresolved references. These are counts of JSON references. They do not measure affected players or distinct broken items.

The review builder changes three Java ZIP members. It preserves the dynamic player-head renderer and each layer's existing transformation while redirecting the invalid bases to `minecraft:item/template_skull`. It removes an extra `trims/` segment from vanilla copper chestplate models. All other members retain their exact uncompressed bytes. The companion changes only the Java checksum comment in the YAML and the two hashes in its checksum file. All 2,596 numeric assignments remain identical.

## Reproduce the review

Use the three exact review ZIPs in the v84 review dated December 11 and the core map at `528a9f89851f58b09c3b8734df2dcdbdfededd5b`. The script checks all three SHA-256 pins before opening either archive.

Supply unmodified local Minecraft Java client JARs for 1.21.11, 26.1, 26.1.2, 26.2, 26.3 and 26.4 under their version names, for example `clients/26.4.jar`. Use the `downloads.client` entry from each version in the [Mojang version manifest](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json). The script checks the pinned SHA-256 digests and reads the JARs as ZIPs. It never executes or redistributes the clients.

Run from the core repository root with an unused output directory.

```sh
git show 528a9f89851f58b09c3b8734df2dcdbdfededd5b:src/main/resources/item-models.yml > inputs/old-map.yml
python3 scripts/repair_v84_java_fallbacks.py \
  --java inputs/SlimefunLegacyRPv2.zip \
  --models inputs/SlimefunRP-item-models-yml.zip \
  --source-map inputs/old-map.yml \
  --clients clients --output review-java
python3 scripts/rebind_v84_geyser_review.py --review inputs --repaired review-java --output review-set
SFL_V84_REVIEW=inputs SFL_V84_REPAIRED=review-java python3 -m unittest scripts.test_repair_v84_java_fallbacks scripts.test_rebind_v84_geyser_review
```

## What the result covers

The builder resolves each client's active overlays from its resource format. It checks all 437 selectors for direct `model` and `base` references against the effective pack and client. On 26.4, format 104.0, all 19,449 references resolve after repair. The default and 37 player-head resets match the vanilla special renderer and transform. The default and 92 copper chestplate resets match the vanilla trim selector. The builder checks 34 pet routes and their immediate resets against the effective pack fallback, plus 458 InfinityExpansion2 carrier and model pairs in each layer.

On Python 3.12.16 with zlib 1.3.2 the normal and optimized runs produced these identical review hashes. ZIP compression may vary on other runtimes.

| Review file | SHA-256 |
| --- | --- |
| SlimefunLegacyRPv2.zip | `bf19a092f57776296d294a269ba10b67a36fdf04db2ab949ecdf04e0a3b2465b` |
| SlimefunRP-item-models-yml.zip | `37a18da7c25788bbc8350474f74761e7e96c9d1c7cbcd7cd9b5d8c8d1c80f574` |
| item-models.yml | `cf392988d127240cb9dd8a2c72ec87f8c7f8a04523b44ce189f8ba2d1a164805` |
| SlimefunLegacyRP_Geyser.zip | `b9942f4bc8b2fc1415b192f5926d6bbf45fa69a3d3d0dcd141aa484802b62690` |

## Companion and upgrade safety

The Geyser builder uses the December 11 review archive with SHA-256 `696bef7b0a2a1f8e6ea08fb20fce2d33ab8ec10058cd08f0ac7641f2f714c96c`. The previous outer ZIP pinned at `7dd4ceb0` was unavailable. All 29 Geyser runtime files match the recovered review, including the 1.0.9 mcpack. Only README and provenance change. Keep one version of the Slimefun pack in the active directory. Fixed archive validation catches older versioned companions under case variants and ZIP extensions. This check cannot inspect other server packs or registrations by plugins.

The new staging manifest, core map checksum, Doctor fingerprint and manual ZIP refer to the same bytes. Updating a checksum comment changed the fingerprint. Complete an unfinished operation with its original matching core, map and journal before changing builds. Existing items already on these numbers require no repair solely for this artwork change.

## Remaining checks

The set remains in staging. Official source IDs, per-file distribution review, native Geyser admission and actual client checks remain open. Of the 2,596 Java assignments, 349 have no corresponding Geyser number. Matching numbers also require visual verification.

Static selectors alone cannot establish texture-atlas coverage, all live carrier choices, skin appearance, or 3D rendering. In particular, the older 26.1 layer inherits the base zombie and creeper fallbacks without their newer transform. The 26.2 overlay supplies the newer transform on 26.2 through 26.4. Check real clients with a custom skin and no model data, a pet and its adjacent reset, ordinary trimmed copper armor, and IE2 mob cards before distribution.
