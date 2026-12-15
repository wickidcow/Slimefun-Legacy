# v4.1.84 integration checkpoint

Use [the existing integration PR](https://github.com/wickidcow/Slimefun-Legacy/pull/747). This temporary branch includes a historical preflight workflow and a review patch. Keep both out of the shipped tree. Its historical workflow still names the older candidate. It supplies no CI result for this checkpoint.

## Resource packs

[2a6765f6](https://github.com/wickidcow/Slimefun-Legacy/commit/2a6765f65c41e1ca629307c80d768110a12b4201) is a clean child of `8c0c8153` with the core verification changes only. It can be applied to that PR in the next coordinated update. Both Python modes passed 284 tests with 14 optional historical fixture skips each. The real pack regression used [the final staging artifact](https://github.com/wickidcow/SFL_RP_Official/actions/runs/49566723858) and rejected a false Bedrock client claim. See [the check record](../docs/release-candidates/v84-pack-verification.md).

The [manual pack publisher](https://github.com/wickidcow/SFL_RP_Official/actions/workflows/publish-v84-reviewed-pack-set.yml) expects main at `fbd36540992e7ea725c8c9c2b6f5b67793e0a419`, run `49566723858`, v4.0.4 and the approved default digests. Check for an existing run, release or draft first. Keep the core pack set at STAGING until the exact public source and downloads are verified. Check all four public asset IDs including the hosted alias.

## Addon revision 161

Hold [Networks #157](https://github.com/wickidcow/SF_NetworksExp/pull/157) and [MagicExpansion #64](https://github.com/wickidcow/SF_MagicExpansion/pull/64) for the coordinated release. Merging publishes each addon. [Revision 160 remains active](../docs/release-candidates/v84-addon-r161-preparation.md).

The SHA-256 of `r161-activation.patch` is `fe9b4045b2a0d33847e0d948e14ac1680e43765da0ab1784986889f8803600b5`. The 22-file change covers selection, workflow triggers, storage checks, bundle verification and tests. It deliberately omits all generated release records. The offline rehearsal passed 477 tests under each Python mode with synthetic publication data. The Gradle routing check also passed. These checks cannot qualify the final distribution.

1. Once both held publishers have completed in the release window, run `python3 -m scripts.prepare_v84_r161 --output /absolute/new/directory` with revision 160 still active. Require the five authentic generated files and verify all 45 official JARs. Stop on a changed Git tree or different bytes.
2. Check the patch against the current integration source with `git apply --check`, then apply it alongside those five files. Retain all historical release and rollback locks. Do not copy synthetic fixture files.
3. Combine the reviewed core commit, real pack IDs, addon changes and final notes in the existing PR. Repeat release validation for the resulting exact source, including paired native storage, full-stack and live monitoring. Keep default-branch publication manual.

## Same-coordinate storage regression

[Run 49568240956](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49568240956) tested the actual `8c0c8153` integration JAR with the same addon and probe bytes as the v4.1.83 failure in #725. The only workflow was the isolated diagnostic. Downloaded artifact 16895446225 had SHA-256 `52849b0fa867217bb42231728cd3955f691f51def708744889a014706eed73d4`.

- Purpur 26.3 build 2646 and experimental Paper 26.4 build 64 each completed four boots and four clean stops in separate disposable worlds.
- Each stopped SQLite check passed integrity and foreign-key checks. The three replacement records retained their new parent and marker. The refinery held its slot 20 stack, the modular generator had an empty inventory, and the lava generator retained 2,048 charge and its slot 48 stack. Both stack digests stayed identical across all four snapshots within each server.
- Independent inspection of both downloaded final databases confirmed the digests and parent records. The eight complete logs showed no off-main POI failure. Keep #695 open. This test did not exercise live shops, old production data, Folia, crash recovery or a final release pair.
