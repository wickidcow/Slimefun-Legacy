# Reviewed WorldEdit runtime dependencies

This is disposable CI setup only, not a Minecraft server updater. It changes no
Slimefun Java source, addon selections, release version, server configuration or
player/world data. It remains separate from backpack completion PR #387.

## Why explicit pins

After the successful #385 PR matrix, post-merge full-stack run `38735334998`
failed before startup while downloading WorldEdit. Retrying the failed jobs
without altering the source did not resolve it. A bounded read-only audit
`38739886940` reproduced HTTP 404 at the official WorldEdit 7.4.6 CDN URL both
with automatic selection and an explicit `YFnqiUlL` request on 26.2 and 26.3.

Audit artifact `11976425317` was downloaded and independently verified:
`bb660409d1bc68750a6b909380f4e9b979afed14b257d87f9852c84fff94c67a`.
This is transport evidence, not a Slimefun gameplay failure or permission to
omit WorldEditSlimefun from the required addon roster.

## Reviewed selection

| Runtime | WorldEdit | Official version ID | SHA-256 |
| --- | --- | --- | --- |
| 1.21.11 / Java 21 | 7.4.2 | p8T2aZ8U | 0ee152b1be5dfb51500505e2bf5a8c9d66f09c7fa484bf9aea384d7e7b459b06 |
| 26.2 / Java 25 | 7.4.5 | F5ea2ov3 | e5696a6d064b9969437a8888be91b0941148a28e0c3736de1554a00254a5d142 |
| 26.3 / Java 25 | 7.4.6-beta-02 | J1eeOh6C | 166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289 |

The 1.21.11 identity/digest comes from the actually successful master #385
runtime artifact `11973288512`, independently downloaded with artifact SHA-256
`70a9fb5542b74cf01187c4f18970d880b3a4dacb646ba5e21fcbf904f23d23e6`.
It recorded WorldEdit 7.4.2 after rejecting newer Java-25 builds.

The 26.2 and 26.3 alternatives were explicitly inspected using the original
metadata/hash/JAR/bytecode verifier in audit `38740425854`, artifact
`11974997212`, independently downloaded with SHA-256
`9077e669f0547dbfa13362633b96d3ec316e1b7365ba304e89c89c71e0311079`.
Both selected artifacts downloaded and passed those checks. The audit's overall
failure records that its bounded three-alternative 1.21.11 search encountered
only Java-25 builds; it does not invalidate the individually verified 26.x
artifacts. The earlier successful 1.21.11 runtime supplied its appropriate pin.

## Policy

The command-line helper now selects these reviewed IDs by default. It still
requires official source identity, explicit upstream Minecraft/loader support,
allowed release channel, published size/SHA-512, safe JAR structure, plugin
identity and applicable Java bytecode. The independent SHA-256 pin is checked
before publishing staged files and again during CLI staged/log verification.
WorldEdit and WorldEditSlimefun must still actually enable on every boot.

This is explicit version selection, not automatic fallback after a failed
transport/hash/identity check. A failed pin remains a failed check. The 26.3
beta still requires `--allow-prerelease`; selecting it does not grant that flag.
Do not describe this as stable-only dependency coverage on 26.3.

The existing explicit `--version-id` override is retained for reviewed replay.
Selecting the configured ID still requires its SHA-256. A different explicit
ID retains the existing strict upstream metadata/hash/JAR policy rather than
silently substituting another version. The library `stage()` API keeps its
existing unpinned behavior unless a caller supplies an expected digest; this
lets the separate audit inspect upstream drift without changing runtime pins.

## Tests and gate

Eleven new offline policy tests pass locally, including all three CLI modes,
identity/digest mismatch, pre-publication rejection, explicit overrides,
no retry/fallback on transport failure and no implicit prerelease permission.
They use mocks for network/validated-artifact results and do not certify real
WorldEdit runtime operation. Existing dependency tests remain unchanged.
The exact helper baseline blob was independently reconstructed and verified as
`faf79abda0440084b390f0905e8ee6d5c5d49c49`; candidate blob is
`f975108db76c432c13574f979471faedecffafc2`.

Require the real four-platform full-stack gate, including all 45 addons,
restart evidence and existing conservation/receipt probes before merging this
CI-only change. Then revalidate other active candidates on the integrated
source. No original failed run is retroactively called green.

## Experimental 26.4 full-stack tests for v84

The Paper 26.4 Integrated Preflight workflow uses its PR baseline JAR and the addon archive
built for the same PR head and test merge. It checks the installed bytes before startup and
after each of two boots on Paper 26.4 build 64 and Purpur 26.4 build 2665. The existing
26.3 full-stack release checks keep their original inputs and required job set.

Both the numeric Doctor checks and the full-stack tests use the same
[launcher pins](../compatibility/resource-pack-doctor-runtimes.json). The
[numbered Purpur build](https://api.purpurmc.org/v2/purpur/26.4/2665) is experimental.
Its 58,579,921-byte launcher matches the published MD5. Its locally computed SHA-256 is
`73fc943a9bd8aaa5d9c5572310abccb06f4eef12a1e173d34be5d3bb4eeb1a77`.
The tests use the numbered download because the latest alias can point to a different build.

The Doctor numeric migration matrix also tests [Folia 26.3 build 31](https://fill.papermc.io/v3/projects/folia/versions/26.3/builds/31)
(stable) and [Leaf 26.3 build 39](https://dl.leafmc.one/v3/projects/leaf/versions/26.3/builds/39)
(alpha). Neither provider listed 26.4 on 2026-12-16. Keep these results scoped to their
exact versions. Folia requires the region-threaded fixture. Leaf creates its loader configuration
on first launch and exits. The probe checks the default configuration before starting it again
and verifies the resulting server and API JARs before loading any plugins.

The four-boot tests exercise numeric model migration, deferred frame repair, cargo filters
and repeat visits. The existing Paper and Purpur 1.21.11 checks on Java 21 remain the minimum
version checks. The 26.x probes use Java 25.

The 26.4 full-stack test uses [EngineHub build 7748](https://builds.enginehub.org/job/worldedit/30836)
from [WorldEdit revision 1eb4453](https://github.com/EngineHub/WorldEdit/commit/1eb44536c08f6a6aec23c46882bbf43bff2e025f).
The Bukkit descriptor reports `7.4.7-SNAPSHOT+7748-1eb4453`. The server must actually select
the `v26_4` Paperweight adapter and enable WorldEditSlimefun. A 26.3 adapter can load with
a warning and is insufficient for this test.

The snapshot is 8,028,890 bytes. Its SHA-256 is
`a7eed705e087756299b2b61a7ca3825f5f68133a4f5b6a90f51a582297e6b866`.
The SHA-256 and SHA-512 pins were calculated locally from matching TeamCity downloads.
EngineHub provided build and file metadata. The verifier checks the build, source revision,
size, both hashes, Java 25 class files, plugin identity and adapter class before starting.
If the snapshot expires, review a successor explicitly. Keep this dependency out of the addon archive.

For a disposable local run, set `SERVER_SOFTWARE` to `paper` or `purpur`,
`SERVER_MINECRAFT_VERSION=26.4` and `SFL_EXPERIMENTAL_26_4=true`. Run
`bash scripts/full_stack_runtime_smoke.sh CORE_JAR ADDON_ZIP NEW_WORK_DIRECTORY` with Java 25.
The experimental profile requires a new directory under an existing parent. Its results cover
startup, plugin enablement, Doctor status and clean restart. Player interactions, long-running
tick performance, other forks and release approval each need their own evidence.
