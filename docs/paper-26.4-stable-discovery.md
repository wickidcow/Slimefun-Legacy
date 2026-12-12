# Check for a stable Paper 26.4 build

Save the current [Paper 26.4 build list](https://fill.papermc.io/v3/projects/paper/versions/26.4/builds) as `builds.json` and the [Paper API Maven metadata](https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/maven-metadata.xml) as `maven.xml`. From the repository root, run this offline comparison with Python 3.11 or newer.

```sh
python3 -B scripts/discover_paper_26_4_stable.py --builds builds.json --maven maven.xml
```

| Result | Exit | Action |
| --- | ---: | --- |
| NO_STABLE_BUILD | 2 | Neither snapshot lists a stable 26.4 build. Keep experimental checks separate. |
| AWAITING_MATCH | 2 | The highest stable build numbers disagree or one source is missing its stable entry. Refresh both snapshots later. |
| METADATA_MATCH | 0 | Inspect the proposed build and exact API coordinate. Download the listed launcher from Paper and repeat the command with `--launcher paper.jar`. |
| LAUNCHER_MATCH | 0 | The local launcher matches the selected size and SHA-256 and passed ZIP and embedded Minecraft version checks. |
| Invalid input | 1 | Check the input source, metadata or launcher. Do not substitute an earlier build. |

Use trusted, fresh snapshots. The script records their digests but cannot establish their origin or freshness. It downloads nothing, never executes the launcher and writes no pins. A successful comparison identifies inputs for review only. The Minecraft stable flag alone cannot establish the Paper release channel.

Keep the [experimental preflight](paper-26.4-integrated-rc2.md) and its historical pins intact. A stable support claim still requires a separately reviewed stable pin, a compile against the matching API, two clean starts of the same baseline plugin with Doctor checks, and exact-source addon, storage and client validation. Other server forks need their own evidence.
