# Backpack Doctor restart probe

Use only an isolated, disposable Paper server with an empty SQLite database and no players. Bind exclusively to `127.0.0.1` on an ephemeral port and use offline mode for the synthetic owner. Keep automatic repairs off and use the bundled item models. This fixture creates test profiles and performs a real server-wide presentation repair. Keep it out of distributions and player worlds.

Compile the probe separately against the candidate Slimefun JAR and the server libraries. Use a separate output directory. Set `SERVER` to the absolute server directory and `PROBE_CLASSPATH` to the colon-separated classpath.

```sh
mkdir -p classes
javac --release 21 -encoding UTF-8 -proc:none -cp "$PROBE_CLASSPATH" -d classes BackpackDoctorProbe.java
jar cf "$SERVER/plugins/BackpackDoctorProbe.jar" -C classes . plugin.yml
```

Start three JVMs in order from the same server directory. Use `java -Dprobe.disposable=true -Dprobe.phase=PHASE -jar server.jar --nogui`. Replace `PHASE` with the phase name below. Require the matching `BACKPACK PASS` log line before stopping normally after each phase.

1. `seed` creates four linked database backpacks with consecutive owner numbers using both allocation methods for one synthetic player, four steel stacks with historical names, two trees of embedded bundles and distinct emerald counts.
2. `doctor` reads each UUID from the database, runs the migration-aware preview, checks that nothing changed, then runs presentation repair. Exactly five stacks must be repaired. The fifth embedded layer must be left alone.
3. `verify` reopens the four profiles after restart and performs the resource-pack sync preview. It rechecks ownership, links, slots, counts and exact stacks. No persisted rows may be rewritten by the preview.

The synthetic links are injected through the inventory API. This verifies storage preservation independently of player placement restrictions.
