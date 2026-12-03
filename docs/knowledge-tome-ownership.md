# Knowledge Tome profile completion and player ownership

The Tome of Knowledge Sharing can load its owner's research asynchronously.
Previously its profile continuation read the recipient's game mode, removed a
tome from the live inventory, and invoked research unlocks directly from that
completion. An uncached source profile completes on the database callback pool.
The same continuation could consume an item after the recipient disconnected,
or before a failing source-research snapshot had been obtained.

## Guarded transfer

The handler captures the initiating tome as an exact one-item clone and reads
an immutable, ordered research snapshot before attempting payment. It dispatches
the transfer through the existing player-owned executor, then checks execution
ownership, player validity, connection, and current possession of the matching
tome. A completion can commit at most once.

Survival retains the existing storage-inventory `removeItem` payment: one exact
matching item must be removed before unlocks are requested. The remaining stack
keeps its components and typed persistent data. Creative transfers remain free
and accept an exact tome in storage or the offhand. An unavailable or replaced
tome does not authorize either kind of transfer. This does not expand survival
payment to the offhand; the historical storage-only payment behavior is retained.

The item ID, owner lore format, public API, research events, and saved profile
formats are unchanged. The patch does not make the source profile's mutable
research set globally thread-safe, or make research grants atomic across a later
disconnect or an independently cancelled research event.

## Regression evidence

The handler tests execute the actual `getItemHandler()` path with controlled
cached and delayed profile completions. The unchanged baseline failed 19 of the
initial 20 cases, including off-owner player access, consumption after disconnect,
and consumption before a failing snapshot. The final suite contains 24 passing
cases, including creative offhand handling, scheduling rejection and retirement,
typed metadata preservation, competing requests, callback replay, and research
order. The full local build completed 1,414 tests with zero failures/errors and
one existing opt-in database test skipped.

The native live-identity harness adds a separate Tome phase after its read-only
monitor and automatic-open-repair assertions. It uses real players, inventories,
the registered Tome handler, and uncached profile creation through the actual
database controller. A bounded `AsyncProfileLoadEvent` gate supplies a controlled
research set and lets the fixture replace an item before the database callback
resumes. This is synthetic source research, not a captured historical profile.

A disposable `Research` subclass checks ownership at the Tome's direct
`unlock(Player, boolean)` call before delegating to the ordinary implementation.
That boundary matters: the existing research task already reschedules its later
event, so observing an owned `ResearchUnlockEvent` alone would not prove that the
Tome's inventory work was owned. The unchanged post-v83 core reproduced the
off-owner direct call on native Folia 26.3 build 30, with the stack trace entering
the Tome from the database profile completion.

Native cases require cached and uncached transfers, exact survival quantity and
component preservation, rejection of a replacement with different typed data,
free creative storage/offhand use, and two pending uses sharing one remaining
tome. Receipts must contain every explicit true fact, and release evidence must
contain the compiled Tome probe classes. Rehashed incomplete receipts are rejected.
The new Tome fixtures are reseeded on each boot and restored afterward; the
existing monitor fixtures provide the separate ordinary-restart conservation proof.
