# Adventurer's Curios

Adventurer's Curios is a built-in Slimefun Legacy guide category for exploration tools, navigation aids, field safety, containment equipment, and expedition gadgets. Its Slimefun Legacy addon-style settings live in `configSFLAddons.yml`; core Slimefun4 settings remain in `config.yml`.

The top-level `enabled` value in `configSFLAddons.yml` controls the category. Genuinely fresh Slimefun Legacy installations default it to `false`. Existing installations preserve an explicit Curiosities setting: servers already set to `enabled: true` stay enabled, while merely having an older Slimefun installation no longer opts a server into Curiosities automatically. Older explicit Curios/Resonance Beacon settings are migrated when present.

## Current Curios

### Wayfinder's Compass
Retunes to the player's last death location and falls back to world spawn.

### Echo Lantern
Reveals nearby hostile monsters with Glowing for eight seconds. It uses a 20-block radius, 30-second cooldown, and does not load chunks.

### Explorer's Spyglass
Reports coordinates, biome and heading.

### Miner's Canary
A carried passive danger alarm.

- Warns when an `Enemy` is targeting or moving toward the carrier within 12 blocks.
- Warns about exposed lava in a bounded local scan.
- Chirps immediately when breaking a block exposes adjacent lava.
- Warns for fire, dangerously low air, and dangerous falls.
- Passive scans are rate-limited and never load chunks.
- Right click performs an immediate manual scan.

Dungeon Chalk was intentionally removed from Adventurer's Curios.

### Storm Glass
Read-only weather, day-phase and moon-phase field instrument.

### Expedition Journal
Bounded player-carried biome log.

### Traveler's Bedroll
A portable Slimefun bed that can be placed and slept in like a normal bed while preserving the player's previously saved respawn point. Sleeping in the bedroll does not replace the player's existing `/home bed` / saved-bed location.

### Emergency Parachute
Event-driven carried fall saver with a 60-second cooldown. It prevents dangerous/lethal fall damage and has no repeating task.

### Hologram Display Projector
An upgraded version of the classic Hologram Projector, represented by a **Polished Blackstone Slab** for 1.21.11+ compatibility.

- Retains editable floating hologram text.
- Adds one real persisted display-item slot; the stored item keeps its full metadata and is returned when the projector is broken.
- Projects a one-item visual copy using a modern item display entity; the projected copy cannot be picked up or duplicated.
- The projected item can be toggled **above** or **below** the text.
- Text and item visibility can be toggled independently.
- Text height and item height can both be raised or lowered in 0.1-block increments.
- Item transport is intentionally disabled for the display slot so Cargo/hoppers cannot silently reconfigure decorative projectors.

## Containment

The existing Curiosities containment section remains part of the category. It includes the Containment Trap, Advanced Hazmat gear, and Netherite Containment armor for radioactive/hazardous material handling. These current master-branch features are retained by the Resonance Beacon update.

## Resonance Beacon

`BEACON_PLUS` is retained as the internal Slimefun id for migration compatibility, but the player-facing item is **Resonance Beacon**. The name change does not change the saved Slimefun block id or the legacy BeaconData identity.

### Recipe

Enhanced Crafting Table:

| | | |
|---|---|---|
| Echo Shard | Essence of Afterlife | Echo Shard |
| Magical Glass | Beacon | Magical Glass |
| Blistering Ingot | Synthetic Diamond | Blistering Ingot |

### Progression

The Resonance Beacon has exactly **29 player-facing powers**. Every power is independently controlled by the server under `SlimefunLegacyAddition.PoweredBeacon.powers` in `configSFLAddons.yml`.

For native Resonance Beacons, unlocks are permanent to the beacon owner and support **Tier I, Tier II and Tier III**. A player can:

- right click a locked power to purchase Tier I and enable it;
- right click an unlocked power to enable/disable it;
- shift-right-click to purchase the next tier.

Costs may use Minecraft experience levels or Vault money. Global and per-power payment modes/costs are configurable. All Resonance Beacon powers ship enabled by default inside the Resonance Beacon section; a server owner can disable any individual power by setting that power's `enabled` value to `false` under `SlimefunLegacyAddition.PoweredBeacon.powers`.

Purchasing Tier III never bypasses the physical beacon. The effective tier is capped by the pyramid below the beacon.

### Radiation Absorber

Radiation Absorber is a separate toggleable Resonance Beacon power rather than being bundled into Fire Extinguisher. This lets a server owner or beacon owner control radiation protection independently from fire protection.

While a player is inside an active Radiation Absorber field, Slimefun radiation symptoms are suppressed and existing exposure is scrubbed according to the effective tier:

- **Tier I removes 25 exposure** per radiation update.
- **Tier II removes 50 exposure** per radiation update.
- **Tier III clears all current exposure**.

The power uses the same physical pyramid, owner progression, range, server enable/disable setting, and optional electric-operation rules as the other Resonance Beacon powers. It is configured under `SlimefunLegacyAddition.PoweredBeacon.powers.radiation-absorber` in `configSFLAddons.yml`.

### Optional electric operation

Every Resonance Beacon can optionally operate as a native Slimefun Energy Network consumer. Electric operation is **OFF by default per beacon**, including existing and BeaconData-imported beacons, so upgrading does not add an energy requirement to an established beacon.

The owner or an operator can toggle **Electric Operation** from the beacon GUI. When enabled:

- the beacon accepts Slimefun energy through the normal Energy Network and stores it in a 4,096 J buffer by default;
- once per 20-tick runtime pulse it pays a configurable base cost plus a small cost for each active power tier;
- Activator adds a configurable tier surcharge because it can hold 1x1, 3x3, or 5x5 chunks loaded;
- if the buffer cannot pay the current pulse, all powers become dormant without losing selections or purchased tiers;
- Activator chunk tickets are released while unpowered and automatically return when enough energy is available again;
- turning electric operation OFF immediately returns the beacon to normal pyramid/progression-only operation.

The GUI resolves the power tiers and electric readiness from the same state snapshot. `Power state: READY` therefore means an enabled power with a valid pyramid remains operational; a genuine energy pause is shown explicitly as `DORMANT (ENERGY)`.

The capacity and pulse-cost values are configurable under `SlimefunLegacyAddition.PoweredBeacon.electric-operation` in `configSFLAddons.yml`. Electric operation is a mode, not a power, so it does not create a 30th power and never bypasses pyramid tier requirements.

### Pyramid resonance

Default mineral values:

- Iron Block: 1
- Gold Block: 2
- Emerald Block: 3
- Diamond Block: 4
- Netherite Block: 5

Default physical thresholds:

- Tier I: at least a 3x3 / one-layer beacon base and average material power 1
- Tier II: at least a 5x5 / two-layer base and average material power 3
- Tier III: at least a 7x7 / three-layer base and average material power 4

Mixed valid beacon minerals are supported; the average configured material power is used. All mineral values and thresholds are editable in `configSFLAddons.yml`.

### Toggleable powers

1. Furnace Booster
2. Strength Effect
3. Regeneration Effect
4. Resistance Effect
5. Fast Digging
6. Cure
7. Crops
8. Spawners
9. Slowdown
10. Speed
11. Peaceful
12. Nightvision
13. Flying
14. Experience Booster
15. Luck
16. Burner
17. Water Breathing
18. Fire Extinguisher
19. Radiation Absorber
20. Poison
21. Gravity Well
22. Jump
23. Exp Gain
24. Cooldown Reduction
25. Immortality Field
26. Extra Power
27. Extra Range
28. Activator
29. Auto Repair

The old Scale experiment remains only as a disabled migration tombstone and is not a configurable power.

### Tier behavior

Potion powers use Tier I/II/III as effect amplifiers 0/1/2. Other powers scale within bounded limits. Examples include stronger furnace/spawner/crop boosts, more passive XP, faster repair, stronger Gravity Well pull, stronger Burner duration, and faster Radiation Absorber cleanup.

Experience Booster multiplies positive XP by 2x/3x/4x. Cooldown Reduction uses 40%/60%/75% reduction. Immortality Field uses 25%/40%/55% save chance with a 60-second successful-save cooldown. Radiation Absorber removes 25/50/all stored radiation exposure at Tier I/II/III while suppressing symptoms inside the active field.

Extra Range adds **16 blocks per tier**, which is one complete chunk ring in the chunk-aligned field calculation. This ensures Tier I, Tier II and Tier III each produce a real increase in the covered chunk footprint. Extra Power can raise supported field powers further, still capped at Tier III.

Field powers use a **chunk-aligned square footprint** derived from the beacon's effective range. Every covered chunk is affected from the world's minimum build height through its maximum build height, so there is no vertical distance limit. Normal field powers still never load chunks on their own. The **Show Effect Area** control renders the exact covered chunk grid as a flat square at each viewer's current Y level.

Activator coverage is derived from its effective tier:

- Tier I: this chunk
- Tier II: 3x3 chunks
- Tier III: 5x5 chunks

A newly placed beacon may report zero power while Minecraft checks the pyramid. A dormant Activator releases
its own chunk tickets and keeps the owner's selection. When the beacon is loaded and powered again, it can
recover on a later pulse. Overlapping beacons keep their own references. Turning Activator off in the beacon
menu still saves that choice.

Activator retains hard server safety caps of 64 active Resonance Beacon loaders and 256 unique ticketed chunks. Overlapping loaders are reference-counted, and disabling Activator releases its coverage instead of allowing the stored chunk mode to re-enable the selection.

### Global chunk-loader policy (Slimefun Legacy)

`plugins/Slimefun/configSFLAddons.yml` includes
`SlimefunLegacyAddition.PoweredBeacon.chunk-loading-mode: ONLINE`.

- `ONLINE` (**default**): reserve plugin chunk tickets only while at least one player is connected to the server; release tickets after the last player disconnects and restore configured beacons when someone joins.
- `ALWAYS`: reserve configured tickets while the server runs, including when no players are connected.
- `OFF`: release every Resonance Beacon ticket and hide the Activator power from the beacon's GUI. Existing beacon items, placed blocks, purchased tiers, and stored Activator choices are **not deleted**.

The operator command `/beacon mode online|always|off` applies and persists this setting immediately. Legacy `/beacon enable` now selects `ONLINE`; `/beacon disable` selects `OFF`. `/beacon status` reports the active policy and ticket count. Upgrading an existing configuration automatically migrates `chunk-loading-enabled: false` to `OFF`, and `true` to `ONLINE`. Explicit `chunk-loading-mode` overrides the retired boolean.

**Regionized runtime safety:** Paper/Purpur use the three modes above. On Folia or any
region-owned runtime, Resonance Beacon chunk tickets are **suspended** until
region-ownership-safe ticket operations can be verified end to end. This is a
fail-closed safety policy, not a claim that `ALWAYS` keeps Folia regions loaded.
The configured `ONLINE` / `ALWAYS` / `OFF` setting, existing beacon ownership,
purchased powers and saved Activator selections remain untouched, while the
Activator GUI option is hidden and `/beacon mode online|always` is refused.
The operator can still select `/beacon mode off`. Switching back to supported
Paper/Purpur restores normal behavior from the preserved configuration.

**Independent FoxyMachines setting:** FoxyMachines has its own `plugins/FoxyMachines/config.yml` `chunk-loading-mode` setting. Changing Resonance Beacon's mode does **not** alter FoxyMachines loaders. Historical FoxyMachines chunks used persistent vanilla `setForceLoaded` flags, so that addon requires a separate, guarded migration; Slimefun Legacy never clears these or administrator-owned forced chunks.

### Runtime pulse behavior

The gameplay field uses one elapsed-game-time pulse gate per beacon. The first eligible Slimefun block tick can run immediately and subsequent gameplay/energy pulses are limited to once per 20 game ticks. Pulse timing is independent of beacon X/Z coordinates, so a beacon cannot become permanently stuck between modulo phases when the global Slimefun ticker runs at a different cadence.

The visual yellow beam and **Show Effect Area** particle grid are deliberately separate from the gameplay pulse. They can display the configured physical beacon/field geometry, but they are not used as proof that a gameplay pulse executed.

Crops use bounded random samples in loaded covered chunks and within eight blocks vertically of the beacon instead of sampling random Y coordinates across the entire build height. Gravity Well affects AI mobs and dropped items on each resolved pulse, matching the established BeaconPlus behavior.

## Configuration migration

`config.yml` remains the generic/core Slimefun4 configuration. Adventurer's Curios and Resonance Beacon settings live in `configSFLAddons.yml`.

On upgrade, Slimefun Legacy checks for the retired `curiosities.yml` file and the old Curiosities/PoweredBeacon keys in `config.yml`. Values are copied into `configSFLAddons.yml` first. Only after the replacement file saves successfully are the obsolete Curiosities keys removed from `config.yml`. Unrelated generic Slimefun settings and unrelated Legacy additions are not removed.

If the replacement file cannot be saved, the old keys remain in `config.yml` so the migration is non-destructive.

## BeaconData compatibility

The old BeaconPlus **WORLD** storage layout is supported directly. By default Slimefun creates a `BeaconData` folder inside every world folder:

`<world>/BeaconData/<chunkX>.<chunkZ>.json`

The JSON layout remains the legacy shape:

```json
{"Beacons":[{"x":0,"y":64,"z":0,"customName":"Beacon","showParticles":true,"effects":{}}]}
```

The compatibility reader supports the old fields `x`, `y`, `z`, `customName`, `showParticles`, optional `overriddenRange`, and per-effect `level`, `selected`, and optional `modes`.

Legacy aliases such as `exp_boost`, `resist`, `fastdig`, `nightvision`, `immortality`, `fireExtinguisher`, and `fire_extenguisher` are recognized. Unknown/unapproved legacy effects (for example Glow, Invisible and Scale) are preserved in the compatibility JSON but ignored by the native Resonance Beacon runtime.

Legacy levels are mapped proportionally into three native tiers, so an old effect that was fully upgraded remains a Tier III unlock even if that old effect used a maximum level above three. The raw old `level` value is preserved when mirroring the JSON. Powers whose old maximum was already three or lower retain their old numeric tier directly.

Existing legacy records contain no owner UUID. Imported beacons are therefore operator-managed and their old unlock/selected levels are grandfathered rather than charging a new purchase cost. Native owner/progression metadata remains in Slimefun storage and is not injected into the compatibility JSON schema.

The reader also recovers the old double-encoded JSON failure mode and normalizes it on the next save.

### BeaconData config

`SlimefunLegacyAddition.PoweredBeacon.BeaconData` in `configSFLAddons.yml` controls:

- `enabled`
- `storage-type` (WORLD is the compatibility mode)
- `folder-name` (default `BeaconData`)
- `import-existing`
- `mirror-native-beacons`
- `bootstrap-legacy-activators`
- `honor-overridden-range`

This allows an existing BeaconPlus `BeaconData` directory to be copied directly into the appropriate world folder.

## Runtime boundaries

- One normal Slimefun `BlockTicker` handles periodic Resonance Beacon work.
- Event-driven XP, cooldown, Peaceful, Immortality, Radiation Absorber and player-state work share one listener.
- Tile-entity inspection is bounded to 96 states per pulse.
- Crop growth uses bounded per-covered-chunk random samples in a local vertical band.
- Normal field powers cover full-height chunk columns but never load chunks.
- Activator is the only Resonance Beacon system allowed to hold chunks loaded.
- Folia cross-region work is reduced to safe local behavior.
- Shutdown restores temporary player state, saves progression, and releases chunk tickets.
- No BeaconPlus3 runtime classes are loaded or bundled.
