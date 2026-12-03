# Post-v83 addon revision 159: FluffyMachines 26.2.26

Revision 159 advances only FluffyMachines to the independently verified official
[v26.2.26 release](https://github.com/wickidcow/SF_FluffyMachines/releases/tag/v26.2.26).
The remaining 44 addon source and release records are unchanged. Published core
v4.1.83 and its revision-158 addon archive remain immutable; the exact prior matrix
is retained in `scripts/fixtures/r158-addon-release-matrix.json`, alongside its
unchanged official-release lock and historical native source pairs.

| Official FluffyMachines identity | Pin |
| --- | --- |
| Source | `a9f4ccbafc450018d2193f90f3ae1a9dc975d9c1` |
| Tree | `7c27abc4bae2097cbabe72db986df1850816d3b4` |
| Release / asset | `467728289` / `827144128` |
| JAR | `SF_FluffyMachines26.2.26.jar` |
| Size | 396,269 bytes |
| SHA-256 | `e60628ecde23b4149b386e7ab0b9ee5a684e105cb5fc9e396455218393d988a8` |

The release contains the capacity and reserve-delivery conservation fixes from
FluffyMachines #57/#59. Its exact master build
[47107003633](https://github.com/wickidcow/SF_FluffyMachines/actions/runs/47107003633)
passed 117 unit tests and the existing compatibility/native gates; publisher
[47108126297](https://github.com/wickidcow/SF_FluffyMachines/actions/runs/47108126297)
verified the official redownload. The actual official JAR independently matches
the pin above, has an intact canonical descriptor and retains Java 21 bytecode.

The exact-master native artifact `15720497360` binds those bytes to the source and
to published core v4.1.83. On Paper 1.21.11/132 and 26.3/235 STABLE, both running
Java 25.0.5.1, the retained receipts pass 17 capacity cases, 17 capacity restart
comparisons, 14 withdrawal cases and 13 retained-withdrawal restart checks. Ten
withdrawal cases use the registered handler with a synthetic Player; four inject
faults into the same private production operation. This does not establish Folia,
connected-client, arbitrary external-listener rollback or crash atomicity.

Canonical staging requires the independently compiled source receipt before
substituting these exact official bytes. Revision 159 has its own native
Networks/Fluffy pair: the new Fluffy release plus unchanged Networks 1.0.68.
Historical revision 158 still requires Fluffy 26.2.25 and its original source.
Archive, source/lock, native-pair and workflow-trigger checks reject mismatches;
unknown future revisions remain unadmitted.

This is a development bundle adoption, with no core version bump or release
publication. The new core/bundle source must pass its own canonical build,
full-stack, native storage and Folia subset gates before any future distribution.
