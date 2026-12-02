# Opt-in live item identity observations

The read-only live monitor checks the **36 ordinary storage slots of online
players** against currently registered Slimefun core and addon templates. Three
additional source types can be enabled explicitly: recently accessed loaded
physical containers, newly spawned dropped-item entities, and accessed real
Slimefun machine menus. All sources share one work budget.

The monitor helps investigate stacking differences where items are actually used.
It does not change an item, save an inventory, or create a repair plan.

## Operator controls

The monitor is disabled by default. An operator with the existing Doctor command
permission can run these commands in game or from the server console:

```text
/sf doctor identity live monitor start
/sf doctor identity live monitor status
/sf doctor identity live monitor stop
```

`start` begins a new observation session and resets its counters. `stop` leaves
the final counters available through `status`; a subsequent server restart clears
them. Starting from a command does not modify configuration. To opt in at startup:

```yaml
stability:
  item-doctor:
    live-identity-monitor:
      enabled: true
      slots-per-slice: 4
      sources:
        accessed-containers: false
        dropped-items: false
        machine-menus: false
```

The monitor is independent of the existing English presentation-repair options.
Its default configuration is `enabled: false`, with each additional source also
disabled. Set only the source flags wanted by the operator to `true`; restart the
monitor to apply changed flags. The original `start(int)` service method retains
its player-storage-only behavior. Automatic identity repair is not introduced.

## Source admission

| Source | Discovery and owner | Exclusions |
| --- | --- | --- |
| Online player storage | Bounded online-player references; inventory read on the player's entity scheduler | Armor, offhand, ender chest, cursor, offline players |
| Accessed containers | Accepted inventory-open event; physical location must already be loaded and owned, then every slice revalidates the original backing inventory | Combined double chests, loot-bearing/unopened loot containers, virtual inventories, foreign-region opens |
| Dropped items | Item-spawn events while the source is enabled; subsequent reads use the entity scheduler and check validity | Existing drops are not swept when monitoring starts; retired entities are discarded |
| Machine menus | Accepted open of a real `BlockMenu`; exact already-loaded cache record, menu, backing inventory and owning location must agree | Preset UI slots, ownerless/Universal menus, pending removal, recovery-blocked or incompletely loaded data |

Discovery obtains no item contents. A physical inventory's location is checked
before asking for its holder, because a native holder lookup can read block state
even when a snapshot is disabled. Actual reads recheck ownership and source
identity; a replacement, unload, retirement, or unavailable source is discarded.
An unopened loot table is never materialized for monitoring. Machine access uses
the read-only cache lookup and never requests a menu load or construction.

Accepted additional sources are sampled repeatedly for at most 60 seconds after
admission. Closing a view does not itself authorize a mutation or extend that
lifetime. This is bounded observation of recent accesses, not a sweep of all
loaded storage or a claim that every loaded machine or drop was inspected.

## What the observations mean

The report separates matching stacks, presentation-only candidates, blank-lore
layout differences, other differences, unknown IDs and unavailable comparisons.
Amounts are preserved and ignored only for stack-identity comparison. Native
snapshots protect typed persistent data and avoid addon `clone()`/`isSimilar()`
overrides. A slot or template that changes while it is inspected is unavailable,
not a stable match. An unregistered addon item remains unknown.

Counters represent **repeated observations**, not unique items. A mismatching
item present across ten passes may contribute ten observations. Status includes
per-source observations, completed passes, retained targets, unavailable targets,
capacity refusals, expiration and scheduling failures. Completed passes are not
atomic whole-inventory snapshots or proof of a particular crafting/machine
producer. Dynamic addon state may legitimately differ from the registered
template. None of these results authorize rewriting old items, shop references,
inventories or persistent data.

The report retains at most 128 registered item-ID labels and 64 registered addon
labels, with overflow counts. Unknown IDs are aggregated without retaining their
raw values. Addon labels identify the **current template registration**, not the
unknown historical producer of an existing item. Status shows at most eight
labels from each group. Source references and locations exist only in the bounded
in-memory scheduling queue, never in the report.

No serialized item bytes, display names, PDC values, player identifiers or world
coordinates are retained in the report or written to disk. Use the existing
held-item comparison or explicit manual preview to investigate an actual item.

## Scheduling and limits

One global scheduler callback runs every four ticks and dispatches at most one
owner-bound slice. Online players alternate with pending additional sources when
both are available. An explicit ownership check precedes every slice. There is at
most one in-flight owner task across all regions and source types; retirement
cleanup does not read entity or world data. Shutdown and stop invalidate queued
callbacks. A callback already executing must release its work lease before a new
session can dispatch another slice.

A slice observes at most 1–8 slots (default 4). It stops between slots after a
cooperative two-millisecond time budget. Native serialization of a single stack
cannot be interrupted, so this is **not a hard execution-time/TPS guarantee**.
Stacks and templates exceeding 256 KiB of serialized native data are unavailable.
An additional inventory has at most 54 physical slots; a dropped item has one
stack. There is no chunk loading, world traversal, recursive nested-item scan,
QuickShop definition access, or database scan/save.

A round retains at most 128 online-player references. The status explicitly
reports players outside that capacity; those players are not counted as scanned.
The online set is refreshed after each round. Because slices are serialized,
larger servers complete rounds more slowly; missing players and retirement are
reported separately from successful passes. At most 128 additional source
references are retained across all three extra source types, with explicit
capacity refusals and a 60-second lifetime. Chunk-unload events invalidate
captured location targets without reading their inventories. A pending owner task
that never starts also expires after 60 seconds; an executing task is not timed
out into overlapping work.

This extends the read-only observation part of issue #618. Actual producer and
transport coverage in #581, wider source types, automatic strict repair and
persisted QuickShop migration remain separate work. Native multi-region evidence
must be recorded independently of scheduler unit tests. The dedicated live-monitor
fixture isolates this service from presentation repair and checks actual source
events and conservation; its exact executed source, runtime, phases and receipts
determine what is verified. A default-off startup or a fixture added to source is
not by itself evidence that the active monitor ran successfully.

## Release evidence

The native monitor workflow builds the exact source revision and runs two real
clients on pinned Paper and Folia 26.3 servers. Each lane must observe the seeded
identity classifications for all four source kinds, preserve native item bytes
and machine persistence, reject replaced or retired targets, and survive an
ordinary second JVM boot. A separate live chunk unload/load case verifies that
unavailable source work does not stop the other player's region from progressing.

Release admission requires the native workflow for the final master revision,
including revisions that only update addon or release pins. The tested core JAR
must match the release JAR byte for byte. The collector verifies workflow, job
and artifact identities, raw phase receipts and logs, the unchanged probe, and
the persisted baseline files before accepting the evidence. This gate is in
addition to the existing paired-storage and full-stack gates; its limited source
observations do not certify every producer, addon, shop, or crash-recovery path.
