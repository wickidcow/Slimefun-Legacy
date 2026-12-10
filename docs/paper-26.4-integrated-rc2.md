# Paper 26.4 integrated preflight

The [integrated workflow](../.github/workflows/paper-26.4-integrated-rc2.yml) builds the core JAR once against the supported baseline API and records its SHA-256. For each target it separately compiles the version-recognition test against the target API and boots the same baseline JAR twice in a fresh world. Both boots must record ordered Doctor and shutdown receipts. The second boot must confirm a clean previous shutdown.

## Minecraft 26.4 with experimental Paper build 59

The [build 59 pin](../compatibility/paper-26.4-final-build59.json) uses the launcher listed by [Paper Fill](https://fill.papermc.io/v3/projects/paper/versions/26.4/builds) and its matching [Paper API](https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/maven-metadata.xml).

| Input | Reviewed value |
| --- | --- |
| Paper channel | ALPHA |
| API | `26.4.build.59-alpha` |
| Launcher | `paper-26.4-59.jar`, 55,657,302 bytes |
| SHA-256 | `5bfc8a94971ab7d3497cf60921dfec146f990286e77dda7361dcdd9a5c122401` |

The workflow verifies the exact Fill record, published Maven coordinate, launcher size, checksum, ZIP integrity and embedded Minecraft version before compilation and startup. The `paper264-final-build59-evidence` artifact collects the metadata, source commit, core checksum, API build log and native receipts. The launcher's stable flag describes the Minecraft release. Paper build 59 remains experimental and requires its own two-boot preflight for each core revision.

## Historical builds

[Run 48539325116](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/48539325116) tested [build 58](../compatibility/paper-26.4-final-build58.json) with the earlier combined core at `360c4b08`. The build 58 and [build 53](../compatibility/paper-26.4-final-build53.json) pins remain available for regression checks. Neither qualifies build 59.

## Release candidate coverage

The [RC2 launcher](../compatibility/paper-26.4-integrated-rc2.json) stays pinned to build 48 from the earlier #742 diagnostic. Its compile check selects a published API from the RC2 family only. The workflow retains separate RC2 results. The [RC1 pin](../compatibility/paper-26.4-experimental-runtime.json) is used only for historical tests.

These checks cover the core in disposable worlds. They leave stable support and release gates unchanged. Addon compatibility, connected clients and upgrades of existing worlds require separate evidence.
