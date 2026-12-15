# Slimefun Legacy 4.1.84 addon qualification before revision 161

## Coordinated publications on December 15

[Networks #157](https://github.com/wickidcow/SF_NetworksExp/pull/157) and [MagicExpansion #64](https://github.com/wickidcow/SF_MagicExpansion/pull/64) merged together in the v4.1.84 release window. Each official tag points to a merge commit with the tested tree. Both public JARs match the corresponding CI JAR sizes and SHA-256 digests below.

| Addon | Merge commit | Release ID | Asset ID | Publisher |
| --- | --- | ---: | ---: | --- |
| [Networks 1.0.71](https://github.com/wickidcow/SF_NetworksExp/releases/tag/v1.0.71) | `411416714c0d257a54193610f20f72067258bf09` | 483478459 | 885859534 | [Run 49578559053](https://github.com/wickidcow/SF_NetworksExp/actions/runs/49578559053) |
| [MagicExpansion 1.1.24](https://github.com/wickidcow/SF_MagicExpansion/releases/tag/v1.1.24) | `9ce15aa334de195ef2f26bda3f762cb4faf682d8` | 483468822 | 885829859 | [Run 49579193569](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/49579193569) |

[Public input verification](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49580856915) checked the tags, commits, source trees, release and asset identities, downloaded bytes, Java bytecode and plugin descriptors of all 45 official JARs. The [r161 lock](../../compatibility/r161-official-addon-releases.json) changes five entries relative to r160. The other 40 stay identical. Both storage selectors use the same Networks release with InfinityExpansion2 2.0.24. The [upgrade notes](../releases/4.1.84.md) compare this bundle with the seven changes since v4.1.83.

## Earlier qualification inputs

These results cover [core #747](https://github.com/wickidcow/Slimefun-Legacy/pull/747) at `3cb1302d8965ab8142cd633b852faf8c93bfdbee`. Its CI merge `f4898309dc09da438c4d385c77259a923257399e` has the same source tree. The later Doctor status and guide changes need qualification in the final group.

| Input | Identity | SHA-256 |
| --- | --- | --- |
| Core CI jar | 16705329253 | `abe1f478594a3d65d165fe87a77147a6116c07b0084b093f6c01129a9d1a6403` |
| Networks CI jar | `95cd17f501789accbb220de0167e5bdf90c6aeeb` | `b2f04a094db65f81d8878b3c3c747bfe0401dd52c19e160152b59d4adb7712fa` |
| MagicExpansion CI jar | `86ca6fd11ca898d7ad717611a726f3aa6c546635` | `06d3017a872f72d75fdb7daac258f2eab782bae10c71fa2036fc5bc0640dadc2` |
| Qualification bundle | 45 jars | `02be8fbd0c62cca2e7875ac7c9b3fc7eb5aa524086708898d05ff0aa3a3cc064` |
| Qualification manifest | `release_eligible=false` | `afa135ad9522794049a4dde7bccbb269aef33a3206a3704a6e320fde9cf21b6c` |

[The combined run](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/49442439564) loaded 45 addons twice on each of Paper 1.21.11 build 133, 26.3 build 277 and experimental 26.4 build 64. Six behavior tests passed on each. The only other changes from r160 are the published AlchimiaVitae 1.0.8, Galactifun 1.0.10 and JustEnoughGuide 2.1.77. Keep all 40 other records including InfinityExpansion2 2.0.24 unchanged.

## Upgrade, repair and restoration

[Eight fresh processes per case](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/49446891819) used [the stopped-server copy test](https://github.com/wickidcow/SF_MagicExpansion/commit/22e0bb86142f1713190daaf9401e9cf15ec38334). The initial test left out `data-storage/Slimefun/block-storage.db` when copying to the candidate. The corrected test checks 105 files per case including Slimefun data, Networks storage and worlds before starting either copy.

The seed and baseline used public [core v4.1.83](https://github.com/wickidcow/Slimefun-Legacy/releases/tag/v4.1.83) and [Networks v1.0.70](https://github.com/wickidcow/SF_NetworksExp/releases/tag/v1.0.70) on Paper 26.3 build 273. Linux and Windows stayed on that build. Another Linux copy upgraded to Paper 26.4 build 64.

- The ordinary upgrade preserved the stopped drawer ledger before any requested repair. Explicit maintenance through `sf doctor rp sync confirm` updated only the first numeric model of the copper wire template. The second value stayed at 19. The owner, tier, identities, 2,147,483,654 placed items and 32 portable items survived repair and normal restart. Linux used file receipts and Windows used SQLite.
- The Tier 14 cache retained 70,368,744,177,665 items, typed owner and 17 unrelated emeralds. It accepted one extra item and reopened with 70,368,744,177,666. The typed template matched the native import. Only `DataVersion` changed on the 26.4 upgrade, from 5023 to 5136.
- A fresh copy of the original stopped backup reopened on the original versions with its original counts. No upgraded world was downgraded. Keep the entire matched backup together, including worlds, root `data-storage`, plugins and external databases if configured.

## Physical storage and Doctor

[The candidate pair](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/49447753742) exercised the [unchanged Networks physical probes](https://github.com/wickidcow/SF_MagicExpansion/commit/aec1ec5b2424c50559be2b82ec88bfb6bafbc803) with published InfinityExpansion2 2.0.24. The receipt marks the candidate scope explicitly. Each server completed 24 round trips through a controller and two monitors. The stopped database held 128 cached items plus a physical stack of 64. A new JVM rediscovered both monitors and delivered exactly 192 tagged items once. Post-exit snapshots confirmed the zero balance, retained template and four block records.

| Server | Registered items | Eligible style repairs | Refused | Typed owner checks |
| --- | ---: | ---: | ---: | ---: |
| Purpur 1.21.11 build 2568 | 534 | 476 | 58 | 16 |
| Purpur 26.3 build 2652 | 535 | 477 | 58 | 16 |
| Paper 26.4 build 64, experimental | 535 | 477 | 58 | 16 |
| Purpur 26.4 build 2664, experimental | 535 | 477 | 58 | 16 |

The style test reconstructs legacy name and lore setters on registered templates. Doctor declined 46 Networks and 12 IE2 cases on each platform. Retain these refusals. The test checks eligibility, strict replacement identity and backup matching without writing to a player inventory. It cannot certify historical player items, Folia ownership, crash recovery, client visuals or live throughput. Keep [the shutdown investigation](https://github.com/wickidcow/Slimefun-Legacy/issues/695) open.

## Reproducing the pre-activation check

Use the exact [r160 checkout](https://github.com/wickidcow/Slimefun-Legacy/tree/8c0c81538f77b08bceae05ed9bc242a572c6d1bf) for these historical steps. The helper intentionally refuses to regenerate inputs from an activated revision.

1. For offline checks run `python3 -m unittest scripts.test_prepare_v84_r161` and repeat with `python3 -O -m unittest scripts.test_prepare_v84_r161`. The tests simulate future release IDs in memory only.
2. Run `python3 -m scripts.prepare_v84_r161 --output /new/review-directory` under an existing parent outside the checkout. Use an authenticated GitHub environment for the metadata requests. Missing publications stop staging before jar downloads. Each new tag may point at a merge commit only with the tested Git tree and identical raw bytes. Requalify any change.
3. Review the five files together. They archive the exact r160 source matrix, propose a new matrix and official release lock, and update Networks in both published storage locks. Preserve the r160 release lock, historic fixture and JEG compile dependency. The helper changes no active selector.
4. Run the final paired storage, complete bundle and core checks against the actual release inputs. Keep the separate resource pack, historical data and client acceptance requirements in [#689](https://github.com/wickidcow/Slimefun-Legacy/issues/689). The PR jars cannot be shipped in the official bundle.

## Evidence archive hashes

These are GitHub Actions artifact archives, separate from the raw jar and inner ZIP digests above. Artifact retention is limited.

| Artifact | ID | SHA-256 |
| --- | ---: | --- |
| magicexpansion-item-catalog-primary | 16835326055 | `e3e5652debe4beabe049cb22498b762ef0b3d80edd3aaec06840ed5f711b0e87` |
| disposable-fixtures | 16834996263 | `06a520f7505c148b53c8e85a2e2e94e54fef90dd9219e4993263154c405a9852` |
| magicexpansion-item-catalog-minimum | 16834823579 | `fb4372b4f6c3e9dafe5effbb7052a6ae70d3488c91a1cf345e4c97a35c6c4d78` |
| magicexpansion-item-catalog-experimental | 16834618631 | `4bb6be981e731465cccae846ab0b446f604b6b1c9f5f08a6b1187a4cced21a91` |
| published-upgrade-windows-latest-26.3-273 | 16837110879 | `f31d0884c316a4b97b4ce21a00c8ec1b803a3e081c50e4accc18dedad768ef36` |
| published-upgrade-ubuntu-latest-26.4-64 | 16837076536 | `e08e5d7b9e7b7d830efbf0c286d107ffffe7f46464dda02378339bfd9a85ab3f` |
| published-upgrade-ubuntu-latest-26.3-273 | 16836581140 | `c044f4e300dd0b9b789a5adb9e7104ac5c4f51104fd8bde1c7b8d88d6a7c5d54` |
| candidate-ie2-purpur-26.4-2664-experimental | 16837490721 | `3c7713e4d9359e6a20f6204501f3be77487ac45d5e2cb12277937934f9994a9a` |
| candidate-ie2-purpur-26.3-2652 | 16836763064 | `44bfcf17272219ebfe7454064f3b7257c8feb99df030a5d7fd417c50bf75e652` |
| candidate-ie2-purpur-1.21.11-2568 | 16835747239 | `b9243e8f44ee9f4d8ecbb360aa0eecf2b809978b6b641ebebfc41f0ebf13e1bf` |
| candidate-ie2-paper-26.4-64-alpha | 16835739384 | `f21c5b8989e5ee70934e91e6ff7a026372bde6e7b475e943405fbc6df68ceb7a` |
