# Exact RC2 storage-core comparison

The earlier RC2 experiment #740 passed both native boots with 44 selected addons.
The storage lifecycle source 068d581c3d138d58e00cbee398b754dba6f8e60d separately passed
all six targeted UltimateGenerators native replacement/restart lanes (47824672569).
Its earlier raw core JAR lacks MINECRAFT_26_4; do not substitute that older binary
directly or call it a 26.4-qualified core.

This diagnostic combines eight storage paths and 25 existing 26.4 paths with no
overlap, exact blob/mode identities and no resource-pack work, using the integration
commit 766364ef097ac75b78d5a58cf8ddfda8eec6d575 (tree
7d35e15376f499bf28afd27cd2998b21795f1173). Fresh build on the integrated source
requires focused storage/cascade/version tests, Java21 bytecode and core release
artifact validation. Build provenance is the actual checkout source; the
production source tree is compared against the reviewed integration commit.

The native lane revalidates the entire prior RC2 #740 evidence archive and pins
the exact RC2 build 48 launcher and all 44 prior addon byte identities, including
the corrected FluffyMachines, Networks and JustEnoughGuide candidates. Only the
new core binary changes. No RC1/final/other RC2 build fallback, no official pack
changes, no version bump, no previous release mutation. WorldEditSlimefun remains
excluded. This is startup/Doctor/normal restart qualification, not proof of
replacement gameplay on RC2, complete storage generation safety, upgrade or
production support. Later #730 changes remain separate; the original #740
positive and all genuine negatives remain immutable.
