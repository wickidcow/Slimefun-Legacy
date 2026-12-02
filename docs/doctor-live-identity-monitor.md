# Opt-in live item identity observations

The read-only live monitor continuously checks the **36 ordinary storage slots of
online players** against currently registered Slimefun core and addon templates.
It helps detect historical stacking differences while players actually use items.
It does not change any item or create a repair plan.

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
```

The monitor is independent of the existing English presentation-repair options.
Its default configuration is `enabled: false`. No automatic identity repair is
introduced by enabling it.

## What the observations mean

The report separates matching stacks, presentation-only candidates, blank-lore
layout differences, other differences, unknown IDs and unavailable comparisons.
Amounts are preserved and ignored only for stack-identity comparison. Native
snapshots protect typed persistent data and avoid addon `clone()`/`isSimilar()`
overrides. A slot or template that changes while it is inspected is unavailable,
not a stable match. An unregistered addon item remains unknown.

Counters represent **repeated observations**, not unique items. A mismatching
item present across ten passes may contribute ten observations. A completed
player pass is not an atomic whole-inventory snapshot or proof of a particular
machine/crafting producer. Dynamic addon state may legitimately differ from the
registered template. None of these results authorize rewriting old items,
shop references, inventories or persistent data.

No item bytes, names, PDC values, player identifiers or world coordinates are
retained in the report or written to disk. The report is an aggregate diagnostic;
use the existing held-item comparison or explicit manual preview to investigate
an actual item.

## Scheduling and limits

One global scheduler callback runs every four ticks and dispatches at most one
entity-owned slice. Only that player's owning scheduler obtains their inventory.
An explicit ownership check precedes every slice. There is at most one in-flight
entity task across all regions; a retirement callback releases that task without
reading entity or world data. Shutdown and stop invalidate pending callbacks.

A slice observes at most 1–8 slots (default 4). It stops between slots after a
cooperative two-millisecond time budget. Native serialization of a single stack
cannot be interrupted, so this is **not a hard execution-time/TPS guarantee**.
Stacks and templates exceeding 256 KiB of serialized native data are unavailable.
There is no chunk loading or scanning of chests, machines, ender chests, armor,
offhand, offline players, dropped items, QuickShop definitions or databases.

A round retains at most 128 online-player references. The status explicitly
reports players outside that capacity; those players are not counted as scanned.
The online set is refreshed after each round. Because slices are serialized,
larger servers complete rounds more slowly; missing players and retirement are
reported separately from successful passes.

This implements the online-player read-only part of issue #618. Broader source
scopes, automatic strict repair and persisted QuickShop migration remain separate
work. Native multi-region gameplay verification must be recorded independently
of the scheduler unit tests; default-off startup does not prove an active monitor
has been tested on a particular native server build.
