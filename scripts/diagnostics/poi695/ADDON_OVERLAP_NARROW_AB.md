# POI #695 — narrow the genuine 33-addon failure to 28/27 original addon combinations

**Test-only. No production plugin changes, exception allowlists or v4.1.84 release gate overrides.**

## Verified source-isolation observations

All controls use the original immutable Paper26.3/273 binary SHA 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364 and recorded genuine-failure world seed -5989838413632257055, original Slimefun Legacy v4.1.83 core JAR SHA 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31, exact r160 official addon bundle SHA 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9, and identical minimal Java25 Paper getChunkAt/ticket helper.

- [#705 core+Networks+Fluffy+WorldEdit](https://github.com/wickidcow/Slimefun-Legacy/pull/705): no POI failure even with remote chunk generation incomplete.
- [#706 disjoint A22 and B21](https://github.com/wickidcow/Slimefun-Legacy/pull/706#issuecomment-7447973597): both **PASS** in real native on-demand and 81 FULL prepared controls; both artifacts independently verified with complete log SHA receipts and original addon enabled identities.
- [#707 original A22 + first 11 of B](https://github.com/wickidcow/Slimefun-Legacy/pull/707) from exact run 47585157396: **genuine FAIL** after normal on-demand command/ticket release, two primary POI off-main errors at (253,253) and (259,259), with 1 FULL / 24 initialize_light / 24 spawn / 32 terrain chunks saved. Entire stopped-world archive 201/201 file sizes and SHA receipts pass, no native retry. Prepared 81 FULL control **PASS**.
- [#707 A22 + last 10 of B](https://github.com/wickidcow/Slimefun-Legacy/pull/707) same source/CI: **PASS** on demand with 0 POI errors and 81 FULL prepared **PASS**.

This narrows the interacting addon candidates to the **first eleven B-addon entries when all 22 A addons are loaded**, but does NOT prove a particular addon called Paper's off-main-thread POI code. In the disjoint B21-only experiment those same eleven and the last ten did not fail, so cross-group activity/timing is important.

## New prespecified source-pinned test groups

Sort original full official 45-addon manifest by repository source, excluding clean baseline Networks and Fluffy. A is first 22 of remaining 43; B is final 21.

- `A_B_FIRST6`: original A22 plus the **first six of B** (28 additional original addon JARs).
- `A_B_NEXT5`: original A22 plus **B entries 7–11** (27 additional original addon JARs).

Both group definitions are disjoint for added B entries and union exactly the eleven observed in the genuine #707 red negative. They preserve the same 22 A addons. All selected providers must actually enable; malformed JAR/source/version/extra plugins are fatal. Each job has two clean full-stack bootstrap boots with original Slimefun/Networks/Fluffy/WorldEdit/JAR SHA and exact original Paper world seed, then clones byte-identical stopped baseline worlds.

On-demand arm: identical one-class minimal native Paper plugin calls one synchronous getChunkAt(256,256), adds one plugin chunk ticket, and removes it during plugin disable, with normal server STOP after an acknowledged command. No Networks/Fluffy/Paxel item or machine operations are executed. Prepared arm: 81 individually acknowledged vanilla chunk generation/force-load release calls, all 81 saved chunks must be FULL, clean separate STOP, then the exact same native plugin request/ticket lifecycle.

**Any** real after-PASS POI off-main exception, watchdog, unexpected ERROR, wrong original source SHA, failed addon enable, incomplete 81 FULL preparation, missing ticket removal, or nonclean Java exit must remain **FAIL** and retain its stopped world with per-file hash inventory. The independent CI matrix has fail-fast disabled. Never retry a genuine native failure.

## Interpretation limits and further experiments

- One of the six/five groups red and the other clean: narrow only the implicated added B group further using the same A22 baseline.
- Both groups clean: a cooperative interaction between the six and five B subgroups, an aggregate-addon count threshold, or timing effects may be required; do not declare the original red negative false.
- Both groups red: a shared A22 factor and background workload threshold may be material; test cardinality and individual enables, not a guessed culprit.

This work adds no production Java, addon repo, server deployment config, historical asset, release tag, item ID, Doctor rewrite, or update to the mandatory v84 full-stack gate. Preserve [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open, diagnostic PRs draft/unmerged, and v4.1.84 unpublished.
