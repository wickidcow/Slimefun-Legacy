# Translation qualification for Slimefun Legacy 4.1.87

The optional SlimefunLegacyTranslation 1.0.0 plugin is display only. Its reviewed source and file hashes stay in [the existing lock](../scripts/v86-translation.json). A previous release receipt cannot qualify a new core.

## Published result

The [4.1.87 verification record](releases/4.1.87-verification.md) lists all six public file hashes, the server builds, the connected inventory tests and the eight-client timing results. The public core, addon ZIP and separate Translation JAR matched the qualified files byte for byte.

## Verify the candidate

1. Use the exact master source commit and the core, canonical 45-addon archive and standalone Translation candidate produced for that commit. Keep the ZIP intact. Check each installed addon against the archive manifest. Record all three SHA-256 digests outside the source tree.
2. Check out the Translation revision in the lock. Use Java 25 with absolute paths for `LEGACY_JAR`, `PAPER_JAR` and `PAPER_LIBS` matching the publisher's build environment. Stage an independent preview into a new directory and compare its JAR byte for byte with the Actions candidate.

   ```sh
   python3 scripts/stage_v86_translation.py --core-version 4.1.87 --preview \
     --addon-bundle "$BUNDLE" "$TRANSLATION_SOURCE" build/translation-preview
   (cd build/translation-preview && sha256sum -c SHA256SUMS.txt)
   ```

3. Run the pinned source's `legacy/wire` connected tests on disposable loopback servers. Keep full logs through shutdown and reuse each fixture's saved state with Translation installed, removed and restored. Check crafting, drags, persisted stack merging, open inventories, creative transitions, language changes, Cargo, backpacks, Quantum and QuickShop settlement. Block publication on lost or duplicated items, changed native identity or a failing control.
4. Verify English coverage against all 45 addons. Exercise the supported protocol paths and compare eight clients with Translation installed and removed under the same workload. Collect timing data. These checks cannot establish physical client rendering or behavior on a production server.

## Verify publication

Use the [qualification receipt schema](v86-translation.md) with the new source commit and three tested digests. Run the same staging command with `SOURCE_COMMIT` set, a fresh output path and `--approval-file "$RECEIPT"` in place of `--preview`. The protected publisher repeats the comparison and checks the separate plugin alongside the core and archive before publishing. Use `scripts/verify_v86_translation_release.py --core-version 4.1.87` with the receipt, source commit, GitHub release JSON and downloaded files to verify the result.
