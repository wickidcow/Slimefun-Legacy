# POI #695 — full addon stack loaded, minimal Paper ticket command

**Test-only diagnostic, never Slimefun Legacy v4.1.84 release acceptance.**

The experiments now isolate three relevant conditions:

- [#699](https://github.com/wickidcow/Slimefun-Legacy/pull/699) uses vanilla Paper force-load commands and no plugins; both on-demand and prepared arms were clean.
- [#701](https://github.com/wickidcow/Slimefun-Legacy/pull/701) uses the same original Paper getChunkAt/addPluginChunkTicket/removePluginChunkTicket API with a **single minimal Paper plugin**, no Slimefun/addons; both arms had zero shutdown POI faults.
- [#700](https://github.com/wickidcow/Slimefun-Legacy/pull/700) uses the **full real Slimefun +45-addon native Networks/Fluffy/Paxel item-conservation command**; the on-demand arm genuinely failed after stop with two POI exceptions, while the identically pre-generated arm passed.

This experiment isolates the remaining factor between those controls: **load and enable the full frozen addon stack, but invoke only the minimal Paper ticket command (no native R135 machine/item operations).**

## Frozen source and world admission

Retrieve the same two immutable artifacts from the **first genuinely failed** core diagnostic [run 47517682994 attempt 2](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47517682994): native-r135-failure-47517682994-2 and full-stack-addon-bundle. The original exact Paper26.3 build273 SHA-256 is 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364, core JAR SHA-256 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31 and bundle SHA-256 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9.

Only Paper runtime libraries/versions, original core and **45 byte-verified official addon JARs plus WorldEdit** are brought forward. Do **not** reuse previous plugin databases, worlds, region/POI files, configs, cached Slimefun inventories, prior failing game state or test-helper JAR. Generate a new world with recorded original failure seed -5989838413632257055. Require two real clean startup/shutdown cycles and all required 45 addon-enable lines, then clone the same stopped baseline; compare level.dat SHA before any intervention.

Compile [MinimalTicketProbe.java](MinimalTicketProbe.java) against the pinned Paper classes using Java25. Copy the **same exact small test-helper JAR** to both arms, which now each have **exactly 48 direct plugin JARs** (45 original addons + Slimefun + WorldEdit + the minimal test helper). The helper must still perform exactly one synchronous getChunkAt(256,256), one addPluginChunkTicket and one disable-time removal, with no Slimefun machine test invocation.

## A/B comparison

- **On-demand:** one minimal Paper API command in the full addon environment, followed by original normal STOP as soon as the command-completion marker is observed.
- **Prepared:** the same addon environment from the same stopped world, generate 81 chunks of the 9x9 region with separately acknowledged vanilla force-load/add/remove/query calls, verify each is fully saved and force-load cleared, then execute the same minimal command.

Verify the complete finished console logs, real JVM exits, original core/addon/helper SHA-256, one successful ticket removal, all 45 required addon startup lines, independent seed UUID and exact original 81-chunk NBT generation Status. Any genuine POI off-main exception, watchdog warning, failed world-preparation step, missing amount/marker or unexpected plugin is **red**. Failed server worlds are preserved with bounded hash inventories; no native reruns or error allowlists.

## Causal interpretation

If the minimal API command fails only with the full addon environment, a loaded plugin workload or shutdown interaction is implicated; this **does not identify one offending addon**. If it stays clean, targeted Networks/Fluffy machine operations or their timing/other changes are a stronger next lead. The outcome may also be intermittent, and one clean test cannot cancel earlier genuine failures. Only a controlled follow-up isolating plugin subsets or operation stages could establish causality.

**No production Slimefun/Networks/Fluffy Java was edited, no published addon was replaced, no server pin or true release-error scanner changed.** Keep core [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open, diagnostic PRs #698–#701 under review, and v4.1.84 unpublished.
