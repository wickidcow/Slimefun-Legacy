# Compatibility-first modernization: storage audit

## Scope and release contract

Minecraft 1.21.11 is the minimum supported server version. Paper and Purpur are the primary validation targets. Leaf and Folia remain supported targets, with separate owner-region, entity-scheduler and cross-region checks for Folia. Compilation or a startup-only smoke test is not proof of gameplay or persistence correctness.

Modernization must preserve existing item and research IDs, persistent keys, machine identities, backpack identities, inventory contents, saved block data, addon APIs and established gameplay behavior. Remove obsolete pre-1.21.11 runtime branches only when they are not also needed to read historical data or link an existing addon. Age of saved data is not the same as the server-version support floor.

Keep data-sensitive compatibility bridges until their replacements have behavioral and persistence evidence. An isolated, documented deprecated API call is preferable to silently changing a storage format. Do not introduce blanket warning suppressions or delete compatibility signatures to make compiler reports green.

GuGu is the sole active upstream maintenance and future interchange target. Historical data readers, addon contracts and prior fork-validation evidence remain intact; United is no longer an ongoing validation goal. Pin the exact GuGu and Legacy commits, Minecraft version and addons before claiming interoperability. Test switching Slimefun implementations on the same Minecraft version separately from changing Minecraft versions. Do not infer Minecraft downgrade safety from successful plugin rollback. See [ADR 0003](adr/0003-gugu-only-upstream-maintenance.md).

## Current development

Follow the [4.1.92 roadmap and verification checkpoint](release-candidates/v92-roadmap.md)
for Cargo tick work, startup profiling, Doctor preservation and release gates.

## 4.1.87 development checks

For a suspected item problem, take a backup and start with the read-only
`/sf doctor storage recovery scan` and `/sf doctor storage recovery links`.
The first checks supported storage records. The second follows backpack references through four
layers. A clean result does not attest to every unloaded inventory or to an unsupported addon.
Follow the [inventory recovery procedure](doctor-inventory-recovery.md) for ambiguous owners,
damaged ledgers or missing profiles. Do not recreate balances from a menu icon.

Addon schema migrations are separate from these scans. A probe and a migrator each receive a
detached stack. The callback can change metadata only. Core checks the original material,
quantity, Slimefun ID, exact metadata round trip and live slot before publishing the change.
A container or backpack binding cannot be replaced by this callback. Child repairs count only
after the outer item accepts them. A stale slot, rejected write or failed callback requires a
fresh review. Legacy head restoration passes the saved profile properties and signatures to
Paper without reducing the texture to a URL.

### ValhallaMMO crafting ingredients

No Doctor scan or item conversion is needed. With the stock ValhallaMMO 1.10.5
recipes, try a fresh diamond pickaxe in the Electric Ore Grinder and Soulbound
Pickaxe recipes. Check that guide filling moves the original tool with its quality
data intact. Worn, enchanted, renamed and treated tools must stay ineligible.

Try the drinkable Weakness I brew in Magical Zombie Pills. The Magic Workbench
should leave one plain glass bottle. Valhalla records this brew as a custom
effect. Its default effect, skill-scaled duration and live effect must agree.
Strength, mixed, extended, stronger, splash and lingering variants cannot
substitute for it. A custom server recipe with a different effect signature may
still require a vanilla potion.

Also test the Simple Material Generators cobblestone generator with a fresh iron
pickaxe. One craft should produce one generator and leave two clean buckets.
Repeat with the guide, the Auto Crafter and an addon workbench. Verify that a
renamed, worn or foreign-tagged pickaxe remains in its original slot.

For the SMG Smooth Stone Generator, use the Smeltery. Put one broken Smooth Stone
Generator, four smooth stone, two steel ingots and two iron bars in its dispenser.
Test the nine separate slots shown in the guide and then the same costs in four
stacks. Both layouts must yield one generator. With five items in every slot and
no output chest, all nine slots stay occupied after payment. The machine must
refuse the craft and leave every stack untouched. Also test removing an ingredient
during the craft event and cancelling the event. Compare item bytes before and
after each rejected operation.

The Ancient Altar checks both the catalyst and rotated pedestal ingredients.
The comparison reads cached metadata without changing the snapshot. Stock
flint and steel, shears, shields and elytra have separate durability checks
because their Valhalla metadata differs from that of a pickaxe.

Supported stock drinkable brews include Awkward, Weakness, Strength, Swiftness,
Leaping, Night Vision, Slow Falling, Healing, Poison and Slowness. Only the
recognized empowered Strength II and Healing II signatures match the strong
recipes. Slowness II cannot satisfy a Slowness IV recipe. Special equipment
such as a spear with an additional identity stays ineligible.

Addon workbenches can call `SlimefunUtils.getCraftingIngredientOverride` with
the supplied stack first. A null result delegates to the original comparator.
A false result must reject the input. Keep the same quantity and ownership
checks during matching and consumption. Never use this hook for stacking,
storage, transport or revalidating the live inventory against a snapshot.
Brewing, drinking and saved item data are unchanged.

### Registry startup and item copies

After a cold start and a restart, run `/sf doctor registry`. Its startup line shows elapsed
milliseconds for loading items, running the synchronous registry-finalization listeners and
importing grinder and smeltery recipes. The first completed pass stays available for the life
of the server. These measurements cover only the registry phase. They do not measure all
plugin startup work or identify a specific addon.

If Spark reports a world-statistics timeout, compare the timestamps for background profiler
startup, delayed initialization and server readiness. Spark can wait for a server tick while
startup code still runs. Keep the profiler and watchdog enabled. Check the relevant startup
phase with a recording on a disposable copy before changing registration order or scheduling.
The modern startup check reports server-thread samples from each warning's console second.
The counts can overlap. A sample inside a recipe rebuild can also be inside ValhallaMMO's
registration call. An empty second gives no evidence about what was blocking the thread.

Large guide groups use an ID membership index while items register. The ordered list remains
mutable for addons. Replacements and removals invalidate the index, including changes through
list iterators and sublists. This index never participates in comparing physical item stacks.

The `Slimefun startup task (ms)` log separates preparation (including model defaults,
permissions, sounds and the Minecraft recipe snapshot), the full item registry pass
(including listeners and settings persistence), and the remaining world and listener work.
Compare both boots on the same server build, world copy and addon set. For ValhallaMMO,
record a second pair with only that plugin removed from the disposable copy. If the
server thread is in `DynamicGridRecipe.registerRecipe`, record the ValhallaMMO version
and the number of server recipe registrations separately. Slimefun cannot batch another
plugin's calls to the server recipe manager. Do not skip recipes, change the timing of
item registration, or move Bukkit calls off the owning thread to hide a timeout.

Warm startup leaves a complete `item-models.yml` untouched. Missing mappings on existing
servers still default to zero, including newly added addon IDs. Explicit saves still
write settings. Item and research registration compare against independent snapshots
read at configuration load, so new defaults persist and unchanged settings retain comments.

The machine lookup is built after registry listeners return and discarded after recipe import.
Machines sharing an identifier still receive recipes in registry order and apply their own
processing speeds. The normal grinder priority and stable smeltery ordering still apply.

Recipe registration frequently clones locked Slimefun definitions. Each copy has its own
metadata snapshot. Repair a missing or stale typed ID on the detached copy. For a nonzero
configured model, update only the first float. Preserve extra floats, flags, strings, colors
and unrelated components. A zero mapping leaves the entire model alone. Cloning a definition
does not migrate any player inventory. The native identity probe checks the original bytes
and repeats the copy after repair.

For native stacks and exact Slimefun definitions, read the current ID through Paper's
persistent data view. Subclasses and other wrappers can have separate metadata, so use
their own metadata when resolving IDs.

During registration, addons such as DynaTech and Galactifun can create worlds before
all items exist. Early permission checks read the world's policy without saving partial
defaults. Once registry listeners finish, startup reads the current files again and
fills missing defaults for enabled worlds. A malformed file blocks use in that world
until you repair and reload it. Startup and explicit saves leave the file intact.

When several worlds start with identical settings and need the same new defaults,
Legacy renders the updated YAML once for that batch and writes each file separately.
Headers, inline comments and disabled settings stay with their world. Even a difference
in comments requires a separate render. Complete files stay untouched on restart.

In `plugins/Slimefun/world-settings/<world>.yml`, keep each addon under a YAML section.
To disable Slimefun's own items while keeping the world enabled, use this form.

```yaml
enabled: true
slimefun:
  enabled: false
```

A value such as `slimefun: false` occupies the path where Bukkit needs a section.
Writing defaults below that value used to replace it and enable the items. Early
queries now deny the affected rule. The final load reports the conflicting path,
blocks the world and skips the write. Correct the section and restart the server.
Check a backup first if an earlier build already replaced the rule.

Within a single load, startup compares each world's file bytes with the last successfully
loaded enabled policy before decoding UTF-8. Only an exact match can reuse its results.
Each world keeps its own exclusions and save destination. Complete files stay untouched.
For new worlds, reuse Bukkit's serialized defaults only when the output omits the
world-specific header.

To check a fresh installation, compare the world settings after a clean shutdown and
the first restart with the same plugins. Check the item model map and item and research
settings too. A later runtime query can see additional entries such as JustEnoughGuide
vanilla items registered after the startup task. Record the registry phase when
comparing the two loaders.

### Deprecation audit

Run `./gradlew clean spotlessCheck build -PslimefunDeprecationReport=true` and
`python3 scripts/verify_deprecation_suppressions.py .`. The build checks production calls.
The allowlist tracks deliberate compatibility boundaries separately.

| Boundary | Why it remains |
| --- | --- |
| Legacy Config, BlockTicker, Bukkit color signatures and guide visibility | Existing compiled addons can link to or override these methods. The main color logic uses Adventure. |
| Historical Bukkit object stream input | A native-only reader cannot decode all pre-upgrade items. New snapshots use native formats. |
| Item stack type overrides | Removing them would allow callers to mutate protected stacks. Doctor no longer changes material to undo failed callbacks. |
| Generic recipe choices, interaction classification and tooltip flags | Exact choices have a modern path. Other choices, material behavior and generic guide items still need their original semantics. |

Removed two deprecated distance-despawn calls on armor stands. In Paper 1.21.11 build 133,
Paper 26.4.1 build 90, Purpur 26.4.1 build 2669, Folia 26.3 build 31 and Leaf 26.3 build 44,
the setter only acts on mobs. Armor stands extend living entities directly and have no override.
Existing persistence, marker and hologram settings remain unchanged.

The implementation class no longer exposes the test constructor taking `JavaPluginLoader`.
It supports subclassing by MockBukkit. External test harnesses should use the plugin manager
and the no-argument constructor as shown in `InventoryReadTestPlugin`. A scan of the 45 r165
addon JARs found no references to that removed constructor. This result covers that bundle only.

## Baseline inspected

Initial source checkpoint: `068de2d0056e2f5ce199c6c179a980f1e666622c`.

This is a scoped first audit, not a completed review of every storage path or addon. The following observations come from source inspection; they are not claims of successful old-world runtime testing.

| Boundary | Source observation | Decision / remaining evidence |
| --- | --- | --- |
| `me.mrCookieSlime.Slimefun.api.BlockStorage` | Historical static methods delegate to `BlockDataController`. Some reads load data. `getLocationInfo(location)` returns a live `BlockDataConfigWrapper` for existing data. | Keep the class and descriptors. Audit load/ownership, create/remove ordering and overloaded methods before changing delegation. |
| `BlockDataConfigWrapper` | Bridges old `Config` calls to the real data container. String values stay strings; file lifecycle methods are no-ops. `setValue(path, null)` removes data and then incorrectly throws. | Fix only the null fall-through and add focused contract tests in this batch. |
| `ASlimefunDataContainer` | Mutations update the cache and schedule persistence through `scheduleUpdateData`; pending-removal state changes the scheduling path. | Exercise delegation in memory now. Durable writes, cancellation, restart and concurrent lifecycle transitions need separate tests. |
| Legacy `Config` | The old public type is explicitly retained for addon linkage; wrappers use its protected constructor. | Keep the API. Do not turn the storage wrapper into a separate YAML writer. |
| `ItemStackDataCodec` | New records already use an `SF2` marker plus Paper-native item bytes; reads also accept historical Base64/Bukkit object streams. | Existing read compatibility does **not** establish that another fork reads Legacy-written records. Leave this codec unchanged while auditing exact readers, writers and migrations. |
| `build.gradle.kts` | Production API selection and the MockBukkit test API are deliberately separate; build toolchain is Java 25 and emitted bytecode is Java 21. | Preserve that separation. Unit-test success is not the 1.21.11 / 26.2 / 26.3 real-server matrix. |

### Questions deliberately left open

The legacy `BlockStorage` overloads have behavior that must be compared with real addon call sites before modernization: ID handling, `destroy` / `updateTicker` flags, missing-item retrieval, chunk access and lazy data loading. The wrapper's string-only default handling and flat-key behavior likewise must not be casually expanded into new coercion or path semantics.

The existing `SF2` writer is a concrete rollback review point. Inspect `DataUtils`, `DatabasePatchV3` and the readers in the exact alternative fork builds. Establish which existing rows are rewritten, when that happens, whether prior records remain recoverable and whether the alternative reader accepts the resulting bytes. Do not describe a forward migration test as a reverse-compatibility test.

## Batch 1: legacy null-deletion contract

### Defect

`BlockDataConfigWrapper#setValue(path, null)` calls `removeData(path)` and then falls through to `value instanceof String`. Because null is not a String, it throws `NotImplementedException` after the mutation has already happened. Callers can observe a failure even though a deletion was applied or scheduled.

### Change

Return immediately after `removeData(path)` for a null value. Continue rejecting non-null, non-string values with the existing exception. Do not stringify values, rename keys, bypass the data container, change save scheduling or modify any serialized format.

The production change does not alter a public method descriptor, item registration, resource-pack metadata, controller, schema, version target or addon source.

### Regression coverage

`src/test/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/BlockDataConfigWrapperTest.java` adds 15 JUnit tests using a recording subclass of the real `ASlimefunDataContainer` and calls through the historical `Config` type:

- Null deletion for present, absent, repeated, unloaded and pending-removal cases; neighboring values and container identities remain unchanged.
- Exact opaque string and empty-string handling; rejected non-string writes and defaults do not mutate data.
- Existing defaults, new defaults, detached key enumeration and read-only lookups.
- No-op file lifecycle methods and isolation between separate wrappers.

The recording subclass captures update requests; it does not write a database or impersonate a real Folia scheduler. These tests therefore protect the bridge contract, not durable storage, crash recovery or cross-region safety.

### Validation evidence and limitations

An isolated Java 21 harness ran the same 15 test bodies: the unmodified wrapper passed 9 and failed 6; the fixed wrapper passed all 15. The original wrapper and two data-container source copies were checked against their Git blob hashes. For this local-only harness, external dependencies were stubbed and the two Lombok getters were expanded. This is **not** a full Gradle/JUnit/MockBukkit result.

The local environment could not resolve GitHub for cloning and had no project dependency cache or Java 25 toolchain. GitHub CI must still run the real suite, formatting, production compilation, bytecode/API guards and relevant server checks. Nothing in this audit marks those checks, cross-fork rollback or an old-world upgrade as passed.

Focused CI reproduction command:

```sh
./gradlew test --tests 'com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataConfigWrapperTest' --no-daemon
```

Also require the existing full build and invariant gates; the focused command is not a substitute.

## Batch 2: concurrent pending-removal cancellation

### Defect and addon relevance

At core `6feeddf224e2a987b306a8b69a6ec13d6e071293`, `setData` and `removeData`
could observe pending removal before the capture helper observed its cancellation.
The mutation then changed the cache without either retaining the change for replay
or submitting it for persistence. Cancellation could also replay an older captured
value or deletion over a newer active mutation.

This lifecycle occurs in `BlockListener`: it marks block data pending before an
item's break handler and cancels removal if that handler cancels the break. The
addon-facing data API is also used for stored amounts. For example,
[`NetworkQuantumStorage.syncBlock` at Networks PR #104's inspected source](https://github.com/wickidcow/SF_NetworksExp/blob/01ad4384de3d53234c04a49f148e400886d249f3/src/main/java/io/github/sefiraat/networks/slimefun/network/NetworkQuantumStorage.java)
submits the quantum-storage amount through `SlimefunBlockData.setData`. The same
class reads that field when reconstructing its cache. This establishes a relevant storage
boundary; it does not attribute a reported live duplication incident to this race.

### Change and compatibility boundary

A monitor for each container orders cache mutations, the pending-state decision,
captured changes and cancellation replay. Synchronizing on the container itself
also shares the reentrant monitor used by a synchronized addon override; a second
private monitor would introduce an avoidable lock-order inversion during virtual
replay. Captured changes still
coalesce by key, and a retained deletion still clears data supplied by a load
before submitting that deletion. Permanently removed containers do not replay.

Reads and the lower-level cache primitives remain lock-free. The controller can
read cached values while holding its delayed-write queue lock, so taking the
mutation monitor from those reads would introduce a lock-order inversion.
The weak capture registry is used only for short lookup/removal operations; it is
not held while persistence submissions run.

The public and protected method descriptors, keys, opaque string values, empty
strings, identities and persisted formats remain unchanged. The ordering contract
is for mutations on the same container instance. The existing copy constructor
shares a cache with another container; this change does not establish an atomic
move across those instances or a transaction across several data keys.

### Regression scope

Controlled worker interleavings exercise a write and a deletion at the capture
boundary, and older replay values/deletions racing newer active mutations. The
tests use the real production container with a thread-safe recording persistence
callback, bounded latches and worker-failure propagation. They compare the final
cache with the submitted values and separately check that an unrelated container
can make progress and a synchronized addon override remains usable.

The unmodified production class ran the first 19 JUnit cases: the 14 existing
cases passed and all five new race cases failed with the expected value/deletion
divergences. After the fix and three additional compatibility checks, all 22
`PendingRemovalReplayTest` cases and all 15 `BlockDataConfigWrapperTest` cases
passed locally, with no failures, errors or skips. The focused command is:

```sh
./gradlew test \
  --tests 'com.xzavier0722.mc.plugin.slimefun4.storage.controller.PendingRemovalReplayTest' \
  --tests 'com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataConfigWrapperTest' \
  --no-daemon
```

These are persistence-submission and lifecycle regressions. Database durability,
abnormal termination, complete addon item conservation and Folia region ownership
remain separate runtime evidence. The unreleased 4.1.76 core candidate remains subject to the publication hold and
exact-source gates. Networks 1.0.60 and InfinityExpansion2 2.0.15 are now published;
their incorporation into canonical r143 and the core-owned runtime gates is tracked
in [the completion checkpoint](../NETWORKS_EXPANSION_COMPLETION.md). Continue from
that checkpoint rather than repeating the accepted production repairs.

## Remaining execution order

1. Stabilize the core API and compatibility layer, beginning with the scoped bridge fix above.
2. Audit BlockStorage, block/menu lifecycle, serialization and all data-sensitive paths before changing them.
3. Finish safe deprecated/removal-API modernization without widening compatibility suppressions.
4. Add permanent regression fixtures for items, machine data, inventories and world identities.
5. Verify current JEG and Networks fixes and extend reliability/performance coverage; do not restart completed work.
6. Modernize the canonical addon bundle in coherent, dependency-aware batches; pin every source revision.
7. Run old-world-to-candidate upgrade and clean-restart tests on disposable copies; compare identities, contents and machine behavior.
8. Run the 1.21.11 floor, maintained intermediate versions (including 26.2) and 26.3 matrix, prioritizing Paper and Purpur and separately validating Leaf/Folia.
9. Fix exposed regressions and repeat the affected tests. Validate reverse compatibility against exact alternative builds before making rollback claims.
10. Release only the tested core commit and its exact known-good addon bundle, with source revisions, artifact hashes and explicit test evidence.

Each batch must state the inspected source, changed behavior, unchanged persistence boundaries, tests actually run and outstanding validation. Do not publish or merge a speculative persistence migration merely because compilation succeeds.
