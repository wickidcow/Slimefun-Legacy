# Disposable storage integration probe

Only use a new, isolated Paper server. The probe creates blocks, pauses tickers, runs real console confirmations from its own test review and log, and shuts down the server. Keep it out of plugin distributions and production worlds.

Use Java 25 with Paper 26.3 build 273 or Paper 26.4 build 64 (alpha), matching Slimefun Legacy, FluffyMachines, Networks with storage scan and bulk quantum support, BetterChests with the drawer bridge and the usual dependencies. Compile `StorageProbe.java` against the server libraries and these plugin JARs. Package the compiled classes and this directory's `plugin.yml` together at the root of a separate test plugin JAR. The commands below use a colon-separated classpath in `PROBE_CLASSPATH` and an empty output directory.

```sh
javac --release 25 -encoding UTF-8 -cp "$PROBE_CLASSPATH" -d classes StorageProbe.java
jar cf StorageProbe.jar -C classes . plugin.yml
```

1. In the disposable server directory set `server-ip=127.0.0.1`, `server-port=0` and `level-name=drawer-doctor-disposable` in server.properties. Keep all players disconnected, leave gameplay enabled and disable automatic item repairs. Install the probe alongside the plugins. Copy the core's bundled item-models.yml to plugins/Slimefun so STEEL_INGOT has a positive model. Keep the default Paper latest.log file.
2. Start with `java -Dprobe.phase=full -jar server.jar --nogui > full.log 2>&1`. Keep the world, plugin data and database together. The probe checks 43 quantum items, a barrel reserve of 100 plus 37 and 64 real outputs and a drawer ledger of 37 mirrored to cargo. Both scans must leave old items intact. The probe previews all three stores, drops its chunk ticket and waits up to 30 seconds for Paper to unload the chunk. Both confirmations must skip the unloaded stores without a chunk load event or saved updates. The probe deliberately reloads the chunk, reads the three stores again, checks the original counts and templates and tries the spent Quantum token before requesting a fresh preview.

   Immediately after the next bulk confirmation the probe withdraws one ingot through Networks before the scheduled write. The cache and block data must stay at 42 with the original model. Returning that ingot must consume it and restore 43. Replaying the old token must fail before a fresh preview and confirmation can update the model. This is a controlled tick interleaving with machine tickers paused. It does not exercise concurrent player access or an abrupt server crash.

   The barrel checks cover ordinary confirmation, a changed reserve, changed slot quantities at a fixed total and removing and restoring an identical output stack after preview. All three stale storage approvals must defer the barrel. The final explicit automatic storage update must succeed. It also rejects extra drawer PDC and the wrong count.
3. After normal shutdown start the same server with `-Dprobe.phase=verify`, capturing verify.log. The probe compares all stored templates and counts with fresh items after restart.
4. In a separate fresh test directory use the same compiled probe with the previous BetterChests 1.0.5 JAR without the bridge. Run `-Dprobe.phase=legacy` and capture legacy.log. The old drawer must stay unchanged even with automatic storage authorization.
5. Run `python3 check_logs.py full.log verify.log legacy.log plugins/Slimefun/backups/resource-pack-doctor` with the three captured logs and the full run’s backup directory. The optional fourth argument checks the barrel reserve, drawer balance and ledger, both original templates and all four original slots. Use only the fresh fixture’s journals. Never reuse test review codes on another server.

To exercise cached owners as well, repeat the full and verify pair in another fresh directory with `dataLoadMode: LOAD_ON_STARTUP` in plugins/Slimefun/block-storage.yml before the first boot. Keep SQLite and all other settings the same. Run the log checker on each pair with the legacy log. The default `LOAD_WITH_CHUNK` mode can report deferred database rows while startup loading can report unavailable cached owners. Neither path should save any items while the chunk is unloaded.

## Abrupt-stop qualification remains open

A separate disposable test on Paper 26.3 build 273 and Java 25 used Legacy `eb89907d`, Networks `e5d4eda0`, BetterChests `f528dee7`, FluffyMachines 26.2.26 and SQLite with `LOAD_WITH_CHUNK`. Each of two runs started from a copy of the same cleanly stopped fixture with the original model absent. The test ran the unload and withdrawal checks, confirmed the new Quantum model and completed the drawer and barrel updates. The test process stopped without shutdown hooks after the final storage update, about 12 seconds after Quantum reported one verified change.

Both restarts read the original Quantum template with 43 items. A fresh bulk preview offered the model change again. The barrel and drawer retained the updated templates and counts of 201 and 37. Normal shutdown and restart preserved all three changes. The abrupt stop was a separate experiment. The packaged probe here only requests normal shutdown.

Keep this case open until the Networks owner can confirm a durable save with the same cache, count and template. Recheck on a disposable copy with transfers paused, then test a changed owner and an interrupted save before claiming crash safety.
