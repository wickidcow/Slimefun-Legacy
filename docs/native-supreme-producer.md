# Native Supreme producer and physical stack identity

This core-owned harness tests the actual registered Supreme Tech Generator against an exact candidate Slimefun JAR. It retains the independently authored release-pair witness unchanged and adds a separate plugin for loaded-binary receipts and native metadata guards.

The entry point is `scripts/runtime/supreme_producer/run_probe.py`. CI is `.github/workflows/native-supreme-producer.yml`; synthetic receipt rejection tests are `scripts/test_supreme_producer_probe.py`.

## Independent witness and immutable inputs

The original producer probe is copied byte-for-byte from [Supreme PR #59](https://github.com/wickidcow/SF_Supreme/pull/59), source [3f1b6b46850181abb2d76ce23efabdc2fa9af690](https://github.com/wickidcow/SF_Supreme/blob/3f1b6b46850181abb2d76ce23efabdc2fa9af690/scripts/runtime/native-tech/SupremeNativeTechProbe.java). Its Git blob is `c591d0ff27f01b32aa29318b1f8686d92cf5af2c` and SHA-256 is `812bfb884835b49d8349c7b1268e590fc98c87cf12e9863854e5ad19d8461be0`. Compilation refuses any changed source. Its original external runner and draft PR are not modified by this harness.

| Input | Exact source/build | SHA-256 |
| --- | --- | --- |
| Published Slimefun Legacy 4.1.83 baseline | `07999236e2a66a55fb4fb510c869afc3f19194b4`; 8,930,873 bytes | `1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73` |
| Published Supreme 1.0.22 | `88f423b1e4df9673b4be46d4f71401b76257fcbf`; 488,789 bytes | `43d43853e3884eb19b41e07bf3a32107a57aed5f3f618c2984c67b01c059b80b` |
| Minimum Paper | 1.21.11 build 132, Java 21 | `5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba` |
| Current stable Paper | 26.3 build 273, Java 25 | `2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364` |

The candidate core has a separate SHA-256, version and full source commit in its build metadata. The runner validates those against the supplied JAR and embedded `git.properties` and `plugin.yml` before starting a disposable server. Both helper plugins compile with Java 25 and `--release 21`.

## What baseline and candidate results mean

**Baseline mode** accepts only the original witness's exact known first-delivery assertion: the distinct existing CARBONADO stack grows from three to eight, all five produced units are assimilated into it, and its original metadata remains intact. It requires the exact assertion text, delivery slots, quantities, typed native NBT preimages and output bytes. A different error, missing assertion or extra output is a failure. Its manifest status is `EXPECTED_BASELINE_DEFECT`, never `PASS`; there is no baseline restart claim.

**Candidate mode** requires the same unmodified producer probe to finish both seed and restart phases. The generator runs on native Paper's main thread, with a real registered CARBONADO card, machine block, menu and persisted block data. Only the disposable Supreme configuration changes: base cycle time 1800 to 3 and maximum output 64 to 5. No generator logic, installed addon bytes or production item templates change.

The producer probe checks full-output and no-charge controls, six paid progress ticks, one completed-cycle delivery with no extra charge, five fresh output items in a separate slot and the unchanged distinct stack of three. It also checks the card and registered item/recipe templates, and merges the fresh output with a fresh registered reference in a native Bukkit inventory.

After removing the fixture card, the companion waits for twenty consecutive native tick samples with no active Slimefun/Supreme Bukkit workers (bounded to 1,800 ticks), retaining a same-process readiness receipt. The runner then sends a normal `stop`, requires exit code zero and an on-disable receipt indicating server shutdown, then starts a distinct JVM in the same fixture directory. The original probe reloads the saved machine/menu and requires exact quantities and metadata. Seed capture files must retain their original hashes. The final candidate manifest is written only after both native boots, their shutdown receipts and the restart checks pass.

The separate `SupremeCandidateBindings` plugin runs ten native physical-stack guards on each boot: rich display name with hover data, rich lore with hover data, changed string PDC value, changed PDC type, and an identical-metadata positive control, each through `DirtyChestMenu` and `ItemStackService`. With all other slots full, distinct items must provide no merge capacity and remain entirely undelivered with unchanged existing/input/remainder bytes. The identical case must merge three plus five into eight. Each case also checks bidirectional physical comparison through `ItemStackWrapper`; the menu checks verify persistence change sequences. These supplemental guards use fresh in-memory inventories each boot; their typed PDC fixtures are not a historical-item migration or persisted-PDC round-trip claim.

Eight additional controls compare a real held `CraftItemStack` in both directions with the raw registered `SlimefunItemStack`, its clone, a plain `ItemStack` and the immutable metadata-caching `ItemStackWrapper`. They record the actual Java classes and raw platform results separately from the core service result. All matching representations must remain accepted by the core service. On both pinned native baselines the raw platform comparator rejects matching wrappers because it reads their plain material delegate; the core must preserve the cached metadata comparison contract. Deliberately observed raw platform `ClassCastException` results are recorded only as representation diagnostics; an exception from the core comparison fails the harness.

## Loaded source and evidence bindings

Every boot records its random run token, seed/verify phase, actual JVM PID, core source and version, addon version, native Minecraft/build string and Java version. A second process cannot reuse the first process's receipt. Shutdown readiness observes startup workers; it does not cancel tasks, suppress shutdown errors or claim a crash-recovery test.

The companion plugin records actual code-source paths, JAR sizes and hashes, and class-resource hashes for core `Slimefun`, `DirtyChestMenu`, `ItemStackService`, `ItemStackWrapper`, Supreme `SafeTechGenerator` and both probe entry points. After shutdown the runner rehashes the files actually loaded and extracts each class from its observed JAR. Direct loads must match the exact supplied bytes. Remapped loads must be under Paper's remap directory and match its original-SHA-to-filename index plus a valid mappings hash. Input and remapped hashes remain distinct in the manifest.

The evidence directory retains probe sources and compiled JARs, runner and shared helper source, actual critical class bytes, per-boot remap indices and the final manifest. The native plugin directories retain original serialized captures, pass/fail markers and per-boot binding/shutdown receipts. CI uploads those directories, original and remapped plugin JARs, compiler/bootstrap logs, console output and native server logs even when verification fails.

The Python decoder compares complete typed NBT while allowing compound field ordering to differ after native serialization. It does not flatten string and numeric PDC types or discard components; only item count is separated when checking metadata conservation. Bounds, duplicate fields, truncation and trailing bytes are checked. Captured byte hashes remain available independently of decoded comparisons.

All unexpected server/plugin ERROR or SEVERE lines and known linkage, scheduler or storage failures are rejected. A narrowly identified external authentication public-key DNS failure at `api.minecraftservices.com/publickeys` is separately counted in `log_health`, because the fixture uses an offline local server and exercises no authentication path. A different authentication error is rejected. The expected original producer assertion is accepted only in baseline mode.

## Running locally

Use a new, nonexistent directory beneath an existing disposable parent for every run. The runner refuses to overwrite an existing fixture. Obtain the exact official inputs from the release URLs and pinned Paper object URLs in the workflow; the shared `runtime_download.sh` sets the required identifiable User-Agent. Do not substitute a newer runtime or rebuild the official addon.

Create candidate metadata from the exact built core JAR:

```json
{
  "schema": 1,
  "source_commit": "<full 40-character source commit>",
  "core_version": "<embedded git.build.version>",
  "core_sha256": "<SHA-256 of this exact core JAR>"
}
```

For the minimum runtime, use the following arguments (replace paths and source with the actual inputs):

```sh
python3 scripts/runtime/supreme_producer/run_probe.py \
  --mode baseline --core /inputs/core-v83.jar \
  --expected-source 07999236e2a66a55fb4fb510c869afc3f19194b4 \
  --addon /inputs/supreme-1.0.22.jar --server-jar /inputs/paper-1.21.11-132.jar \
  --java-home /jdks/java25 --runtime-java-home /jdks/java21 \
  --runtime paper-1.21.11-132 --work-dir /fixtures/supreme-baseline \
  --allow-disposable-writes

python3 scripts/runtime/supreme_producer/run_probe.py \
  --core /inputs/candidate.jar --core-metadata /inputs/metadata.json \
  --expected-source <full-source-commit> \
  --addon /inputs/supreme-1.0.22.jar --server-jar /inputs/paper-1.21.11-132.jar \
  --java-home /jdks/java25 --runtime-java-home /jdks/java21 \
  --server-cache /fixtures/supreme-baseline/cache \
  --runtime paper-1.21.11-132 --work-dir /fixtures/supreme-candidate \
  --allow-disposable-writes
```

Repeat using `paper-26.3-273`, its pinned server JAR and Java 25 for the runtime. The optional cache only supplies Mojang's underlying server bytes after checking Paper's embedded download-context hash. It does not substitute plugin or patched-server inputs.

Run rejection controls separately:

```sh
python3 -m unittest scripts.test_supreme_producer_probe -v
python3 -O -m unittest scripts.test_supreme_producer_probe -v
```

These synthetic tests validate evidence rejection; they are not native execution evidence. Native results belong to the exact core source/hash and runtime recorded in each manifest. Do not reuse a result for a later rebuilt or integrated core.

## Scope boundaries

This is controlled actual Supreme Tech Generator CARBONADO production plus physical metadata guards and normal restart. The distinct stack is synthetic, even though the unchanged upstream probe names its display `"Historical fixture"`. It is not authentic AlbionMC stock. A fresh registered reference is not a connected-client cheat menu action. This harness does not establish other Supreme generators, full Cargo routes, recipe matching, virtual storage semantics, crash recovery, Purpur, Folia or Leaf compatibility.

Core unit regressions separately cover the changed Cargo and machine input-fill call sites and preservation of explicit virtual MATCH/NO_MATCH behavior. Broader producer and authentic historical-item acceptance remain tracked in [core issue #581](https://github.com/wickidcow/Slimefun-Legacy/issues/581) and the existing-item compatibility workstream.
