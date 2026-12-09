# Captured four-chunk POI recovery observation

This diagnostic asks whether ordinary owner-thread loading completes the four
affected chunks from the retained #695 failure, persists the expected POIs, and
preserves those observations across one clean restart. It operates on a verified
copy of the failed CI runtime. It does not implement a repair or change production
Slimefun code.

## Fixed evidence and scope

| Input | Required identity |
| --- | --- |
| Original source head | `ddfe07fda0ebe1d196d9db96ae1b490186c0f51b` |
| Executed PR merge | `3ceaedda59ee4b1fba689426b4b19fa6ebb11b60` |
| Original full-stack run | `48341311806`, attempt `1` |
| Original failing job | `148464844922`, Paper 26.3 build 273 |
| Retained artifact | `16307281549`, `native-r135-failure-48341311806-1` |
| Original ZIP size | `360949806` bytes |
| Original ZIP SHA-256 | `39f2ba48a287f114f936b3cf1ba54ec4eb11e19f9bab681dd4308dfc06c577c6` |
| Captured runtime JDK | Temurin `25.0.5.1+2-LTS`, Linux x64 |

The workflow checks the artifact's run, source branch, source SHA, repository IDs,
size, digest, name, and unexpired state before downloading its raw ZIP. It verifies
the downloaded bytes before extraction. Preparation independently verifies the
archive, retained inventory, original runtime files, and exact `JAVA_HOME`
`bin/java`, `lib/modules`, and `release` hashes. A changed or unavailable artifact
or JDK is a refusal; there is no alternate download or runtime fallback.

The runtime remains the captured source and 45-addon roster. The diagnostic's own
commit is recorded separately from that captured source. Preparation quarantines
the original R135 test helper and installs the observational helper, and records
the loopback binding and free port used for the isolated copy.

## Invocation and execution limits

The workflow runs only on pushes to
`diagnostics/poi695-captured-recovery-ddfe-retention` in
`wickidcow/Slimefun-Legacy`. It has one job with a 25-minute limit,
read-only repository/Actions permissions, and
`cancel-in-progress: false`. There is no PR, default-branch, schedule,
`workflow_run`, or manual-dispatch trigger. The GitHub read token is supplied only
to the artifact download step.

The runner entry point is:

```sh
python3 scripts/diagnostics/poi695/copied_recovery/run_copied_recovery.py \
  --artifact /absolute/path/to/original-artifact.zip \
  --work /absolute/path/to/a-new-work-directory
```

`--work` must not already exist and must be outside the repository. CI uses
`RUNNER_TEMP/poi695-copied-recovery`; the original ZIP is stored beside it, outside
the work directory. `JAVA_HOME` must identify the exact captured JDK. This command
starts a disposable server; syntax and preparation checks alone do not execute
the native observation.

At most two normal boots are permitted. After startup, a single local-console
command verifies owner-thread execution, loads exactly the four fixed chunks to
FULL through the ordinary server API, and checks each original block state and
registered POI type. A clean stop and a strict completed-log check are required
before the stopped-world reader verifies the saved block and POI entries. Only
a complete first-phase pass permits the same copied runtime to restart and repeat
those checks. The first failure stops the sequence. No POI edits, seed resets,
generation substitutions, error waivers, or automatic native retries are allowed.

## First hosted observation and retention follow-up

[Run 48365196869](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/48365196869)
at diagnostic commit `cfbcbe7bc3df766e56f09e4a1c8444c22758b7ff` completed both native
phases and both stopped-disk observations with PASS. Both server processes exited
normally with code 0. The overall run remained FAIL because collection refused
with `Cannot inspect an owner process; collection refused`. That message did not
identify the process, so its relationship to the test runtime is unresolved.
[Artifact 16315505211](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/48365196869/artifacts/16315505211)
preserves 43 reports, logs, and supporting files, but contains no saved region
files or completed stopped-runtime delta.

The retention follow-up records the actual child process group and session at
launch and verifies their absence before collection. Ambiguous process identity
or liveness still refuses collection. It starts from a fresh copy of original
artifact `16307281549`, with the same native Java, completed-log, and saved-world
checks. The first run and its evidence remain unchanged. The follow-up must retain
the changed region bytes for independent inspection; the first run's passes do
not establish that retention has succeeded.

## Evidence and interpretation

The workflow always attempts to upload its download provenance and the runner's
bounded `evidence/` tree, final `result.json`, preparation and baseline receipts,
and `stopped-runtime-delta.zip` with its receipt. The delta contains only changed
or new files and a removal inventory relative to the verified capture, and is
collected only after the runtime has stopped. Any `preparation-failure.json`
receipt is included. The original ZIP and complete runtime directory are excluded
from upload.

The original Paper 26.3 completed-log failure remains a failure. A successful
observation would establish only the recorded four-position result and its
persisted restart behavior on this exact copy. It would not establish the cause
of #695, recovery safety for arbitrary worlds, upstream or addon responsibility,
or release readiness. The earlier local attempt failed before the verification
command because of name resolution and shutdown errors; it produced no native
recovery observation and did not restart.
