# Native Networks–Fluffy conservation probe

This test-only helper runs in the disposable Paper 26.3 full-stack fixture after
the existing two startup/shutdown cycles have passed. Its registered machine and
storage operations, pinned addon identities, command, polling, shutdown timing
and completed-log failure guard are unchanged by failure-evidence retention.

## Passive Paper POI/chunk lifecycle observations (issue #695)

The helper registers **MONITOR-only** listeners for `ChunkLoadEvent` and
`ChunkPopulateEvent`, and records events **only within 16 chunks of the existing
synchronous request at chunk 256,256**. It retains at most 256 event/action lines,
with independent total/generated/populated/action counters and explicit
truncation. Events include monotonic elapsed milliseconds, exact chunk/world
identity, generation flag, executing thread and primary-thread status. The
command records the disposable world's UUID and seed, then records the existing
single `getChunkAt` request and plugin-ticket addition. It initiates no additional
chunk loads, tickets or asynchronous tasks.

After the command (before `stop`), the helper writes
`plugins/R135FluffyNetworksProbe/chunk-observations.txt`. During existing plugin
disable it logs the original ticket removal result and the final bounded
counters, without writing another world-data snapshot. The stopped-runtime
failure archive retains both the file and complete console, with raw hashes.
A trace file is **not** proof that the Paper POI code executed, and the
observation listeners cannot identify who initiated unrelated generation.
An incomplete command or a callback after disable may leave no corresponding
trace line. The underlying native PASS/FAIL, completed-log guard, world
generation, command and stop sequence are unchanged. A previous genuine failure
cannot be relabelled successful from a later clean trace.

## Retaining a failed stopped runtime

The full-stack workflow passes `--retain-failure-evidence` to this probe. If the
native run fails, the runner records the failure and captures the stopped runtime
before the temporary Curios configuration is restored. A successful native run
does not create this archive. Preparation failures before the native execution
wrapper, the earlier startup smoke and the later Black Market probe are outside
this retention hook.

The collector is restricted to the checked-out repository's
`build/full-stack-26.3` directory. Once a child process has been created, the
collector requires it to have terminated and its output file to be closed. A
failure before process creation is identified separately. If shutdown cannot
establish those conditions, retention is incomplete; it does not claim a stable
world image or read a moving world as though it were stopped.

The native result and retention status are separate. A quantity PASS and exit
zero followed by a shutdown exception still produces a native FAIL. A successful
archive is classified as captured failure evidence, never as a successful native
test. Collection, restoration-metadata or receipt-write errors cannot replace the
original native exception or make the failed workflow pass.

### Captured contents

The archive retains the regular files and directory inventory from the complete
bounded runtime, including:

- All generated worlds, dimension data, region/POI/entity files, `level.dat` and
  world-generation settings. Paper 26.3 can store its seed in
  `dimensions/minecraft/overworld/data/minecraft/world_gen_settings.dat`.
- Synthetic plugin databases and their sidecars, configurations and complete
  logs. The collector does not reopen, repair, vacuum or checkpoint databases.
- Installed core/addon/helper JARs, helper classes, patched runtime, libraries,
  remapped plugins and remap metadata, including files in hidden directories.
- The frozen failure context, known harness/source inputs, exact addon bundle
  and JDK provenance. It does not dump environment variables or collect other
  workspace directories.

Saved world files are retained as opaque bytes. Missing or malformed NBT must not
discard the rest of a failed world; seed interpretation is a separate review
step. Installed and remapped binary hashes are provenance of retained files.
They are not an attestation of the exact classes loaded by the failed JVM.

The startup smoke leaves two control FIFOs, `first.stdin` and `second.stdin`.
They are inventoried as non-content entries and are never opened for reading or
recreated as data files. Symlinks, hardlinks, unexpected special files, changed
files, an existing output directory or exceeded collection limits prevent a
complete capture. No outside file is followed to fill a missing runtime entry.

The caller-supplied JDK home may be a tool-cache directory alias. For JDK
provenance only, the collector records the supplied path and its strict resolved
directory, checks that target and directory identity before and after reading,
and hashes `bin/java`, `lib/modules` and `release` through the resolved directory.
Those files and their subdirectories still cannot be symlinks or hardlinks.
This does not relax the runtime, source, bundle or output path checks.

### Configuration and immutable archive identity

The archive contains the active `plugins/Slimefun/configSFLAddons.yml` observed
after the failed JVM stopped, while the opt-in context is still active. Original
pre-opt-in bytes are retained separately. After the context exits, a separate
restoration record identifies the observed restored bytes and their equality
with the original. It does not replace the active configuration in the archive.

The frozen tar inventory hashes the bytes actually archived. The external
manifest records the completed archive digest and can receive restoration
metadata without rewriting the tar or its inventory. The final native result
also reports the archive outcome; it is not used as a circular input to its own
archive hash.

Outputs are created outside the scanned runtime in
`build/full-stack-26.3-failure-evidence`. Existing outputs cannot satisfy a later
attempt. CI uploads this directory under a separate run-and-attempt-specific
artifact, including when the native step failed, and keeps the existing runtime
log artifacts. The workflow's failure and release gates remain unchanged.

## Focused offline checks

```bash
python3 -m unittest discover -s scripts -p 'test_native_storage_probe_contracts.py' -v
python3 -m unittest discover -s scripts -p 'test_failed_runtime_retention.py' -v
python3 -O -m unittest discover -s scripts -p 'test_failed_runtime_retention.py' -v
```

The tests cover the retained post-PASS POI error excerpt, completed log/process
ordering, active and restored configuration, secondary retention failures,
archive content/digests and filesystem rejection cases. Synthetic filesystem
and subprocess controls are retention tests; they are not a reproduction of the
Paper shutdown defect or native gameplay acceptance.

## Issue #695 remains separate

This change addresses the missing-world evidence in the observed failure. It
does not change Paper, world generation, the native helper's gameplay, the seed,
chunk requests, plugin tickets, shutdown timing or the error classifier. It
does not fix or close issue #695, and a later clean runtime cannot erase an
earlier recorded failure.
