# Source-specific native IE2 GEO Quarry evidence

This contract supports issue [#581](https://github.com/wickidcow/Slimefun-Legacy/issues/581).
It does **not** authorize any repair for historical items under
[#578](https://github.com/wickidcow/Slimefun-Legacy/issues/578).

## Evidence source

InfinityExpansion2's merged [PR #72](https://github.com/wickidcow/SF_InfinityExpansion2/pull/72)
records a disposable native **actual** `GeoQuarry.process` producer fixture for
`SMALL_URANIUM`. The producer runs against a real registered GEO Quarry
`BlockMenu`, then tests inventory/entity identity, the saved-world output
after a second server JVM boot, and quantity conservation.

Use the files from the **same exact CI run**, retaining their original bytes:

- `release-runtime-evidence.json` — native seed/verify phase receipts and exact
  SHA-256 checksums for the core, server, IE2 addon, and native probe source.
- `plugins/NativeModernizationProbe/native-geo-uranium.bin` — actual captured
  one-item-type output from the machine, not a copy of the registered template.
- The exact built IE2 JAR referenced by that run.
- The exact `scripts/runtime/release/NativeModernizationProbe.java` source bytes
  checked out by that IE2 run (its SHA-256 must equal `probe_sha256` in the
  native receipt). Do not supply a different checkout or a rewritten source.
- The exact Slimefun Legacy core JAR and Paper server JAR used by the run.
- A Slimefun registry inventory from that **same** core/server pair.

The SHA-256 values of the core and server MUST match the target report. A native
receipt from an earlier Legacy candidate cannot be attached to a newer core's
report. Re-run the IE2 native fixture against the target exact core and server
bytes. A server build number, tag, or version string is not a replacement for a
matching artifact digest.

## Automatic Doctor integration

The `Resource Pack Doctor Migration` workflow runs the same-build integration
after the existing three-boot Doctor fixture on the pinned **Paper 26.3 build
145** lane. The runtime matrix explicitly selects this lane with
`ie2_geo_native: true`. IE2 has no asserted Folia admission, so this producer
fixture does not run on the Folia lanes.

`scripts/doctor_ie2_geo_probe.py` checks the complete current addon source and
official-release locks, the clean pinned IE2 checkout, its official JAR, and the
completed Doctor core/server receipts before starting another disposable runtime.
The native harness uses the exact Doctor server JAR and runtime cache. It creates
a new world and plugin directory; it does not reuse the Doctor world or operate
on a server supplied by an administrator.

The original pinned IE2 harness runs its existing mob-card, modernization
seed/restart, and historical Forge seed/crash/recovery phases. Its Kotlin 2.3.21
stdlib and reflect inputs are separately byte-size/SHA-256 pinned in
`compatibility/doctor-ie2-geo-libraries.json`. The current IE2 source and official
JAR identities come from the existing coordinated release locks.

After successful native execution, the helper rechecks its input identities and
passes the original GEO receipt, captured output and probe source into the
existing strict importer. It preserves `identity-coverage.json` and writes the
separate `identity-coverage-ie2-geo.json` only after accepting exactly one new
`ie2_geo_quarry_actual_output_restart` case. Existing actual cases and every broad
producer row/count must remain unchanged. Failed or incomplete execution does
not produce an accepted integrated report.

The normal `resource-pack-doctor-paper-26.3-145` artifact retains both reports.
The separate `doctor-ie2-geo-paper-26.3-145` artifact retains the original native
receipt, capture, phase results, logs, official IE2 binary and pinned probe source
for independent checking. This is evidence for a fresh, controlled actual GEO
producer and its restart. It does not close the live historical mismatch in
#578, the complete #581 coverage matrix, or the historical QuickShop report in
#615.

## Optional import

```sh
python3 scripts/identity_coverage.py \
  --registry path/to/identity-registry.json \
  --core path/to/Slimefun.jar \
  --server path/to/server.jar \
  --output path/to/identity-coverage.json \
  --ie2-geo-evidence path/to/release-runtime-evidence.json \
  --ie2-geo-capture path/to/native-geo-uranium.bin \
  --ie2-geo-addon-jar path/to/SF_InfinityExpansion2.jar \
  --ie2-geo-probe-source path/to/NativeModernizationProbe.java
```

All four `--ie2-geo-*` arguments are required together. Incomplete,
symlinked, missing, modified, cross-core, cross-Paper, mismatched addon, or
mismatched native-probe source evidence fails closed. If the optional inputs are omitted, the normal report
remains unchanged.

The importer records a single `actual_cases` PASS only for the verified
`ie2_geo_quarry_actual_output_restart` fixture. It **never** turns a registry
item's broad `machine`, `cargo`, or `storage_restart` row into PASS. All
other source/producer combinations remain `UNTESTED` or their separately
supported state. The report contains only fixture metadata and digests, never
private PDC payloads, player IDs, or historical saved-item bytes.

## Remaining work

- Independently capture real Supreme Tech Generator outputs with exact native
  source, merged inventory, and restart receipts.
- Capture and compare actual Cargo transfers, Fluffy barrels and other storage
  holders, checking full, partially filled, and incompatible stacks.
- Verify a genuine old-versus-new AlbionMC saved-item pair with an untouched
  rollback copy and exact quantity/ownership conservation before designing an
  optional historical repair. Do not use fresh template equivalence as proof
  that older stored items have been repaired.
