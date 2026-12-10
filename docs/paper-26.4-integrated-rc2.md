# Paper 26.4 integrated preflight

The [integrated workflow](../.github/workflows/paper-26.4-integrated-rc2.yml) builds the core JAR once against the supported baseline API and records its SHA-256. For each target it separately compiles the version-recognition test against the target API and boots the same baseline JAR twice in a fresh world. Both boots must record ordered Doctor and shutdown receipts. The second boot must confirm a clean previous shutdown.

## Minecraft 26.4 with experimental Paper build 58

The [build 58 pin](../compatibility/paper-26.4-final-build58.json) requires the following inputs.

| Input | Reviewed value |
| --- | --- |
| Paper channel | ALPHA |
| API | `26.4.build.58-alpha` |
| Launcher | `paper-26.4-58.jar`, 55,541,254 bytes |
| SHA-256 | `395dd5752a5f327f63ad8581fe16ba7145395342a226dccaa4c1a6c8206aab26` |

The workflow verifies the exact Fill record, published Maven coordinate, launcher size, checksum, ZIP integrity and embedded Minecraft version before compilation and startup. The `paper264-final-build58-evidence` artifact keeps the metadata, source commit, core checksum, API build log and native receipts together. [Build 53](../compatibility/paper-26.4-final-build53.json) remains available for historical checks and cannot substitute for build 58.

[Run 48539325116](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/48539325116) supplied the reviewed build 58 inputs and tested the earlier combined core at `360c4b08`. Each new source revision needs its own preflight. The launcher’s stable flag describes the Minecraft release. Paper build 58 remains experimental.

## Release candidate coverage

The [RC2 launcher](../compatibility/paper-26.4-integrated-rc2.json) stays pinned to build 48 from the earlier #742 diagnostic. Its compile check selects a published API from the RC2 family only. The workflow retains separate RC2 results. The [RC1 pin](../compatibility/paper-26.4-experimental-runtime.json) is used only for historical tests.

These checks cover the core in disposable worlds. They leave stable support and release gates unchanged. Addon compatibility, connected clients and upgrades of existing worlds require separate evidence.
