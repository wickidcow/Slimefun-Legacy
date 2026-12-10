# Numeric live player upgrade probe

This is a private Paper 26.3 build 273 test harness for v4.1.84 development. It creates a fresh disposable server directory, binds to 127.0.0.1 and restricts entry to two non-operator probe clients. Do not install the test plugin in any existing server.

## What it exercises

The clients use the locked Node 24 Minecraft 26.1 protocol via the same two test-only bridges as the native identity monitor. No join events are fabricated. The fixture fills 36 storage slots, one offhand slot and 27 Ender Chest slots per player. It checks 4,160 items in 128 stacks, including two already-current stacks and two with deliberately different model IDs. Exact item comparisons include quantity, opaque binary data, owner, charge, model flags, strings, colors, lore and display name.

1. The first boot seeds both players, disconnects them and uses the actual scan and confirmation commands.
2. The second boot checks a disabled join after the one-time migration, then switches the live session off and back on during the normal join delay. Old callbacks must leave the items untouched. A new pair of joins updates 124 missing models. Rejoining and turning off must preserve exactly the same 124 before-images. Every original is decoded and compared by owner, inventory and slot.
3. The final startup must keep live repair off despite shutdown with a live window open. There must be no automatic sweep. Both clients verify saved items on disk through normal login.

Run again with `--mid-flight` to interrupt publication after the first group of commits. Both players must retain exactly their state at the interruption until they reconnect. A staged backup may exist without a committed update. This variant permits at most 16 extra before-images for the interrupted batches. Every row must still decode to the original for the owner and slot. The completed journal must remain unchanged across restart.

Per-tick data comes from Paper ServerTickEndEvent. The third field in each trace is the cumulative count from Doctor's live player report. Four lanes and up to four occupied slots each permit at most 16 observed changes per tick in this workload. The duty cycle excludes unrelated sustained load. Whole-server elapsed times include startup work and the test instrumentation. These measurements do not guarantee a TPS value.

## Run in disposable staging

Use Python 3.11 or newer, JDK 25 and Node 24. Copy the three files NumericJoinProbe.java, plugin.yml and run_numeric_join.py into an empty staging directory. Run these steps there. REPO points to a checked-out source tree, CORE to its independently verified plugin JAR and SOURCE to the matching commit. Use the full 40-character lowercase Git commit. The harness rejects a missing, mismatched or duplicate git.source.commit before starting a server and records the JAR digest.

Prepare a disposable Paper template directory containing server.jar whose SHA-256 is 2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364. Run the launcher with --version to generate its libraries, cache and versions directories. Set TEMPLATE to that template directory. Set TRIAL to a new directory name under an existing scratch directory.

```bash
cp -r "$REPO/scripts/runtime/live_identity_monitor/client" ./client
(cd client && npm ci --ignore-scripts --no-audit --no-fund)
mkdir bridges
PYTHONPATH="$REPO/scripts/runtime/live_identity_monitor" python3 -B -c 'from pathlib import Path; import run_probe; run_probe.stage_bridges(Path("bridges"), None)'
python3 -B run_numeric_join.py "$REPO" "$JAVA_HOME" "$SOURCE" "$CORE" "$TEMPLATE" "$TRIAL"
python3 -B run_numeric_join.py --mid-flight "$REPO" "$JAVA_HOME" "$SOURCE" "$CORE" "$TEMPLATE" "${TRIAL}-mid-flight"
```

The output directory contains evidence.json, three console logs, seven client logs, and raw tick traces under plugins/NumericJoinProbe. Inspect warnings and any version-fetch errors. These tests leave client rendering, actual Albion inventories, production authentication, active player shops and cross-fork upgrade and rollback unverified.
