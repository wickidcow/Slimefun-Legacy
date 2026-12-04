# Physical energy capacity and existing balances

This development change addresses the core portion of [#690](https://github.com/wickidcow/Slimefun-Legacy/issues/690).
The registered item definition can represent many physical machines with different upgrades. Network allocation,
component storage, machine admission and diagnostic displays must query the capacity of the block being used.

## Additive addon contract

`EnergyNetComponent` exposes two additional default methods:

```java
long getCapacityLong(Location location, ASlimefunDataContainer data);
boolean isChargeable(Location location, ASlimefunDataContainer data);
```

The caller supplies the already loaded container for that location. Capacity implementations should read that
container rather than cache a block's tier in the shared registered item. The network resolves capacity before
allocating power and keeps the resolved source capacity for the remainder of the same regulator pass.

The new capacity method defaults to the existing no-argument long method. The new chargeability method defaults
**exactly** to the existing no-argument boolean method. Existing int, long, Config and SlimefunBlockData signatures
remain available. Explicit legacy provider overrides remain authoritative, including `true` with zero configured
capacity and `false` with positive capacity.

An addon whose machines are always chargeable can override only the location-aware capacity. If chargeability
also varies by location, override both methods. A positive local capacity does not implicitly enable a component
whose old API reports it as non-chargeable. For example, an implementation that deliberately uses zero as its
legacy capacity must also implement the local chargeability method to expose its locally enabled buffers.

All three default charge-read entry points reach the local chargeability hook after resolving storage. Default
set/add/remove operations resolve local capacity only after checking that storage is loaded and not pending
removal. Generator buffers use local admission; an explicitly disabled buffer neither supplies stored energy nor
receives a remainder. Generated output from such a provider still participates normally.

`AContainer`, `AGenerator` and `Reactor` use the local hooks for their existing admission/cost logic. The Multimeter
and Debug Fish display the same block-specific capacity that allocation uses. No upgrade IDs, energy costs,
recipes, item identities or persisted keys change.

## Preserve excess already stored at its source

A saved balance can exceed a machine's current capacity, for example after a configuration or upgrade change.
The network still admits at most the physical capacity as transferable energy in one pass. It records the original
balance separately and retains the excess at its original source:

```text
transferable = min(nonnegative stored balance, physical capacity)
reserve = nonnegative stored balance - transferable
final source balance = reserve + allocated source remainder
```

For a 512 J capacitor containing 1,024 J, supplying 256 J therefore leaves **768 J**. With no demand, the original
stored text `001024` remains unchanged. The reserve is not redistributed or treated as newly generated energy.
The same rule applies to stored generator buffers. Normal bounded sources retain the existing allocation order.

The network continues to dispatch through the component's loaded-container `setCharge` hook, preserving custom
addon storage adapters. It does not bypass an overridden setter through inherited add/remove methods. Custom
storage implementations remain responsible for honoring their own write contract.

The default absolute setter permits a write up to `max(local capacity, current stored balance)`. This allows an
existing excess balance to decrease without being truncated to capacity, while refusing to increase that excess.
An unchanged numeric balance causes no write, preserving its exact original representation. New deposits into a
normal buffer remain limited to its local capacity. Explicitly setting a lower balance still means exactly that;
this is not an automatic repair or a migration of saved data.

## Verification and scope

The unchanged-core native witness is pinned to source `2a0296f51effc6b28f9d6eee40ae50169df6b3d5`. Its actual registered
regulator, capacitor and differently upgraded Fluffy benches reproduce two incorrect mixed-tier allocations and
one distinct loss from the constructed `001024` source fixture. Uniform tiers, existing consumer excess, exact
no-demand preservation, complete typed inventory data and fresh-JVM persistence are independent controls.
The raw over-capacity fixture is constructed preservation evidence, not an authentic operator-world report.

Focused Java regressions exercise the real default storage methods and network supply/remainder phases, including
legacy overrides, both source types, custom storage dispatch, per-location admission, unavailable containers and
single-source long arithmetic. The native harness in `scripts/runtime/energy_location_capacity` requires the actual
registered Fluffy bench to adopt the location API before it will admit a fixed candidate. Its baseline and fixed
modes use different explicit capacity oracles while retaining the same full conservation and restart checks.

The paired Fluffy adoption and exact candidate native evidence are separate gates. This core hook does not make
an unchanged old addon with mutable global capacity location-aware. An older-core addon fallback must describe
and qualify its actual behavior. Published core and addon tags/assets remain immutable.

The paired adoption is reviewed separately in [FluffyMachines #70](https://github.com/wickidcow/SF_FluffyMachines/pull/70).
The `Native Energy Location Capacity` workflow pins both addon source commits and trees. It compiles the
pre-adoption baseline against immutable v83, then compiles the paired addon against the exact candidate core,
running each addon's tests before replacing the local core dependency. It requires all 38 direct paired bench
cases, verifies both embedded core source fields and Java 21 bytecode, and retains the source archives, dependency
patches, build logs and original JARs. Its native lanes use pinned Paper 1.21.11/132 on Java 21 and Paper 26.3/273
on Java 25, with complete baseline and fixed exports independently rechecked under optimized Python.

The separate aggregate overflow defect is tracked in [#693](https://github.com/wickidcow/Slimefun-Legacy/issues/693).
On unchanged core, two full `Long.MAX_VALUE` sources lose one source's balance during collection and remainder
storage, even with no demand. A two-source total within the signed-long range is a passing control. That is a
constructed unit witness, not native or authentic operator-world evidence, and is outside this patch's single-source
reserve correction. Its follow-up must conserve aggregate energy while preserving ordinary redistribution priority.

These checks cover single-owner allocation and clean restart. They do not establish atomicity across concurrent
regulators, arbitrary third-party write failures, Folia cross-region transfers, hard crashes or aggregate energy
beyond the network's existing signed-long accounting range. The broader v84 acceptance register remains
[open](https://github.com/wickidcow/Slimefun-Legacy/issues/689).
