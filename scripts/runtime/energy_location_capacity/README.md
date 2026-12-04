# Native per-location energy capacity and source preservation

This fixture exercises the actual registered `ENERGY_REGULATOR`,
`MEDIUM_CAPACITOR` and two physical `ADVANCED_CHARGING_BENCH` blocks. The real
network discovers the nodes and performs allocation; the registered bench
tickers then perform paid operations. No component, production class, registered
item, private tier field or network map is replaced.

The harness originates from the independently reviewed [core #690 native
baseline](https://github.com/wickidcow/Slimefun-Legacy/issues/690#issuecomment-7394122249).
Its original source and evidence remain unchanged. The historical baseline
manifest is `7bee3bcc485355eebf1e2fde7a4cbabc76658dc24f2a9bd1eefef132c494b07a`;
its Java helper was `169ab6de488ff528772fbba21fb33c55b3b86de64e1c618157ea58b2b9e6efb0`.
Those prior receipts do not qualify a new candidate or this adapted harness.

## Two explicit modes

`--expect baseline` requires the two mixed-tier allocation failures and the
source-overcapacity loss to reproduce, including the exact failed assertion
sets. Every item, billing, world, topology, tier and passive persistence check
must still pass. Ordinary empty-input bench ticks establish the old shared
capacity. Use a separately reviewed addon revision that already contains the
local operation-cost fixes but still has the old shared-capacity bridge. The
older published Fluffy version can have additional cost defects and is not a
substitute for that baseline input.

`--expect fixed` requires every assertion to pass. It refuses a core without
both `EnergyNetComponent.getCapacityLong(Location, ASlimefunDataContainer)` and
`isChargeable(Location, ASlimefunDataContainer)`. It also refuses an addon that
merely inherits the default capacity hook: the real registered
`AdvancedChargingBench` must declare the paired capacity override. Reflection
here invokes only those public API methods, allowing the same helper source to
compile against the old baseline core. It never changes a production class or
private field.

Fixed mode queries both physical capacities before, between and after the two
warm-up ticks, after real allocation, and after paid operations. Both mixed-tier
tick orders must retain 128J and256J budgets. The regulator's power-state oracle
uses those per-location budgets. Baseline mode retains the last-ticked singleton
capacity prerequisite and its corresponding demand oracle.

## Required accounting

Triples are capacitor / first bench / second bench, before machine costs.

| Scenario | Baseline allocation | Fixed allocation |
| --- | --- | --- |
| Mixed tiers; last tick tier0; initial512/0/0 | 256/128/128 | 128/128/256 |
| Same physical tiers; last tick tier1 | 0/256/256 | 128/128/256 |
| Uniform tier0 | 256/128/128 | Same |
| Uniform tier1 | 0/256/256 | Same |
| Existing2000J tier0 consumer; second empty | 384/2000/128 | Same |
| Raw`001024` source,512J nominal capacitor, demand256J | 256/128/128;512J lost | 768/128/128 |
| Raw`001024` source, both consumers full | 1024/128/128 | Same, retaining exact raw`001024` |

Normal charges use public component methods. The2000J and`001024` cases
deliberately stage raw public block-data values to represent preexisting
balances. They are constructed preservation fixtures, with no authentic
operator-world provenance claim. The fixed core retains excess source energy
while making the bounded transferable balance available; it must never create
a new over-capacity deposit or silently discard an existing reserve.

The actual local bench costs remain10J and20J for tier0 andtier1, respectively.
An existing2000J consumer remains2000 during network allocation and becomes1990
after its paid operation. No-demand source data must remain the literal string
`001024`, including leading zeroes. The independent Python reader recomputes
all fourteen seed/replay trajectories from raw values; green boolean summaries
cannot conceal an incorrect allocation, debit or total.

## Native data and restart

Each scenario retains two45-slot native menus and a27-slot physical chest. The
helper captures all117 slots before allocation, immediately after allocation,
against the exact rechargeable operation oracle, and after actual operations.
The unrelated chest and input sentinels carry complete typed metadata,
including a long value above JavaScript's exact-integer range and a byte array.
The two charged targets are identified separately; no unrelated expected slot
may change. Each charged target also has an independent complete-tree oracle:
its actual gold-ingot material, count1, item ID, owner, long ledger and byte-array
payload must match the fixture. Only the exact `slimefun:item_charge` FLOAT
change from0 to5/10 and one exact charge-lore text replacement are allowed.
Every other typed node remains identical, even if the production charge helper
were to make the same unintended change in both its expected and actual output.

The separate JVM first checks all seven saved after-images: raw energy strings,
registered IDs, local tiers, complete physical block states, inventory
boundaries and every native item. Only after all passive checks does it reset
the disposable inputs and replay the seven real network scenarios. Fresh run
tokens, distinct process IDs and distinct JVM boot IDs bind both phases.

The read-only NBT observer compares every typed field, numerical bit pattern,
array value, list order and item count. It ignores only unordered compound-entry
ordering. Original raw bytes remain in the evidence, and raw equality counts
are reported separately. Malformed/truncated/trailing data, duplicate compound
names and bounded input/depth/collection violations are rejected. The observer
never writes an item or world.

The physical block oracle allows only the intentional regulator/capacitor
player-head `powered` transitions. It independently derives the demand state
and retains head rotation plus all other bench/chest properties. The earlier
historical run with an incorrect no-power-change expectation is excluded.

## Inputs and invocation

The runner accepts local JARs. Supply each independently reviewed SHA-256,
the actual core source, the reviewed addon source, and the exact Paper version
and build. Both embedded core source fields must match. The addon source is an
external source-to-binary attestation, bound to the supplied digest; the runner
does not invent an embedded addon commit when its JAR has none.

```sh
python -B scripts/runtime/energy_location_capacity/run_probe.py \
  --expect fixed \
  --paper /absolute/path/paper.jar --paper-sha256 "$REVIEWED_PAPER_SHA256" \
  --minecraft 1.21.11 --build 132 \
  --core /absolute/path/core.jar --core-sha256 "$REVIEWED_CORE_SHA256" \
  --core-source "$REVIEWED_CORE_COMMIT" \
  --addon /absolute/path/FluffyMachines.jar --addon-sha256 "$REVIEWED_ADDON_SHA256" \
  --addon-source "$REVIEWED_ADDON_COMMIT" \
  --java /absolute/path/jdk/bin/java --javac /absolute/path/jdk/bin/javac \
  --work-dir /absolute/path/new-disposable-run
```

The work directory must not already exist. A complete JDK is needed to compile
the helper with `--release21`; `--java` and `--javac` can come from separate
installed toolchains when testing the actual Java21 runtime. A later Paper
runtime uses its required newer Java version, with the same Java21 helper
target. `--runtime-template` optionally copies only `cache`, `libraries` and
`versions` from a completed run whose original Paper JAR has the exact same
digest. No previous world, plugin data or receipt is reused. Available disk
space is checked before copying inputs and before each boot.

Each run performs three normal boots: empty-server bootstrap for runtime
dependencies, actual seed operations, and passive restart plus active replay.
Only a local loopback server is opened; RCON and query are disabled. The runner
uses an existing credentials-free proxy and system trust store where provided.
It does not change network trust, retrieve credentials or publish anything.

## Provenance and CI artifact review

The manifest binds input byte sizes/digests, both core source fields, exact
runtime, Java version, helper source/JAR, actual process IDs, mode/run token,
complete phase logs and raw fixtures. Every phase must stop normally with exit0.
Scoped plugin/linkage/storage exceptions fail the gate; retained host/network
diagnostics remain visible in the logs and manifest. Scoped event and plugin
disable failures also fail the gate, including those logged after the helper
receipt. Review all retained `other_diagnostics`, including any watchdog or
unclassified ERROR lines, before making a clean-log or broader runtime claim.
An admitted host-network diagnostic does not establish a wholly error-free run.

For both native phases, actual loaded `Slimefun`, `EnergyNet`,
`EnergyNetComponent`, `AdvancedChargingBench` and helper classes are hashed.
Each loaded JAR is checked against the original, directly or through Paper's
original-SHA remap index. Actual class bytes and remap receipts are exported.
The runtime verifies the whole loaded JAR; offline review can independently
rehash archived classes and remap bindings. A remapped whole-JAR digest remains
the native observation unless that complete remapped JAR is also retained.

Upload the entire fresh run's **`evidence/` directory**. It includes the manifest,
all logs and phase receipts, native raw captures, complete typed comparisons,
actual loaded classes/remap indexes and exact fixture source copies. Keep the
three original input JARs in independently digest-bound build/input artifacts.
The runner invokes the same export review before returning success.

```sh
python -B scripts/runtime/energy_location_capacity/review_export.py \
  /absolute/path/downloaded-evidence \
  --manifest-sha256 "$REVIEWED_MANIFEST_SHA256" \
  --paper /absolute/path/paper.jar \
  --core /absolute/path/core.jar \
  --addon /absolute/path/FluffyMachines.jar
```

Review requires the exact executed fixture source checkout. It rejects missing,
extra, unsafe or digest-mismatched exported files; recomputes raw arithmetic,
all native item streams, case/assertion completeness and actual log gates; and
checks loaded class/source bindings. Supplying all three original JARs also
rechecks their entire bytes. Omitting them explicitly reports that independent
whole-input verification was not performed.

Run the strict reader regressions with:

```sh
python -B -m unittest scripts/test_energy_location_capacity_probe.py
python -B -O -m unittest scripts/test_energy_location_capacity_probe.py
```

This gate establishes bounded single-owner Paper allocation, addon admission,
ordinary paid operations and clean restart preservation. It contains no
generators, connected clients, concurrent regulators or Folia workload.
Generator-buffer/read-admission changes also need their focused unit and
native provider controls. No historical operator-world, arbitrary concurrency,
hard-crash, unsupported-core fallback or final release acceptance follows from
these seven scenarios alone.
