# v84 development addon revision 160

Revision 160 adopts three separately published successors: MagicExpansion
1.1.23, Networks 1.0.70 and InfinityExpansion2 2.0.24. The other 42 addon source
and official-release records are unchanged from revision 159. This is one
development milestone within the [v4.1.84 acceptance register](https://github.com/wickidcow/Slimefun-Legacy/issues/689),
with no core version bump or publication.

Published v4.1.83 and its revision-158 archive remain immutable. The exact prior
revision-159 source matrix is retained in
`scripts/fixtures/r159-addon-release-matrix.json`; its official-release lock,
all older revision mappings and the historical native storage fixture remain
unchanged. Revision 160 has its own official-release lock and exact-source
native probe selections.

## Official release identities

| Addon | Source / tag target | Tree | Release / asset |
| --- | --- | --- | --- |
| [MagicExpansion 1.1.23](https://github.com/wickidcow/SF_MagicExpansion/releases/tag/v1.1.23) | `015fe33d409f873fb1d31f0a09734f89277edf31` | `b0a3873c2c972797db5fd596b6e6d1fda733725d` | `468350506` / `829047848` |
| [Networks 1.0.70](https://github.com/wickidcow/SF_NetworksExp/releases/tag/v1.0.70) | `5f1823ef3bfdf48dd7138fc8dff76f68d3062c51` | `0cb09d6e5b93b8619120d0cca099d9d4898d47c8` | `468631350` / `830192221` |
| [InfinityExpansion2 2.0.24](https://github.com/wickidcow/SF_InfinityExpansion2/releases/tag/v2.0.24) | `870ee0e23d1b75f9c25e967cbc3123f2a41ebd24` | `98017a95894d524dc18fad957aeebc9863d384a9` | `468413856` / `829266096` |

| Raw official JAR | Bytes | SHA-256 |
| --- | ---: | --- |
| `SF_MagicExpansion1.1.23.jar` | 2,075,701 | `5341b88dd51041dc279a5c69fcd3e5dab084e11f069e46254451ea4864bdea52` |
| `SF_Networks1.0.70.jar` | 1,691,355 | `c5cdedb21ca013bfde37e2b345255b725c95c7fde04a562e7942d5897ea9c436` |
| `SF_InfinityExpansion2.0.24.jar` | 1,804,283 | `2f710d8c00eed6efa329d1e0e5ae9ee8622f936335acfdd4c04df05a7cb39840` |

The three official download URLs were independently fetched during this
integration. Each raw JAR matches its pinned byte size and SHA-256, passes ZIP
integrity and descriptor checks, and retains Java 21 compatible bytecode without
preview classes. The current live tag, source tree, stable release and sole raw
asset metadata also match these pins. These checks establish provenance; they
do not substitute for a fresh combined-core runtime gate.

MagicExpansion carries the rich-lore preservation fix and default-OFF alternate
Water Cloud fishing adapter. Its exact-source [build](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/47202573231),
[connected-player gate](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/47202573126)
and [publisher](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/47202832805)
passed before this integration. Networks retains the six metadata compatibility
replacements and map/fire distinctions, and gives the repaired newer-Paper test
fixture a distinct official source in its [gated master build and publisher](https://github.com/wickidcow/SF_NetworksExp/actions/runs/47254812213).
InfinityExpansion2 carries the held-slot revalidation and conditional recovery
fix in its [gated official build](https://github.com/wickidcow/SF_InfinityExpansion2/actions/runs/47212498999).
Their historical-world and broader platform acceptance remains recorded in
their existing issues.

## Networks successor and retained initial failure

The initial r160 candidate at core source
`167b66f6d2ca59f43f853d322e1ba998dd15ddc8` selected official Networks 1.0.69,
source `5fa275898e5365b3c25f1b42e2d8de170f87f289`, release `468287129` and asset
`828842003`. Its raw JAR remains 1,691,355 bytes with SHA-256
`997de1d02b66b3a73427ab0ab4201bb759399f7da43320b8de09a81d35bba460`.
That release, its tag, asset, body and timestamps are unchanged.

The original [canonical producer](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47238375659)
tested PR merge `6bcf70ffa794fb51f8932eab81d8daa05f7d5e53` and failed before
packaging: Networks' deliberately malformed metadata test interface conflicted
with the method now present in Paper 26.3 build 273, and ElectricSpawners hit a
Maven Central HTTP 429 before compilation. The dependent
[full-stack](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47238375572)
and [Folia admission](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47238375670)
workflows refused that failed producer. Those records remain part of this
candidate's history; the later source requires new successful receipts.

Networks [#154](https://github.com/wickidcow/SF_NetworksExp/pull/154) repaired the
negative test fixture while retaining its malformed-return-type rejection and
added a separate exact build-273 production/test-source compilation lane.
[#155](https://github.com/wickidcow/SF_NetworksExp/pull/155) assigned the repaired
source version 1.0.70. Its fresh merged-source run passed all eight validation
jobs and the publisher. The actual canonical XML reports contain 766 tests
across 79 suites with zero failures, errors or skips. Build 273 retains one
existing TropicalFish test deprecation warning. The official raw download
matches the tested master artifact byte for byte; all 586 packaged class files
match 1.0.69, and only the descriptor version content differs.

The new official tag points directly to merged source `5f1823ef`, not the PR
head or its temporary test merge. The current r160 records now bind that source
and its official asset. MagicExpansion, InfinityExpansion2 and all other 42
selected addon rows retain their original r160 identities.

## Fresh integration requirements

The current published Networks/InfinityExpansion2 distribution lock and native
release lock advance together. Their historical paired-storage fixture, source
hashes, JEG compile dependency and two Purpur runtime pins are unchanged. Both
fixture Java files from official Networks 1.0.70 still match the existing recorded
Git blobs and SHA-256 values. The new release pair must pass its own two-JVM
storage and restart lanes alongside the historical pair.

The full-stack BlackMarket probe selects MagicExpansion 1.1.23 specifically for
revision 160. The Networks/Fluffy conservation probe selects Networks 1.0.70 with
unchanged official FluffyMachines 26.2.26. Earlier source/JAR pairs cannot qualify
revision 160 or be relabelled as its evidence. Unknown future revisions remain
unadmitted.

The official lock also generates the maintained-addon support catalogue inside
the core JAR. Its build and regression-test selectors advance together, and the
new lock triggers fresh core API, Doctor, native recovery, Folia admission and
release validation. Canonical staging still requires all 45 independently
compiled source receipts before selecting the exact official raw JARs. The
eventual combined source must pass fresh canonical, full-stack, native storage,
API and supported-platform gates before distribution.

This candidate preserves the initial `167b66f6` history and incorporates core
master `0970c06f3d608ec2990a94aaf8c9cc23b6d4dd02`, tree
`c84fa9e7f5d2ed44dc5345f80bcbc49fd58e3ac7`, containing the location-capacity and
aggregate-energy changes from [#691](https://github.com/wickidcow/Slimefun-Legacy/pull/691)
and [#694](https://github.com/wickidcow/Slimefun-Legacy/pull/694). Their separate
reviewed results remain distinct from the fresh checks required for this
combined core and addon selection.

## Completed-log gate follow-up

The refreshed candidate `0eb965505148e0a78f5168d7c5e55e39f946530c` was executed
as PR merge `a8ba5d7e22194d61f6fd74899eddaaef5e8f335c`, with identical tree
`52fb7e187b34d61b0958e485288bca4ba8aec645`. Its
[canonical producer](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47259089500)
passed all 45 source-build gates and staged the exact 45 official JARs. The
26,768,594-byte inner archive has SHA-256
`8556de7720f6d35eee20b24f175badeb65f88ad5749d56fb9968a0292fbb9787`.
The separate maintained Paper 273 compilation, current and historical storage
pairs, and declared-addon Folia startup checks also passed their scoped gates.
These are retained results for that source, not qualification of later commits.

Independent inspection of its successful
[full-stack workflow](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47259089289)
found an additional failure after the Networks/Fluffy probe's own assertions.
On Paper 26.3 build 273, the probe reported PASS at 03:45:52 UTC, shutdown began
at 03:45:53, and two `Accessing poi chunk off-main` exceptions occurred at
03:45:54 during plugin disable. Four ERROR lines appear in the complete log,
SHA-256 `debaeb3d831dd6e8d97d7a303cf6fc650d21604f379c2627c697211f94d6231e`.
The process subsequently exited with code 0. The recorded frames show
Minecraft/Paper world generation and POI updates, with no addon frames; the
cause has not been isolated. A similar earlier Rune shutdown trace is a
signature comparison, not proof of a shared cause or upstream responsibility.

The original Networks/Fluffy runner read its probe result before sending stop
and did not scan the completed log for runtime failures. This follow-up requires
the final log to pass a failure guard before publishing successful evidence.
The captured post-PASS shutdown error is a regression input. Neither a PASS
marker nor exit code 0 can override a completed-log failure. There is no POI
allowlist, suppression or timing workaround; the underlying shutdown diagnostic
remains unresolved. Fresh CI for the guard's exact source must qualify the
candidate before merge, and the earlier scoped results remain separately dated.

The same candidate's advisory Paper 26.1.2 source-compilation job initially
failed during dependency resolution with Maven Central HTTP 429. Its existing
advisory policy allowed the parent workflow to succeed. One isolated retry of
the failed job, with unchanged source and policy, compiled successfully against
`26.1.2.build.74-stable`; the original failure and generic deprecation notes are
retained. This provides source-compilation evidence only.

## Remaining v84 scope

The empty `pending_addon_updates` lists describe this revision's complete
45-official-JAR selection. They do not declare the wider v84 register complete.
FluffyMachines release #64 remains with its existing owner and explicit hold;
its unpublished 26.2.27 candidate is not selected. Galactifun remains selected
at 1.0.9 pending a qualified official successor that includes the merged
[follow-up #25](https://github.com/wickidcow/SF_Galactifun/pull/25) to its separately
published 1.0.10 release. Supreme #59 remains with its
existing worker. Their current official pins are unchanged here.

All other unfinished acceptance in #689 remains separate work.
Authentic historical item, storage and shop evidence, connected-player paths,
and unproven Folia behavior cannot be inferred from this bundle adoption or from
successful startup. Final v4.1.84 publication remains subject to the complete
acceptance register and fresh evidence for its exact final source.
