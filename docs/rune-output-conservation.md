# Rune output conservation

Enchantment and Soulbound runes previously removed the target and consumed a
rune before asking Bukkit to spawn the result. A cancelled `ItemSpawnEvent`, an
invalid returned entity, or an exception during output creation could therefore
leave the player without the inputs or the output.

The shared `RuneOutputTransaction` stages the replacement first. It captures the
new entity through the pre-spawn consumer and accepts it only when that same
entity is valid, belongs to the current region, and contains the exact prepared
stack. Both input entities must still be owned, valid, and equal to their detached
preimages, including quantity, presentation and typed persistent data. Failed or
stale staging leaves the current inputs alone and schedules uncommitted output
cleanup on the output entity's owner. Cleanup clears the owned staged contents
before retiring the entity, so a removal failure does not leave a duplicate
nonempty stack. If clearing itself fails, removal is still attempted and the
original failure retains cleanup diagnostics.

## Input consumption and removal callbacks

Native entity removal can synchronously invoke another plugin's
`EntityRemoveEvent` listener. Removing the target before writing a previously
calculated rune remainder would allow that stale write to overwrite a listener's
change to the rune.

After successful staging, the helper records the consumed target as an empty
stack and writes the rune's remaining quantity before retiring empty entities.
These item-stack setters do not dispatch an entity-removal event on the native
implementations examined. The dedicated native workflow checks this behavior on
the minimum Paper runtime and the pinned Folia runtime below. A removal callback
therefore sees the already-consumed rune quantity. Cleanup checks the current
empty value before retiring another input and does not overwrite a replacement
that a callback supplied. Cleanup failure after a completed exchange must not
retry the exchange or report a second successful consumption.

Recipes, enchantment selection, the existing 20/10-tick ritual delays, message
keys and the one-rune cost remain unchanged. Cosmetic effects run before output
staging, with exceptions logged independently. The prepared result retains the
target's presentation and persistent data while applying the requested rune
effect.

## Regression evidence

The focused Java tests invoke both real private ritual commit methods through
their existing test fixture. They cover rejected output, exceptions around
creation, changed quantities, presentation or typed data, invalid/foreign input
entities, owner-scheduled output cleanup, successful one/many-rune exchanges,
and reentrant removal behavior. Controlled entity mocks are not native-server
evidence.

The isolated `Native Rune Output Conservation` workflow builds the exact checked
out core and runs a disposable plugin on these pinned servers:

| Runtime | Build | Runtime Java |
| --- | --- | --- |
| Paper 1.21.11 | 132 | 21 |
| Folia 26.3 | 30 | 25 |

The fixture invokes the actual shared helper from the loaded core, using native
item entities and real Bukkit events. It prepares both the enchantment and
soulbound result through the real item APIs. Each ritual must complete all four
cases:

| Case | Required native result |
| --- | --- |
| Cancelled output spawn | The cancellation event actually runs; both original UUIDs and all serialized input bytes survive; no valid output remains. |
| Accepted output, one rune | Exactly one output has the prepared bytes; the target and single rune are retired. |
| Accepted output, three runes | Exactly one output has the prepared bytes; the target is retired and two unchanged runes remain. |
| Target-removal listener | The real listener observes the already-decremented count, writes a typed persistent value, and that value survives the completed exchange. |

The native fixture retains 30 serialized item captures per server, original
console/file logs, its source and compiled plugin, case results and normal
shutdown evidence. The runner binds the evidence to the core's embedded source,
core/server/probe hashes, exact native platform and a fresh per-boot token. It
rejects missing cases, wrong quantities, incomplete listener execution, changed
captures and runtime ownership errors. The Python receipt tests use explicitly
synthetic evidence to check those rejection paths.

This fixture proves the shared output boundary on the named builds. It does not
drive a real player's drop handler, prove moving-region gameplay, certify
arbitrary third-party callbacks, or establish historical item migration. Those
claims require their own fixtures. Existing Doctor provenance, translations and
published v4.1.83 artifacts are separate from this post-release change.
