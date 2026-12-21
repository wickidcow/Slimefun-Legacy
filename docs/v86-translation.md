# Translation for the 4.1.86 release

The intended release asset is SlimefunLegacyTranslation-1.0.0.jar, installed separately. Keep it outside the general addon archive while inventory projection targets native Paper 26.3, 26.4 and 26.4.1. Never overwrite existing server catalogs. No conversion or inventory migration is part of installation or removal.

## Build the candidate

Use a clean checkout of wickidcow/SFL_SlimefunTranslation at the revision in scripts/v86-translation.json. With JDK 25 and absolute paths for PAPER_JAR (patched Paper 26.3), PAPER_LIBS (its libraries directory) and LEGACY_JAR, run from the Legacy repository

```bash
python3 scripts/stage_v86_translation.py --preview /path/to/SFL_SlimefunTranslation build/translation-preview
(cd build/translation-preview && sha256sum -c SHA256SUMS.txt)
```

The script copies only pinned files to an isolated directory. The old root Gradle addon and test plugins are excluded. The pinned source builds the final 1.0.0 filename. Preview accepts 4.1.85 as a baseline and 4.1.86 for qualification. Never distribute preview output, even though it has the final filename.

## Before attaching the asset

- Run the connected tests in legacy/wire against the exact 4.1.86 release candidate, with Translation installed, removed and restored. Verify counts, normalized item bytes, crafting, dragging, creative transitions, language changes, backpacks, automatic Cargo, Quantum and QuickShop including actual economy settlement.
- Resolve or isolate historical Quantum template incompatibilities without rewriting stock. Check English coverage against the release addon set, supported client paths and multiplayer load with matched controls. Record results and any unsupported platforms.
- Once qualified, update the Translation version and build filename and pin its reviewed source revision and file digests. Keep the three artifact digests in a separate qualification receipt. The core jar embeds its source commit, so committing its digest beside the build inputs would change the commit and invalidate that digest. Never rename a development jar into a final jar.
- Set `LEGACY_JAR` and `SOURCE_COMMIT` to the tested 4.1.86 core and exact 40-character Legacy commit. Run the same command without `--preview` into a new directory and supply both `--addon-bundle /path/to/tested-addon-archive.zip` and `--approval-file /path/to/qualification.json`. Staging checks the receipt, core and archive as inputs and keeps Translation separate. Include the separate verified jar and its checksum line in the 4.1.86 assets and release notes. Preserve the other addon checksums. Verify the downloaded jar matches. The script does not publish or deploy.

The source lock deliberately remains independent of the qualification receipt. Final staging fails closed without the external receipt. The receipt uses schema 1 and contains `version`, `translation_repository`, `translation_revision`, `core_source_commit`, `approved_jar_sha256`, `approved_core_sha256` and `approved_bundle_sha256`. All commits and digests must be lowercase full-length hexadecimal values. Keep the receipt with the exact candidate evidence. Do not commit it back into the source commit it approves.

## Evidence for the development pin

Paper 26.3 build 273 with Legacy 4.1.85 and an incomplete addon set. The first startup message counted 8,346 items. The later Legacy registry and Translation catalog both counted 10,003, with zero skipped. The source had 84 fields containing Chinese text. The effective English catalog passed the script check with five deliberately blank GUI labels preserved. All 78 changed item IDs compiled into inventory rules. Comparing the two catalogs showed equal ID sets and lore lengths, with energy values preserved. This is a catalog check, not visual proof for every item.

The fixture lacked some dependencies including Kotlin libraries and WorldEdit. InfinityExpansion2 and FastMachines were unavailable, among other load failures. Repeat with the exact release bundle. Repeat connected tests on the release jars.

Two clean builds with Temurin 25.0.5.1+2 gave the same development SHA-256, `8c41ff5b5e15032dd6155e93d0ceaf10c38e3af5c17ed5408ad7afe35081c8ef`. A modified build script failed source verification and final staging was rejected.

The pinned preview binary was then installed on the isolated Legacy 4.1.85 fixtures. All 20 inventory checks passed with a connected protocol client, including saved and fresh stack merging, both drag modes and creative transitions. Over 81 measured inventory ticks the maximum was 7.39 ms. All four language changes passed while viewing 768 items and the automatic Cargo fixture retained all 3,216 items. Backpack, Cargo barrel, Quantum and QuickShop restart checks passed with Networks 1.0.72 and QuickShop-Hikari 6.3.0.5. Of 132 storage ticks the p95 was 10.52 ms and one tick reached 81.79 ms. These are single-client observations. They cannot establish attribution or production TPS.

## Follow-up verification on the same preview

The [historical Quantum test](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/d35c4bd9ecd6c97206e7e160e05494536f93f709/legacy/wire/STORAGE.md) used paired candidate builds from [Legacy #799](https://github.com/wickidcow/Slimefun-Legacy/pull/799) and [Networks #170](https://github.com/wickidcow/SF_NetworksExp/pull/170). Only the separate Doctor operation on the empty server changed the selected cached display on a disposable copy, with Translation absent. After that operation, the connected readback suite passed with Translation installed, removed and restored. Every saved Quantum slot matched across those restarts. Untreated old items can still have different lore. Do not advertise automatic correction or ship the PR builds as release artifacts.

The [eight-client fixture](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/d35c4bd9ecd6c97206e7e160e05494536f93f709/legacy/wire/README.md) checks per-player isolation, inventory conservation and competing pickups on Paper 26.3. This supplements the single-client evidence. Repeat on the supported client and server matrix with the release addon set, Vault settlement and sustained representative load before approving the release hash.

## Full r163 bundle on Paper 26.3

The [complete catalog regression](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/ee7a795233fb8e1d035da233bc207746804e2e9b/legacy/test/BUNDLE.md) supersedes the partial addon-coverage result above. It used the same preview binary, the Legacy PR 799 build from ab94258f691f and all 45 r163 addon jars, including the bundled Networks 1.0.72. The separate Quantum repair build was excluded. All hashes matched and every addon enabled and disabled once. The native survival renderer checked 10,888 templates, including codec round trips for the 80 English corrections. No items were skipped. This covers the registered templates on Paper 26.3 build 273. Repeat with the final release binaries. Client compatibility, economy settlement and sustained server load still need independent checks.

## Native protocol, QuickShop and sustained refresh preview

The [December 20 development results](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/c37921d4db4b4eab289af9ecdfcb541da883d4a9/legacy/wire/QUALIFICATION.md) cover the pinned preview. The same binary passed native Paper 26.4 build 71 and 26.4.1 build 81 inventory checks across removal and restoration. QuickShop-Hikari 6.3.0.5 on Paper 26.3 rejected unfunded purchases and settled both directions through Vault with a disposable in-memory economy on all three boots. No live accounts were used.

On Paper 26.3, eight clients checked 1,555,200 displayed stacks per run. Three ticks exceeded 50 ms with the new build and five without Translation. Treat this as one paired three-minute sample. The short shop runs also had slow ticks in both configurations. Repeat on the exact 4.1.86 core and addon bundle, including the storage regressions, and qualify real clients, protocol bridges and representative economy and load conditions before approval.

Preview staging reproduced SHA-256 `5b5a2bd79aeba8603433db3e756e69cbda2e5e0513f0f745b5c0e6856e640c6c`. Final staging refused the development build as intended.

## Tagged-template preview, December 21, 2026

The [tagged-template revision](https://github.com/wickidcow/SFL_SlimefunTranslation/commit/21f4a01b68b73bb27cf987f19aba4ced2c05e7fa) covers tagged stacks with native item names. Paper 26.4.1 build 81 with the PR 799 core and r163 registered 10,923 templates. The [full catalog audit](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/21f4a01b68b73bb27cf987f19aba4ced2c05e7fa/legacy/test/BUNDLE.md) verified unique overrides for all 10,913 tagged items, including 1,738 without a custom name. Ten untagged vanilla recipe outputs remain lookup-only to protect ordinary items. The default English run rendered 80 corrections. Template bytes were preserved in both runs.

The [connected and load checks](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/21f4a01b68b73bb27cf987f19aba4ced2c05e7fa/legacy/wire/QUALIFICATION.md) passed installation, removal and restoration on 26.4.1 for crafting, drags, mode changes, storage and isolated Vault settlement. With 45 addons and eight clients the p99 tick duration was 13.23 ms enabled and 10.53 ms removed. Two ticks exceeded 50 ms enabled and one removed. Keep the earlier limitations and release gates. This build still needs the exact release core and bundle, supported client paths, and representative environment testing.

The staging preview reproduced SHA-256 `696468f67d599f649b3a5cfd7e63af7be333a9fcf07f9a8532c08ed33abdd5a1`. The publication gate remains closed.

## Bridged clients and automatic Cargo, December 21, 2026

The [new wire harness](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/3c03cb472faa07067736e937a2475f50e70e954a/legacy/wire/BRIDGE.md) leaves the production inputs unchanged. The pinned preview still builds to SHA-256 `696468f67d599f649b3a5cfd7e63af7be333a9fcf07f9a8532c08ed33abdd5a1`. ViaVersion 5.13.2 independently identified Java protocols 778 and 779 connecting to Paper 26.3 build 273. Each passed all 57 connected inventory checks across installation, removal and restoration. The native 26.4 regression also passed. These tests use protocol clients and do not cover a graphical client or Geyser.

On native Paper 26.4.1 build 81 with Networks 1.0.72, [automatic Cargo](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/3c03cb472faa07067736e937a2475f50e70e954a/legacy/wire/QUALIFICATION.md) delivered 3,216 items across a chunk boundary. Two restarts preserved all counts and normalized metadata. Both enabled boots passed the four live locale changes. One transfer tick exceeded 50 ms. These tests used the PR 799 core reporting 4.1.85. Repeat on the final pair before approval.

The staging script now checks the exact tested core and addon archive in addition to the Translation binary for final output. Run `python3 -m unittest scripts.test_stage_v86_translation` for the input checks. Preview requires no approval digests. Do not use preview output as a release asset.

## Geyser inventory replay, December 21, 2026

The [replay test and timings](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/261953b418b6d6fc538f3ee09e3763cdfa2ae9d9/legacy/bedrock/README.md) use the published 4.1.85 core and Paper 26.3 build 273. The development jar still has SHA-256 `696468f67d599f649b3a5cfd7e63af7be333a9fcf07f9a8532c08ed33abdd5a1`. All 57 connected checks passed on installation, removal and restoration. Two more removal and restoration pairs passed the same 20 checks per restart. Both enabled captures from the first sequence passed Geyser item conversion and stack comparisons on five Bedrock protocols with default and Legacy item mappings. Matching views stacked. Geyser distinguishes original and translated copies, so a stale refresh can block a client merge. Keep live Bedrock inventory testing on the release checklist.

The initial restored run included a 628 ms tick. A repeat with Serial GC recorded a 599 ms JVM pause during the interaction window. G1 produced no ticks above 50 ms in either short resume sample. These results leave final load qualification open. Require graphical client checks, live Bedrock transactions, and the exact core and bundle tests before approving any release digests. The replay harness stays outside the optional jar.

## English catalog and connected request checks, December 21, 2026

The pinned [development preview](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/6b4e4db3255040c00a6637eaf5744b634850d151/legacy/wire/QUALIFICATION.md#corrected-supreme-english-preview-december-21-2026) builds to SHA-256 `95d73c7065c18b0e2234a55623150250ee5cd73b5d3d0b27baebc92a1164b866`. It corrected 13 names and seven lore lines on 16 Supreme items. The [45-addon audit](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/6b4e4db3255040c00a6637eaf5744b634850d151/legacy/test/BUNDLE.md#supreme-english-corrections-december-21-2026) preserved all 10,923 templates. Synthetic overrides rendered on all 10,913 tagged items. Ten vanilla recipes have no reliable packet ID and remain lookup-only.

The [master build](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/50735397501) still reports 4.1.85. The preview passed three native sequences, [both ViaVersion paths](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/6b4e4db3255040c00a6637eaf5744b634850d151/legacy/wire/BRIDGE.md) and [75 scripted Geyser requests](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/6b4e4db3255040c00a6637eaf5744b634850d151/legacy/bedrock/README.md) against that core. Backpack, automatic Cargo, Quantum and QuickShop tests passed, including settlement with an isolated Vault ledger. The [Quantum control](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/6b4e4db3255040c00a6637eaf5744b634850d151/legacy/wire/STORAGE.md#matching-fresh-and-restarted-quantum-controls-december-21-2026) reproduced the initial display-count change without Translation. Stored data matched at each equivalent stage.

Eight connected clients sustained approximately 20 TPS over three minutes per boot. The longest tick was 214.36 ms installed and 165.90 ms removed. Do not create a qualification receipt from this preview. Recheck the final core and addon archive, long-duration load, persistent economy, graphical clients and live Bedrock interactions before distribution. Do not attach this preview or any probes to a release.

## Verification before and after release, December 21, 2026

The [persistent QuickShop check](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/2726c1eae41a76cbbafe7c0bd0528ade2ef50060/legacy/wire/ECONOMY.md) passed on the master 4.1.85 baseline with Vault and EssentialsX. The connected buyer's paid items, listing, stock and balances survived restarts across Translation removal and restoration. The shop reported fallback display logic. Verify visuals and repeat the [longer paired load test](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/2726c1eae41a76cbbafe7c0bd0528ade2ef50060/legacy/wire/QUALIFICATION.md#persistent-economy-and-longer-load-control-december-21-2026) on the exact final builds. These test-only changes leave the pinned runtime inputs and development jar unchanged.

The [reversed load comparison](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/bbb021e8fdbe2b430f29a4a7195eb280f308884b/legacy/wire/QUALIFICATION.md#reversed-load-order-and-tick-profiling-december-21-2026) used the same development jar on two copies of a stopped Paper 26.4.1 server with all 45 addons. Both ten-minute windows passed the item checks and averaged about 20 TPS. The installed copy recorded ten ticks above 50 ms and the control recorded one. The profiling run does not qualify the preview for release.

The [separate client JVM comparison](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/1347bb9ccd0a177d846734af4d217909727e5298/legacy/wire/QUALIFICATION.md#separate-client-jvm-december-21-2026) placed the eight clients on separate logical CPUs from the backend. All 45 addon hashes and both sets of 96,000 snapshots passed. On the 4.1.85 baseline, installed p99 was 9.09 ms versus 10.07 ms without Translation. The installed backend had two ticks over 50 ms, both early in the measurement and overlapping GC, versus none without it. Keep the outliers in the report. Repeat on the exact release builds and check physical client behavior before approval. The current pin changes test tools and evidence only.

The [headless Java client replay](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/30eb8541053689c109f55fa9f5aab24c6e3e32a4/legacy/client/README.md) passed on 26.3, 26.4 and 26.4.1 with the unchanged development jar and 4.1.85 baseline. Across 78 full inventory packets the vanilla clients checked 228 tooltips, slot and cursor merges, and 24 creative echoes. A deliberate mix of original and translated stacks failed to merge on all three clients. Every captured same-view merge passed. Keep creative transitions and consistent slot and cursor refreshes in the release checks. These results cover vanilla client code offline. Graphical rendering, real input timing and live Bedrock behavior remain unverified.

The [open chest test](https://github.com/wickidcow/SFL_SlimefunTranslation/blob/f3fa32c9e71eb23b1537939db1e7960acdc745cf/legacy/wire/QUALIFICATION.md#open-chest-and-occupied-cursor-december-21-2026) passed all 45 checkpoints on native Paper 26.3, 26.4 and 26.4.1 with Translation installed, removed and restored. The offhand, cursor, chest and player slots stayed consistent through language changes and creative transitions. All nine merges preserved counts and normalized server bytes. A disposable client that intentionally ignored the offhand refresh failed at the first language switch. This revision changes only test code and evidence. The runtime and the 4.1.85 baseline remain unchanged.

The final artifact-identity commit [`a81b93eedce844ada1c8e7902ce4fd7bfe09678b`](https://github.com/wickidcow/SFL_SlimefunTranslation/commit/a81b93eedce844ada1c8e7902ce4fd7bfe09678b) changes the descriptor, build filename and test instructions from 1.0.0-dev to 1.0.0. The four runtime Java sources are byte-for-byte unchanged. Two isolated builds against Paper 26.3 build 273 and the published Legacy 4.1.85 jar produced identical `SlimefunLegacyTranslation-1.0.0.jar` bytes with SHA-256 `8fdda9e8ca073228326478075e37ae8222cd5778349ba45fa9bba31c060cf25a`. Pinned preview staging reproduced the same jar and checksum. This is a release candidate, not an approval receipt. Repeat the connected, storage, client and load checks with the exact 4.1.86 core and addon bundle before publication.

When running the preview command above, add `--addon-bundle /path/to/tested-addon-archive.zip` to check the core and addon bundle, including nested jars. The staging and download checks reject embedded Translation copies and the disposable StackProbe, TranslationWireTest and SftTestLedger plugins. These fixtures can change test inventories, permissions or balances and must stay on isolated servers. This separation check is mandatory for final staging. Create an external qualification receipt only after the exact release candidates pass.

After assembling the release files, run the following check before any upload.

```sh
python3 scripts/verify_v86_translation_release.py \
  --approval-file /path/to/qualification.json --source-commit "$SOURCE_COMMIT" \
  --preflight dist
```

The offline check requires the three approved digests and reads the actual files from the assembled directory. It checks the core and Translation filenames, both plugin descriptors, the Translation class layout, the exact addon archive bytes and separation from the core and nested addon jars. It rejects extra top-level jars, missing files, symbolic links for the three inputs and renamed development builds. Keep the existing validators for the pack files and full release list. Passing this command alone does not authorize publication.

The release workflow now has a fail-closed 4.1.86 route for the separate Translation jar. It checks out the pinned Translation commit, prepares the pinned Paper 26.3 compiler input, builds an unqualified short-lived candidate and keeps that candidate out of `dist`. Publication requires the three externally qualified candidate digests through the manual dispatch. Final staging rebuilds the jar, checks the exact core and addon archive, requires byte identity with the candidate, and admits exactly six release assets. The workflow appends the verified core, addon archive and Translation checksums to the release notes. Keep all existing pack and runtime checks. Do not append a jar to a historical release.

After publication, save the GitHub REST response for the stable tag and download the core, canonical addon archive and separate Translation jar under their original filenames. From the approved checkout, run the following offline checks.

```sh
python3 -m unittest scripts.test_stage_v86_translation scripts.test_verify_v86_translation_release
python3 scripts/verify_v86_translation_release.py \
  --approval-file /path/to/qualification.json --source-commit "$SOURCE_COMMIT" \
  release.json /path/to/fresh-downloads
```

The verifier checks the repository URL, tag, release state, asset names, uploaded sizes, GitHub digests, local file hashes and separation against the reviewed approvals. It cannot authenticate the origin of a supplied JSON file. Obtain the response and downloads directly from the published GitHub release. This check covers only the three Translation-related assets. It does not modify a release or replace the normal release checks.
