# POI #695 — remaining original 43 maintained addons split into two source-pinned cohorts

**Diagnostic only. Not a Slimefun Legacy v4.1.84 release candidate, repair or Paper safety clearance.**

## Evidence leading to the split

Every experiment below used the same genuine failed-run Paper 26.3/build 273 binary, seed -5989838413632257055 and a one-class minimal Java plugin that issues one synchronous getChunkAt(256,256), adds one plugin chunk ticket, and removes it during the normal disable event.

- [#701 Paper only](https://github.com/wickidcow/Slimefun-Legacy/pull/701): 0 POI errors with on-demand and prepared remote chunks.
- [#703 Paper + original Slimefun Legacy core](https://github.com/wickidcow/Slimefun-Legacy/pull/703): 0 POI errors.
- [#704 + original Networks 1.0.70 and FluffyMachines 26.2.26](https://github.com/wickidcow/Slimefun-Legacy/pull/704#issuecomment-7444704752): 0 POI errors.
- [#705 + original WorldEdit runtime](https://github.com/wickidcow/Slimefun-Legacy/pull/705): **0 POI errors** in both arms; independently reviewed source/JAR hashes and all five completed console logs, with 81/81 FULL on the prepared arm.
- [#702 original core + all 45 official addons + WorldEdit](https://github.com/wickidcow/Slimefun-Legacy/pull/702#issuecomment-7444563208): **2 genuine post-stop POI thread violations** at (253,253) and (259,259) on the on-demand arm, prepared arm clean. Real failure remains red, archived and un-retried.
- [#700 full R135 native machine test](https://github.com/wickidcow/Slimefun-Legacy/pull/700#issuecomment-7444122610): same genuine negative, but the #702 minimal command proves the Networks/Fluffy item operations are not necessary for that particular reproduction.

The official revision-160 source manifest contains **45 addons total**, with Networks and Fluffy already in the clean baseline. The **43 remaining addons** are split deterministically by the manifest's repository key, 22 in **cohort A** (first sorted 22) and 21 in **cohort B** (last sorted 21). This is a disjoint partition; neither group can silently import the other group. Original WorldEdit is a baseline external dependency (not one of the 45 addons), so WorldEditSlimefun can be tested in B.

## Immutable inputs and exact dependency setup

Both CI matrix jobs download the same original genuine failed-world and bundled-addon artifacts from run 47517682994 attempt 2. They require:

- Paper build 26.3/273 JAR SHA256 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364.
- Slimefun Legacy core v4.1.83 JAR SHA256 9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31.
- Complete 45-addon revision-160 bundle SHA256 9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9.
- Original frozen Networks1.0.70, FluffyMachines26.2.26 and WorldEdit-runtime.jar exact source bytes. No earlier world data, POI region, plugin database, config or old helper JAR is restored.
- Each additional selected source JAR must exactly match the original manifest sha256 and contain a regular plugin.yml or paper-plugin.yml with a unique valid plugin name/version. This identifies each plugin in the actual Java enable log even when its public filename differs.
- All selected providers must actually enable at every bootstrap and native arm, with two real clean seed-fixed bootstrap boots. A missing hard dependency or disabled addon **fails setup**; it never counts as a clean test of that cohort.

Both arms then clone the identical stopped world and load **all baseline JARs plus their cohort**, plus the identical one-class minimal helper. On-demand executes the same single getChunkAt/add/remove/STOP path. Prepared independently generates all 81 9×9 region chunks with unique command acknowledgements, requires 81/81 FULL and clear force-load receipts, then executes the identical minimal helper/STOP path.

**Any** real after-PASS Paper POI exception, ERROR/watchdog, invalid addon hash, incomplete enable, missing ticket removal, non-zero/forced exit, missing completed log or incomplete prepared generation remains a red result. The stopped world is frozen with per-file size/SHA receipts for review. The matrix has fail-fast false and does not retry native failures.

## Interpretation and next decision

- If **one cohort** fails and the other is clean, divide the failing original cohort into dependency-valid subgroups (e.g., 11/11), keeping all original binary/seed/workload gates.
- If **both cohorts** fail, there could be multiple interactions or a common aggregate-loaded threshold; do not automatically name an addon.
- If **both cohorts** pass, neither 22 nor 21 is sufficient as tested; investigate required cross-cohort interaction or plugin count/startup workload with controlled combinations rather than assuming no bug.
- A real POI dispatch failure in any group does **not** automatically identify an addon as the faulty cross-thread code. The upstream Paper dispatch mechanism and the actual requester must still be attributed at source/task level.

No source or CI here edits Slimefun production Java, addon source, server version pins, Player/Doctor item rewriting, the v83 release, the canonical 45-addon bundle, or any required v84 release workflow. These experimental branches stay draft/unmerged, #695 stays OPEN, and **v4.1.84 remains unpublished**.
