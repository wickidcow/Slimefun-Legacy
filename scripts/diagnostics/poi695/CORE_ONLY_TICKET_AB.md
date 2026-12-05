# POI #695 — original Slimefun core only, minimal chunk ticket A/B

**Diagnostic only. Do not turn this result into a v4.1.84 release or test waiver.**

The previous exact-seed experiments give a useful boundary:

- [#701 minimal one-plugin Paper](https://github.com/wickidcow/Slimefun-Legacy/pull/701#issuecomment-7444436446) has an on-demand generation halo (only 1/81 chunks fully generated), but shutdown is clean; the prepared 81 FULL arm is also clean.
- [#702 full addon loaded + the same minimal class](https://github.com/wickidcow/Slimefun-Legacy/pull/702#issuecomment-7444563208) reproduces two authentic **post-stop** POI thread violations at exactly (253,253) and (259,259), while the pre-generated arm passes. It used all 45 addons with the core and WorldEdit, but ran no Networks/Fluffy/Paxel machine operations.
- [#700 original full native gameplay test](https://github.com/wickidcow/Slimefun-Legacy/pull/700#issuecomment-7444122610) has the same two-coordinate on-demand failure and a clean pre-generated control.

This new experiment narrows the component boundary by keeping ONLY the original Slimefun Legacy core JAR alongside the same minimal Paper API chunk-ticket plugin. No addon, WorldEdit, Networks, FluffyMachines, real machine item, previous-world data or plugin database is copied into the fixture.

## Exact immutable source contract

Use the original frozen failed-world artifact from run 47517682994 attempt 2. Its Paper26.3 build273 JAR SHA-256 must be 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364, and its recovered source archive SHA-256 ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe.

Extract only Paper's own runtime libraries/versions and one original Slimefun core JAR, with SHA-256 **9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31**. Generate a fresh world using failed-world seed **-5989838413632257055**. Reject any extra direct plugin JARs, mutated binaries, old world/regional files, symlinked runtime content, and stale outputs.

Bootstrap the real core twice, requiring Slimefun v4.1.83 to enable and a clean previous shutdown on boot two. Clone the same stopped world byte-identically into two arms. Compile and install [MinimalTicketProbe.java](MinimalTicketProbe.java) with Java 25. Both arms must have **exactly two direct plugin JARs** (the frozen Slimefun core and the same tiny compiled test helper), with SHA-256 checks after every run.

## Controls

On-demand: issue one synchronous getChunkAt(256,256), add one plugin chunk ticket, then remove the ticket during plugin disable. Native command/stop markers must be present exactly once; all post-stop console lines must pass the strict Paper fatal/thread/POI scanner and the JVM must exit cleanly.

Prepared: generate chunks 252–260 in a 9x9 region using 81 individually acknowledged vanilla forceload/add/remove/query operations; require **all 81 FULL**, no forced tickets, and a clean prep shutdown before issuing the identical Java ticket command and normal STOP.

If a real shutdown fault occurs, **do not rerun or suppress it**: save the stopped world and its checked inventory of raw file SHA/size alongside the exact server console. Both phases must use the fixed original seed, Paper JAR, and minimal class behavior. A missing core enable or other setup fault is not proof of a Slimefun bug; mark the diagnostic as setup failed.

## Interpretation

If core-only already reproduces the genuine off-main POI shutdown fault, the 45 addons and WorldEdit are not necessary for this negative case; the next step is source-level core/Paper startup and ticker isolation. If core-only passes, next test one or more dependency-valid addon subsets, preserving source identities and loaded plugin enable conditions. One clean result does not establish production safety or root-cause assignment; the upstream Paper shutdown dispatch behavior remains a live possibility.

This source changes no production Java, addon binaries, saved item metadata, Doctor behavior, core master, release tags or the strict v84 native release gate. Keep [#695](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open and all diagnostic PRs unmerged.
