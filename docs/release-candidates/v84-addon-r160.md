# v84 development addon revision 160

Revision 160 adopts three separately published successors: MagicExpansion
1.1.23, Networks 1.0.69 and InfinityExpansion2 2.0.24. The other 42 addon source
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
| [Networks 1.0.69](https://github.com/wickidcow/SF_NetworksExp/releases/tag/v1.0.69) | `5fa275898e5365b3c25f1b42e2d8de170f87f289` | `1793cc05fabfd8062e74c531f18b29899d2b4d60` | `468287129` / `828842003` |
| [InfinityExpansion2 2.0.24](https://github.com/wickidcow/SF_InfinityExpansion2/releases/tag/v2.0.24) | `870ee0e23d1b75f9c25e967cbc3123f2a41ebd24` | `98017a95894d524dc18fad957aeebc9863d384a9` | `468413856` / `829266096` |

| Raw official JAR | Bytes | SHA-256 |
| --- | ---: | --- |
| `SF_MagicExpansion1.1.23.jar` | 2,075,701 | `5341b88dd51041dc279a5c69fcd3e5dab084e11f069e46254451ea4864bdea52` |
| `SF_Networks1.0.69.jar` | 1,691,355 | `997de1d02b66b3a73427ab0ab4201bb759399f7da43320b8de09a81d35bba460` |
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
passed before this integration. Networks carries the six metadata compatibility
replacements and retained map/fire distinctions in its [gated official build](https://github.com/wickidcow/SF_NetworksExp/actions/runs/47191320792).
InfinityExpansion2 carries the held-slot revalidation and conditional recovery
fix in its [gated official build](https://github.com/wickidcow/SF_InfinityExpansion2/actions/runs/47212498999).
Their historical-world and broader platform acceptance remains recorded in
their existing issues.

## Fresh integration requirements

The current published Networks/InfinityExpansion2 distribution lock and native
release lock advance together. Their historical paired-storage fixture, source
hashes, JEG compile dependency and two Purpur runtime pins are unchanged. Both
fixture Java files fetched from Networks 1.0.69 still match the existing recorded
Git blobs and SHA-256 values. The new release pair must pass its own two-JVM
storage and restart lanes alongside the historical pair.

The full-stack BlackMarket probe selects MagicExpansion 1.1.23 specifically for
revision 160. The Networks/Fluffy conservation probe selects Networks 1.0.69 with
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

## Remaining v84 scope

The empty `pending_addon_updates` lists describe this revision's complete
45-official-JAR selection. They do not declare the wider v84 register complete.
FluffyMachines release #64 remains with its existing owner and explicit hold;
its unpublished 26.2.27 candidate is not selected. Galactifun's merged cargo fix
still needs a distinct official successor, and Supreme #59 remains with its
existing worker. Their current official pins are unchanged here.

Core #690 and all other unfinished acceptance in #689 remain separate work.
Authentic historical item, storage and shop evidence, connected-player paths,
and unproven Folia behavior cannot be inferred from this bundle adoption or from
successful startup. Final v4.1.84 publication remains subject to the complete
acceptance register and fresh evidence for its exact final source.
