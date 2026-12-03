# Native join-profile ownership acceptance

This fixture exercises the production `JoinListener` through three actual client
connections. Its purpose is to detect player inventory reads and armor-cache
updates made from a cold asynchronous profile callback outside the player's
native owner. It also checks that the owner/valid/online guard preserves a real
warm-profile join and skips a disconnected player.

`scripts/runtime/entity_retirement` remains a separate seven-case scheduler gate.
Armor-stand task retirement does not establish that a real player join uses that
scheduler correctly.

## Immutable baseline and candidate

The permanent baseline is the unchanged official Slimefun Legacy v83 asset:

| Property | Exact value |
| --- | --- |
| Tag | `v4.1.83` |
| Release ID | `467160991` |
| Asset ID | `825095974` |
| Asset | `Slimefun-Legacy4.1.83.jar` |
| Source | `07999236e2a66a55fb4fb510c869afc3f19194b4` |
| Bytes | `8,930,873` |
| SHA-256 | `1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73` |

The relevant `JoinListener`, `ThreadUtils`, `PlayerProfile` and
`ProfileDataController` source files are unchanged between that release source
and the Java regression baseline `9c4a1c7e106e9783acbef7484ee7e85371906cd5`.
Native baseline receipts identify the actual official release source, not `9c4`.
The workflow downloads the immutable published asset and verifies its exact
bytes, embedded source and version. It does not depend on an expiring Actions
artifact or rebuild the old release.

Baseline mode requires a specific off-owner production callback in both cold
cases. It returns `EXPECTED_BASELINE_DEFECT`, never `PASS`. It accepts either the
caller-specific `getArmor()` observation on the real database callback thread,
or the exact native `IllegalStateException` raised by the earlier player
inventory read. The latter must be retained in both logs with the precise
player UUID and `JoinListener` stack. Other exceptions fail the gate.

Candidate mode requires a separately source-pinned core and `PASS`: exactly one
owned production armor-cache read for cold and warm joins, and zero armor-cache
reads or callback exceptions for the disconnected player. Passing the Python
receipt contracts is not native acceptance.

## Real execution paths

Core has no prelogin profile loader. `PlayerProfile.get` invokes a cached profile
callback inline, while an uncached profile is loaded on the storage read
executor and completed on `SF-PLAYER_PROFILE-Callback-Thread`. The supported
`AsyncProfileLoadEvent` occurs before insertion into both profile caches.

The probe targets only its three disposable offline UUIDs. It injects a
`PlayerProfile` subclass through `AsyncProfileLoadEvent.setProfile`, preserving
the original UUID, backpack count and research set. The test rejects unexpected
historical data. The subclass delegates to the normal armor array and observes
only calls whose stack includes the real `JoinListener`.

| Case | Actual sequence | Acceptance |
| --- | --- | --- |
| Warm | Load the profile through the real controller before connecting; equip armor at `LOWEST` join priority; observe the normal production listener; verify at `MONITOR`. | Player is valid, online and owned during the real join; the production callback initializes current armor inline. No later armor tick can substitute for this observation. |
| Cold | Hold the asynchronous load event through the real join; replace armor after three owner ticks; teleport the player to chunk `(128,128)`; release the event after arrival. | The actual cold completion uses the database callback executor, then the production listener reads armor on the player's current native owner. Current physical armor is preserved. |
| Disconnect | Hold the cold event through join; close the actual client; observe `PlayerQuitEvent`; wait ten ticks and verify the player is offline. Folia must reject a native task for the retired player before the event is released. | The candidate does not read/update armor for the disconnected player and the fresh armor cache stays empty. |

Each gate has a 90-second deadline. No owner thread waits for profile loading.
The gate also prevents a fast future from completing before its callback is
registered, which could otherwise accidentally hide the cold asynchronous path.
The probe never clears caches or invokes `JoinListener` directly. A separate
callback registered through the public profile API records actual controller
completion without replacing the production callback.

Periodic armor tasks can populate the same cache independently. Consequently,
the caller-specific native owner observation is mandatory; a final populated
cache is not accepted as evidence that join initialization ran. The focused
Java regression tests retain the fine-grained delayed snapshot assertions.

## Runtime and wire pins

| Native runtime | Java | Client wire protocol | Test-only bridge |
| --- | --- | --- | --- |
| Paper 1.21.11 build 132 | 21 | 1.21.11 | None; direct protocol |
| Paper 26.3 build 273 | 25 | 26.1 | ViaVersion/ViaBackwards 5.12.3 |
| Folia 26.3 build 30 | 25 | 26.1 | ViaVersion/ViaBackwards 5.12.3 |

Server SHA-256 pins are in `run_probe.py` and the focused workflow. The client
reuses the unchanged `live_identity_monitor/client/package-lock.json`, with
`minecraft-protocol@1.68.0`. Its locked data includes both exact wire versions;
the runner checks support before booting the server. The 26.3 bridge uses the
monitor runner's existing checksum pins. These bridge plugins are disposable
test infrastructure and are not included in a core or addon release.

The fixture binds to loopback, explicitly whitelists the three names, disables
online authentication only inside the disposable server, and leaves spare
capacity for Folia's pending-login accounting. All servers require a new work
directory. Both clients and server must stop normally.

## Local execution

Prepare the existing lock without changing it:

```bash
cd scripts/runtime/live_identity_monitor/client
npm ci --ignore-scripts --no-audit --no-fund
```

Run the receipt rejection controls from the repository root:

```bash
python3 -m unittest scripts.test_join_profile_owner_probe -v
python3 -O -m unittest scripts.test_join_profile_owner_probe -v
```

Example baseline, using already checksum-pinned inputs:

```bash
python3 scripts/runtime/join_profile_owner/run_probe.py \
  --mode baseline --core /absolute/inputs/core-v83.jar \
  --expected-source 07999236e2a66a55fb4fb510c869afc3f19194b4 \
  --runtime paper-26.3-273 --server-jar /absolute/inputs/paper-26.3-273.jar \
  --java-home /absolute/jdk-25 \
  --client-dir scripts/runtime/live_identity_monitor/client \
  --work-dir /absolute/new-baseline-directory --allow-disposable-writes
```

For the candidate, use `--mode candidate`, supply `--core-metadata` generated by
the exact-source build, and pass its full commit to `--expected-source`. Optional
`--server-cache` and `--bridge-cache` reuse checksum-verified downloads; they do
not reuse worlds, databases, player files or receipts.
If a machine has a Java 21 runtime but only a newer full compiler, use
`--java-home` for that compiler and `--runtime-java-home` for Java 21. Probe
compilation always uses `--release 21`; the server process uses the separately
selected runtime. The workflow's Java installations contain both tools.

## Evidence and limits

`evidence.json` binds the native result to the input core SHA/size/source, exact
server, client lock, bridge hashes, probe source files, probe JAR and normal
shutdown. It retains per-case event order and counts, callback thread names,
native ownership, real join/quit receipts, armor captures, and both log streams.

The probe reports the actual loaded core, `JoinListener`, `ThreadUtils`,
`PlayerProfile`, `ProfileDataController` and probe class resources. The runner
compares them with the actual loaded JAR. For Paper remapping it verifies the
original uppercase SHA-256 entry and exact plugin filename in the remap index,
then retains the index and critical class bytes. This follows the reviewed
Supreme native binding pattern. A matching version string alone is insufficient.

The workflow retains failed logs and probe receipts as well as completed
evidence. Any narrowly recognized offline authentication-key lookup failure is
reported separately in `log_health`; it cannot replace a required player login,
mask a plugin exception or satisfy an expected baseline defect.
The sole exception matches the existing Supreme gate: the exact upstream
`Failed to request yggdrasil public key` error with the
`https://api.minecraftservices.com/publickeys` request and
`java.net.UnknownHostException: api.minecraftservices.com`. Other hosts, paths,
connection exceptions, messages or a `JoinListener` stack are rejected. The
number of retained DNS errors remains explicit in each log-health receipt.

This gate establishes the three described player ownership/lifecycle paths.
It does not claim historical world migration, backpack persistence, a crash
restart, automatic logout cache cleanup, addon acceptance or a new release.
Only actual source-bound native receipts establish a completed run.
