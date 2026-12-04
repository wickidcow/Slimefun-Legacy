#!/usr/bin/env python3
"""Verify EnergyNet live-component, charge-bound and unloaded-chunk invariants."""

from __future__ import annotations

import re
import sys
from pathlib import Path


def read(root: Path, relative: str) -> str:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"Energy network correctness failed: missing file {relative}")
    return path.read_text(encoding="utf-8")


def compact(text: str) -> str:
    return " ".join(text.split())


def require(text: str, needle: str, label: str) -> None:
    if needle not in text:
        raise SystemExit(f"Energy network correctness failed: missing {label}: {needle}")


def require_absent(text: str, needle: str, label: str) -> None:
    if needle in text:
        raise SystemExit(f"Energy network correctness failed: forbidden {label}: {needle}")


def require_before(text: str, first: str, second: str, label: str) -> None:
    first_at = text.find(first)
    second_at = text.find(second)
    if first_at < 0 or second_at < 0 or first_at >= second_at:
        raise SystemExit(
            f"Energy network correctness failed: ordering violation for {label}: "
            f"expected {first!r} before {second!r}"
        )


def method_body(text: str, method_name: str) -> str:
    match = re.search(rf"\b{re.escape(method_name)}\s*\([^)]*\)\s*\{{", text)
    if not match:
        raise SystemExit(f"Energy network correctness failed: missing method {method_name}")

    start = match.end() - 1
    depth = 0
    for index in range(start, len(text)):
        char = text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return text[start + 1 : index]

    raise SystemExit(f"Energy network correctness failed: unterminated method {method_name}")


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    source = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/core/networks/energy/EnergyNet.java",
    )
    source_compact = compact(source)
    regulator_source = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/electric/EnergyRegulator.java",
    )
    regulator_tick_start = regulator_source.find("private void tick(")
    if regulator_tick_start < 0:
        raise SystemExit("Energy network correctness failed: missing EnergyRegulator private tick")
    regulator_tick = compact(method_body(regulator_source[regulator_tick_start:], "tick"))

    tick = compact(method_body(source, "tick"))
    classification = compact(method_body(source, "onClassificationChange"))
    generators = compact(method_body(source, "tickAllGenerators"))
    capacitors = compact(method_body(source, "tickAllCapacitors"))
    distribution = compact(method_body(source, "distributeEnergy"))
    storage = compact(method_body(source, "storeRemainingEnergy"))
    transport = compact(method_body(source, "syncNetworkTransportState"))
    transport_due = compact(method_body(source, "isTransportRefreshDue"))
    hologram_gate = compact(method_body(source, "shouldRefreshHologram"))
    balance_hologram = compact(method_body(source, "updateHologram"))
    accessible = compact(method_body(source, "isEnergyLocationAccessible"))
    safe_capacity = compact(method_body(source, "getSafeCapacity"))
    safe_charge = compact(method_body(source, "getSafeCharge"))
    stored_charge = compact(method_body(source, "getSafeStoredCharge"))
    set_safe_charge = compact(method_body(source, "setSafeCharge"))
    resolve_component = compact(method_body(source, "resolveLiveComponent"))
    resolve_generator = compact(method_body(source, "resolveLiveGenerator"))

    # Preserve the established network transaction order: collect supply, satisfy consumers,
    # then place the leftover back into network storage.
    require(tick, "tickAllGenerators(profileGenerators, remainingEnergy)", "generator supply phase")
    require(tick, "tickAllCapacitors(remainingEnergy)", "capacitor supply phase")
    require(tick, "distributeEnergy(remainingEnergy)", "consumer phase")
    require(distribution, "for (Map.Entry<Location, EnergyNetComponent> entry : consumers.entrySet())", "consumer traversal")
    require(tick, "storeRemainingEnergy(remainingEnergy)", "leftover storage phase")
    require_before(tick, "tickAllGenerators(profileGenerators, remainingEnergy)", "tickAllCapacitors(remainingEnergy)", "generator collection before capacitor collection")
    require_before(tick, "tickAllCapacitors(remainingEnergy)", "distributeEnergy(remainingEnergy)", "supply before consumers")
    require_before(tick, "distributeEnergy(remainingEnergy)", "storeRemainingEnergy(remainingEnergy)", "consumers before leftover storage")

    # Aggregate energy can exceed one component's signed-long range. Presentation may saturate,
    # but collection and both allocation phases must share the exact reusable transaction balance.
    require(source_compact, "private final EnergyNetBalance remainingEnergy = new EnergyNetBalance()", "reused exact energy balance")
    require(tick, "remainingEnergy.clear()", "transaction balance cleanup")
    require(generators, "supply.add(energy)", "exact generator output collection")
    require(generators, "supply.add(storedCharge)", "separate exact generator buffer collection")
    require(capacitors, "supply.add(charge)", "exact capacitor collection")
    require_absent(generators, "NumberUtils.flowSafeAddition", "saturated generator supply")
    require_absent(capacitors, "NumberUtils.flowSafeAddition", "saturated capacitor supply")
    require(distribution, "remainingEnergy.take(availableSpace)", "exact bounded consumer allocation")
    require(storage, "remainingEnergy.take(capacity)", "exact bounded remainder storage")
    require_absent(distribution, "remainingEnergy.saturatedValue()", "presentation balance used for consumer allocation")
    require_absent(storage, "remainingEnergy.saturatedValue()", "presentation balance used for storage allocation")
    require_before(storage, "i < capacitorStorageSnapshot.size", "i < generatorStorageSnapshot.size", "capacitor refill before generator buffers")

    # Profiling must remain absent from the normal hot path while requested samples still close
    # generator entries across early-exit paths and exclude their elapsed time from the regulator.
    require(tick, "boolean profileGenerators = timestamp != 0L", "primitive regulator profiler gate")
    require(source_compact, "private long generatorProfileNanos", "reused generator profiler accumulator")
    require(generators, "long timestamp = profileGenerators ? Slimefun.getProfiler().newEntry() : 0L", "generator profiler idle fast path")
    require(generators, "finally { if (timestamp != 0L)", "generator profiler finally close guard")
    require(generators, "Slimefun.getProfiler().closeEntry(loc, item, timestamp)", "generator profiler close")
    require(generators, "generatorProfileNanos += time", "generator profiler primitive accumulation")
    require(tick, "timestamp + generatorProfileNanos", "generator time excluded from regulator profile")
    require_absent(source_compact, "AtomicLong profiledTimestamp", "per-tick regulator profiler allocation")
    require(tick, 'var profiler = Slimefun.getProfiler()', "single EnergyNet profiler lookup")
    require(tick, "Location regulatorLocation = blockData.getLocation()", "canonical regulator location reuse")
    require(tick, "regulator.equals(regulatorLocation)", "regulator ownership lookup without Block location allocation")
    require(tick, "VanillaPowerStateBridge.sync(regulatorLocation, false)", "duplicate regulator transport-state sync")
    require(tick, 'profiler.startPhase()', "requested EnergyNet phase timers")
    require(tick, 'closePhase("EnergyNet", "network discovery"', "network discovery phase")
    require(tick, 'closePhase("EnergyNet", "consumer distribution"', "consumer distribution phase")
    require(tick, 'closePhase("EnergyNet", "remainder storage"', "remainder storage phase")
    require(tick, 'closePhase("EnergyNet", "transport state"', "transport-state phase")
    require(tick, 'closePhase("EnergyNet", "hologram"', "hologram phase")
    require(tick, 'closePhase("EnergyNet", "duplicate regulator state"', "duplicate-regulator state phase")
    require(tick, 'closePhase("EnergyNet", "duplicate regulator hologram"', "duplicate-regulator hologram phase")

    # The outer Energy Regulator ticker includes lookup and optional player-visualizer work that
    # does not belong to EnergyNet's internal phase table. Keep those costs visible in requested
    # detailed samples so an expensive visualizer pulse cannot be mistaken for power distribution.
    require(regulator_tick, 'var profiler = Slimefun.getProfiler()', "single Energy Regulator profiler lookup")
    require(regulator_tick, 'closePhase("EnergyRegulator", "network lookup"', "regulator network lookup phase")
    require(regulator_tick, 'closePhase("EnergyRegulator", "network execution"', "regulator network execution phase")
    require(regulator_tick, 'closePhase("EnergyRegulator", "player visualizer"', "regulator player visualizer phase")
    require_before(
        regulator_tick,
        'closePhase("EnergyRegulator", "network lookup"',
        'closePhase("EnergyRegulator", "network execution"',
        "regulator lookup before network execution",
    )
    require_before(
        regulator_tick,
        'closePhase("EnergyRegulator", "network execution"',
        'closePhase("EnergyRegulator", "player visualizer"',
        "regulator network execution before visualizer",
    )

    # Regulator holograms are presentation state. Unchanged labels should not traverse the hologram
    # service every tick, but periodic refresh still repairs a despawned/external hologram.
    require(source_compact, "HOLOGRAM_REVALIDATE_INTERVAL_TICKS = 20L", "hologram revalidation interval")
    require(source_compact, "HOLOGRAM_MODE_BALANCE = 0", "balance hologram mode")
    require(source_compact, "HOLOGRAM_MODE_DUPLICATE_REGULATOR = 1", "duplicate-regulator hologram mode")
    require(source_compact, "HOLOGRAM_MODE_NO_NETWORK = 2", "no-network hologram mode")
    require(tick, "shouldRefreshHologram(regulatorLocation, HOLOGRAM_MODE_DUPLICATE_REGULATOR, 0L, 0L)", "duplicate-regulator hologram gate")
    require(tick, "shouldRefreshHologram(regulatorLocation, HOLOGRAM_MODE_NO_NETWORK, 0L, 0L)", "no-network hologram gate")
    require(balance_hologram, "shouldRefreshHologram(location, HOLOGRAM_MODE_BALANCE, supply, demand)", "balance hologram gate")
    require(hologram_gate, "hologramMode == mode", "unchanged hologram mode comparison")
    require(hologram_gate, "hologramSupply == supply", "unchanged hologram supply comparison")
    require(hologram_gate, "hologramDemand == demand", "unchanged hologram demand comparison")
    require(hologram_gate, "gameTime < nextHologramRefreshTick", "periodic hologram self-heal gate")
    require(hologram_gate, "nextHologramRefreshTick = gameTime + HOLOGRAM_REVALIDATE_INTERVAL_TICKS", "hologram refresh scheduling")
    require_before(
        balance_hologram,
        "if (!shouldRefreshHologram(location, HOLOGRAM_MODE_BALANCE, supply, demand))",
        "NumberUtils.getCompactDouble",
        "skip unchanged regulator label before string formatting",
    )

    # Stable connector/player-head transport state is presentation state, not energy truth. Skip
    # the full connector walk while the desired state is unchanged, but refresh immediately when
    # topology changes and periodically self-heal externally modified vanilla block state.
    require(source_compact, "TRANSPORT_STATE_REVALIDATE_INTERVAL = 20", "network transport revalidation interval")
    require(classification, "transportStateDirty = true", "topology-change transport refresh")
    require(transport, "long gameTime = regulator.getWorld().getGameTime()", "transport game-time revalidation clock")
    require(source_compact, "private long nextTransportStateRevalidateTick = -1L", "per-network transport refresh deadline")
    require(transport, "isTransportRefreshDue(gameTime, nextTransportStateRevalidateTick)", "deadline-based transport refresh")
    require(transport, "Math.floorMod(regulator.hashCode(), TRANSPORT_STATE_REVALIDATE_INTERVAL)", "staggered initial transport phase")
    require(transport, "nextTransportStateRevalidateTick = gameTime +", "re-arm transport deadline after an actual refresh")
    require_absent(transport, "gameTime + regulator.hashCode()", "modulo refresh that can starve fixed-cadence tickers")
    require(transport_due, "gameTime >= nextRevalidationTick", "deadline arrival check")
    require(transport_due, "nextRevalidationTick - gameTime > TRANSPORT_STATE_REVALIDATE_INTERVAL", "world-clock rewind recovery")
    require(transport, "transportPowered == powered", "unchanged transport-state comparison")
    require(transport, "!periodicRevalidation", "periodic transport self-heal gate")
    require(transport, "transportStateDirty = false", "transport dirty-state reset")
    require(transport, "transportPowered = powered", "transport desired-state cache update")
    require_before(
        transport,
        "if (!transportStateDirty && transportPowered == powered && !periodicRevalidation)",
        "for (Location loc : connectorNodes)",
        "stable-state fast path before connector walk",
    )

    # Paper accessibility is not a chunk-loaded guarantee. Energy state must never force or
    # touch an unloaded component chunk.
    require(accessible, "isLocationAccessible(location)", "Folia ownership guard")
    require(accessible, ".isChunkLoaded(", "loaded-chunk guard")
    require(source_compact, "if (!isEnergyLocationAccessible(loc))", "energy-node accessibility checks")

    # Cached node identities can become stale between topology updates. Every active type must
    # re-resolve against the current Slimefun id before state is read or written.
    require(distribution, "resolveLiveComponent( loc, entry.getValue(), data.getSfId(), EnergyNetComponentType.CONSUMER, consumers)", "consumer identity refresh")
    require(capacitors, "resolveLiveComponent( loc, entry.getValue(), data.getSfId(), EnergyNetComponentType.CAPACITOR, capacitors)", "capacitor identity refresh")
    require(storage, "EnergyNetComponentType.CAPACITOR, capacitors", "capacitor identity refresh before storage")
    require(generators, "resolveLiveGenerator(loc, provider, data.getSfId())", "generator identity refresh")
    require(storage, "resolveLiveGenerator(loc, cached, data.getSfId())", "generator identity refresh before storage")
    require(resolve_component, "cache.remove(loc, cached)", "stale component cache eviction")
    require(resolve_generator, "generators.remove(loc, cached)", "stale generator cache eviction")

    # Data that has not finished loading must be requested and skipped rather than treated as
    # zero and overwritten.
    require(distribution, "if (!data.isDataLoaded()) { StorageCacheUtils.requestLoad(data); continue; }", "consumer load guard")
    require(capacitors, "if (!data.isDataLoaded()) { StorageCacheUtils.requestLoad(data); continue; }", "capacitor load guard")
    require(generators, "if (!data.isDataLoaded()) { StorageCacheUtils.requestLoad(data); continue; }", "generator load guard")
    require(storage, "StorageCacheUtils.requestLoad(data)", "storage load guard")

    # Supply collection and remainder storage happen in the same regulator transaction. Reuse the
    # already resolved source/container/capacity state rather than repeating block-storage lookups for
    # every capacitor and generator later in that same tick.
    require(source_compact, "EnergyStorageSnapshot", "reusable energy-source storage snapshots")
    require(capacitors, "capacitorStorageSnapshot.add(loc, component, data, capacity, charge, rawCharge)", "capacitor storage snapshot")
    require(re.sub(r"\s+", "", generators), "generatorStorageSnapshot.add(loc,provider,data,storageCapacity,storedCharge,rawStoredCharge)", "generator storage snapshot")
    require(source_compact, "private long[] charges", "source charge snapshot")
    require(storage, "capacitorStorageSnapshot.containers[i]", "cached capacitor data reuse")
    require(storage, "generatorStorageSnapshot.containers[i]", "cached generator data reuse")
    require(storage, "capacitorStorageSnapshot.charges[i]", "cached capacitor charge reuse")
    require(storage, "generatorStorageSnapshot.charges[i]", "cached generator charge reuse")
    require(storage, "if (stored != previousCharge)", "skip unchanged source charge writes")
    require(storage, "capacitorStorageSnapshot.rawCharges[i]", "retain capacitor excess at its source")
    require(storage, "generatorStorageSnapshot.rawCharges[i]", "retain generator excess at its source")
    require(storage, "previousRawCharge - previousCharge + stored", "restore only the transferable source remainder")
    require(storage, "Math.max(capacity, previousRawCharge)", "preserve existing source reserve without allowing growth")
    require_absent(storage, "component.addCharge", "bypassing custom source setter")
    require_absent(storage, "component.removeCharge", "bypassing custom source setter")
    require_absent(storage, "StorageCacheUtils.getDataContainer", "duplicate remainder-storage data lookup")
    require_absent(storage, "isEnergyLocationAccessible(loc)", "same-tick source accessibility recheck")
    require_absent(capacitors, "VanillaPowerStateBridge.sync(loc, charge > 0)", "pre-storage capacitor presentation sync")
    require(storage, "VanillaPowerStateBridge.sync(loc, resultingCharge > 0)", "final capacitor presentation sync")
    require(generators, "Set<Location> explodedBlocks = null", "lazy generator failure-set allocation")
    require(generators, "if (explodedBlocks == null)", "on-demand generator failure-set creation")
    require(generators, "if (explodedBlocks != null)", "conditional failed-generator cleanup")
    require_absent(generators, "Set<Location> explodedBlocks = new HashSet<>()", "healthy-tick generator failure-set allocation")

    # Network-visible energy must always remain in legal bounds even if old persisted data or
    # an addon implementation returns an invalid number.
    require(safe_capacity, "Math.max(0L, component.getCapacityLong(loc, data))", "non-negative capacity bound")
    require(safe_charge, "Math.min(getSafeStoredCharge(component, loc, data, capacity), capacity)", "transferable charge 0..capacity bound")
    require(stored_charge, "Math.max(0L, component.getChargeLong(loc, data))", "retain non-negative actual stored charge")
    require(stored_charge, "if (capacity <= 0)", "disabled storage has no transferable supply")
    require(set_safe_charge, "NumberUtils.clamp(0L, charge, capacity)", "write 0..capacity bound")
    require(set_safe_charge, "component.setCharge(loc, safeCharge, data)", "loaded-container energy write")
    require(generators, "Math.max(0L, provider.getGeneratedOutputLong(loc, data))", "non-negative generator output")
    require(generators, "getSafeStoredCharge(provider, loc, data, storageCapacity)", "original generator stored charge")
    require(generators, "Math.min(rawStoredCharge, storageCapacity)", "bounded generator transferable charge")
    require(generators, "provider.isChargeable(loc, data)", "location-aware generator storage admission")
    require(capacitors, "getSafeStoredCharge(component, loc, data, capacity)", "original capacitor stored charge")
    require(capacitors, "Math.min(rawCharge, capacity)", "bounded capacitor transferable supply")
    require(distribution, "getSafeCharge(component, loc, data, capacity)", "bounded consumer charge")

    # Direct location-only charge reads/writes can race storage reloads and bypass the already
    # validated data container. Keep EnergyNet on the loaded-container path.
    require_absent(source_compact, ".getChargeLong(loc);", "location-only charge read")
    require_absent(source_compact, ".setCharge(loc, capacity);", "location-only capacity write")
    require_absent(source_compact, ".setCharge(loc, remainingEnergy);", "location-only remainder write")

    # Stable vanilla player-head power states are a presentation mirror, not energy truth. Avoid
    # re-reading Bukkit block data every energy tick. Periodic self-heal checks are distributed
    # across a stable per-location phase so many networks do not all revalidate in the same tick.
    bridge = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/core/networks/energy/VanillaPowerStateBridge.java",
    )
    bridge_compact = compact(bridge)
    bridge_sync = compact(method_body(bridge, "sync"))
    bridge_cache = compact(method_body(bridge, "cache"))

    require(bridge_compact, "REVALIDATE_INTERVAL_TICKS = 20L", "20-tick power-state revalidation")
    require(bridge_compact, "MAX_CACHED_LOCATIONS = 32_768", "bounded power-state cache")
    require(bridge_compact, "Map<Location, CachedState> LAST_APPLIED_STATE = new ConcurrentHashMap<>()", "thread-safe power-state cache")
    require(bridge_sync, "CachedState cached = LAST_APPLIED_STATE.get(location)", "cached desired-state lookup")
    require(bridge_sync, "cached.powered == powered", "unchanged-state fast path")
    require(bridge_sync, "gameTime < cached.nextValidationTick", "staggered periodic self-heal gate")
    require_before(bridge_sync, "CachedState cached = LAST_APPLIED_STATE.get(location)", "Block block = location.getBlock()", "cache check before Bukkit block access")
    require(bridge_sync, "powerable.isPowered() != powered", "write only on actual vanilla-state change")
    require(bridge_sync, "cache(location, powered, gameTime, cached)", "successful validation refresh with cached entry reuse")
    require(bridge_cache, "phase = Math.floorMod(location.hashCode(), REVALIDATE_INTERVAL_TICKS)", "stable per-location validation phase")
    require(bridge_cache, "nextValidationTick = gameTime + 1L", "future validation scheduling")
    require(bridge_cache, "phase - Math.floorMod(nextValidationTick, REVALIDATE_INTERVAL_TICKS)", "phase-aligned validation offset")
    require(bridge_cache, "REVALIDATE_INTERVAL_TICKS);", "validation offset modulus")
    require(bridge_cache, "if (cached != null)", "existing power-state cache entry reuse")
    require(bridge_cache, "cached.powered = powered", "in-place cached desired-state update")
    require(bridge_cache, "cached.nextValidationTick = nextValidationTick", "in-place validation deadline update")
    require(bridge_cache, "LAST_APPLIED_STATE.size() >= MAX_CACHED_LOCATIONS", "cache size cap check")
    require(bridge_cache, "LAST_APPLIED_STATE.clear()", "cache overflow recovery")
    require(bridge_cache, "LAST_APPLIED_STATE.putIfAbsent(location.clone(), created)", "stable key cloned only on first insertion")
    require(bridge_compact, "private volatile boolean powered", "thread-visible cached power state")
    require(bridge_compact, "private volatile long nextValidationTick", "thread-visible cached validation deadline")

    print("Energy network correctness verification passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
