# POI #695 — clean trio plus the exact original WorldEdit runtime

**Diagnostic only. This is not a Slimefun Legacy v4.1.84 release gate.**

The original [#700](https://github.com/wickidcow/Slimefun-Legacy/pull/700) real Networks/Fluffy conservation experiment and [#702](https://github.com/wickidcow/Slimefun-Legacy/pull/702#issuecomment-7444563208) 45-addon idle stack + minimal-ticket experiment **reproduced genuine Paper26.3 shutdown POI thread violations** at chunk (253,253) and (259,259) only when nearby chunks were generated on demand. The separately pre-generated 81/81 FULL controls passed.

By contrast, [#701 pure Paper minimal ticket](https://github.com/wickidcow/Slimefun-Legacy/pull/701), [#703 original core-only](https://github.com/wickidcow/Slimefun-Legacy/pull/703) and [#704 original core+Networks1.0.70+FluffyMachines26.2.26](https://github.com/wickidcow/Slimefun-Legacy/pull/704#issuecomment-7444704752) all passed both exact-seed on-demand and prepared arms. Thus the original Slimefun core and the associated two addon plugins are insufficient by themselves on those tested runs, but the full45 plus WorldEdit environment still fails. Next isolate WorldEdit's contribution to the otherwise clean trio.

## Provenance and exact source

From the original genuinely failed [run47517682994 attempt2](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47517682994) capture: Paper26.3/273 server SHA256 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364; core SHA 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31; original 45-addon r160 ZIP SHA 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9; world seed -5989838413632257055.

Source code reuses the original verified core, Networks and Fluffy JARs unchanged, then extracts the **same original WorldEdit-runtime.jar SHA-256 166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289** from the frozen stopped world. It forbids importing all old world, POI, player or plugin databases, configs, item state, or any of the other **43 addons**. It checks exactly four original production JARs with explicit SHA equality.

Two real clean bootstrap boots must enable Slimefun v4.1.83, Networks v1.0.70, FluffyMachines v26.2.26 and WorldEdit with no fatal console errors and verified previous clean core shutdown. The same stopped fresh-world bytes are cloned into both arms (matching level.dat SHA). Both then receive the same Java25 one-class MinimalTicketProbe JAR from #701, totaling exactly FIVE plugin JARs per arm.

## Fixed-seed paired native arms

1. On-demand: only one synchronous getChunkAt(256,256), one plugin ticket addition and one disable-time ticket removal, with immediate normal STOP after the console command marker.
2. Prepared: generate 81 individually acknowledged target-neighbor chunks (252..260 in each dimension), require 81/81 FULL persisted NBT statuses, no forced tickets and a clean STOP, then perform the exact same minimal plugin request/ticket lifecycle.

No registered Networks/Fluffy/Paxel machine transaction or item output test is executed. All raw JAR hashes, exact individual command markers, seed equality, 9x9 NBT statuses, process exits and full post-stop logs are validated. A genuine after-PASS POI, watchdog, unexpected plugin or failed-generation event is **red** and the stopped world is frozen with hash/size receipts. Never rerun genuine failures, mask errors or substitute newer versions.

## Interpret conservatively

If adding only WorldEdit reproduces the fault, the next stage is to test WorldEdit alone and WorldEdit interactions with the trio, not assume WorldEdit itself made the erroneous off-main call. If this test passes, the remaining 43-addon cohort or aggregate workload/timing needs a dependency-aware partition rather than a guessed culprit. A single clean run is a narrow nonreproduction, not a proof of absence.

All core/addon production Java, original required runtime gates, v83 tags, actual master, issue #695 and v4.1.84 release holds remain unchanged. This test-only branch is draft and stacked on #704.
