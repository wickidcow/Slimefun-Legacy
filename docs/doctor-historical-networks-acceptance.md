# Historical Networks and physical-item upgrade acceptance

## Published Networks v1.0.65 → v1.0.66 historical-item handoff (Doctor v4.1.82)

This **test-only draft** uses the exact published SHA-256-pinned Networks JARs v1.0.65 `114bfa0d2bc5a12f65e320640691bfa075470ddc9ff021969ade85e92333277f` and v1.0.66 `1769bdb6fc941c4c01d893bb0c3f0f2288598403c2c86b0368a16dffe2acc215`, published Slimefun Legacy v4.1.81 (SHA-256 `9d0e436658cb426ecf3468ab55f698fb7e41e23c46e26f9153ffe19a7fa901d1`), the exact unpublished Doctor core and pinned Paper 1.21.11.

Five independent JVM boots use two disposable, physical 27-slot chests with a vanilla stone control: old-version seed, old-version save/load stabilization, *another independent unchanged-old-version baseline*, updated addon/Doctor inspection, and a separate newer-version replay. Only the seed stage writes world stock. Genuine old registered source items are sampled deterministically (first 52 sorted Networks IDs plus mandatory `NTW_MONITOR` if outside the first 52); this is not exhaustive for all versions or identifiers.

Strict original bytes remain private and unchanged. Read-only structural NBT evidence distinguishes nondestructive compound ordering from differences in typed NBT values; only complete matching typed NBT, full Bukkit ItemMeta, Slimefun ID, type, quantity and presentation are admitted as a test-observed ordering difference. All ambiguous or functional drift fails. The production Doctor's exact-byte backup, candidate classifier and owner-bound receipts are exercised **only on detached copies**. Never assume a passed test means that chest, QuickShop, Cargo, storage, offline inventories or machine contents can be updated.

The real AlbionMC historical world, historical Networks quantum storage and actual live player changes require independent backed-up staging/rollback evidence before production migration. No bulk writer is included.

## Published v4.1.83 to candidate v4.1.84 physical-item census

The [seven-process census](https://github.com/wickidcow/SF_MagicExpansion/actions/runs/49452552355) passed on both Paper **26.3 build 273** and **26.4 build 64**. It used the exact [core source `3cb1302d8965ab8142cd633b852faf8c93bfdbee`](https://github.com/wickidcow/Slimefun-Legacy/tree/3cb1302d8965ab8142cd633b852faf8c93bfdbee) and [fixture source `08751b28f488f15b2942ab46c462cd9bc0daaf31`](https://github.com/wickidcow/SF_MagicExpansion/tree/08751b28f488f15b2942ab46c462cd9bc0daaf31/validation/v83-physical). The completed jobs ended at 22:13 EST on December 14, 2026 (03:13 UTC on December 15). This is exact-source qualification evidence; the candidate remains unpublished and `release_eligible: false`.

### Pinned inputs and retained evidence

The fixture verifies the published v4.1.83 JAR and r158 archive, checks the unpublished 45-addon candidate archive, and selects **12 addons plus Slimefun** for this physical census. These addons are AlchimiaVitae, FastMachines, FlowerPower, FluffyMachines, Galactifun, HotbarPets, InfernalExpansion, InfinityExpansion2, JustEnoughGuide, MagicExpansion, Networks and Supreme. This test does not claim a simultaneous 45-addon boot. Every installed plugin hash and the Paper launcher hash are recorded for each process in `summary.json`.

| Input | SHA-256 |
| --- | --- |
| [Published Slimefun v4.1.83, release asset `825095974`](https://api.github.com/repos/wickidcow/Slimefun-Legacy/releases/assets/825095974) | `1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73` |
| [Published r158 addon ZIP, release asset `825095969`](https://api.github.com/repos/wickidcow/Slimefun-Legacy/releases/assets/825095969) | `b6a65dbd382c49fa054284a52b44fc1ab4440b129e6f114bca5db0fe410d56e3` |
| Candidate v4.1.84 JAR | `abe1f478594a3d65d165fe87a77147a6116c07b0084b093f6c01129a9d1a6403` |
| [Candidate 45-addon ZIP inside qualification artifact `16834996263`](https://api.github.com/repos/wickidcow/SF_MagicExpansion/actions/artifacts/16834996263) | `02be8fbd0c62cca2e7875ac7c9b3fc7eb5aa524086708898d05ff0aa3a3cc064` |
| v4.1.84 bundled `item-models.yml` installed for the detached Doctor comparison | `b7f8a5c3fc7ff2d1f377c84c4d7792301fbc0dde313dc28da0a93abcdf01972c` |

The [run's artifact list](https://api.github.com/repos/wickidcow/SF_MagicExpansion/actions/runs/49452552355/artifacts) identifies the following evidence archives. Their downloaded sizes and SHA-256 values were independently matched to GitHub's recorded metadata before reviewing their reports.

| Evidence artifact | Bytes | SHA-256 |
| --- | --- | --- |
| [`physical-history-26.3-273`, ID `16839021994`](https://api.github.com/repos/wickidcow/SF_MagicExpansion/actions/artifacts/16839021994) | 575,659 | `4b9139388d7f1a03699a56053082bd738ef3a2152fc5e19f33720fdb2c23db27` |
| [`physical-history-26.4-64`, ID `16839201148`](https://api.github.com/repos/wickidcow/SF_MagicExpansion/actions/artifacts/16839201148) | 577,231 | `26072b02cc062502b592bac1fd47411b0ca2c84c4fc6f527c857bfe043b4da5e` |

Each archive contains `summary.json`, `presentation.json`, and per-process console logs, registry catalogs and item reports. Review the evidence alongside its pinned fixture source. Artifact retention was set to 14 days; hashes identify the exact evidence and do not extend that retention.

### Physical preservation and the 25 v4.1.83 name changes

Each target used seven separate JVMs: published-version seed, an independent published-version copy with automatic chunk repair disabled, published-version stabilization with its original settings, another unchanged published-version baseline, ordinary candidate startup, candidate startup with the bundled model mapping, and candidate replay. The upgrade used a verified copy of the stopped historical server. The original stopped server remained unchanged during the candidate stages.

All seven stages on both targets retained **4,226 occupied item slots, 4,242 total items and 157 physical chests**. The reports show no missing stack, changed item identity, material or quantity, unexpected runtime error, or unexplained storage difference. Existing model configuration values survived ordinary startup; newly registered defaults were recorded separately. The physical stock itself was not rewritten by the numeric model comparison.

The earlier 25 discrepancies were isolated to `JEG_MULTI_BLOCK_BUILDER_ITEM_*` stacks **during the v4.1.83 restart**, before installing v4.1.84:

- Disabling only v4.1.83's automatic chunk repair on the independent stopped copy kept every original stack unchanged.
- With the shipped setting enabled, exactly those 25 builder names were translated. An independent production Item Doctor call on a detached copy predicted each observed result, and a second call made no change.
- The native evidence parser verified complete typed equality after removing only `minecraft:custom_name`. All reported difference paths are within that component; other metadata, lore, persistent item data, models, identities and counts are preserved.
- The same 25 keys, before/after hashes and difference paths were recorded on both target runs. After the published-version normalization, the baseline and all v4.1.84 processes retained the physical stack data under the comparator's native deserialization and compound-order rules.

This resolves the unexplained-name-change finding without accepting arbitrary metadata differences or weakening numeric repair checks.

### Actual detached Doctor execution and conservative exclusions

After installing the matching v4.1.84 `item-models.yml`, the fixture executes the real numeric `sync` classifier and repair executor on **detached copies** of the historical stacks. It compares each resulting copy with the current registered template, checks that only the permitted first numeric model changes, and verifies that a repeated repair is inert. The replay process repeats that assessment from the still-unchanged physical stock. It does **not** commit those repairs to the chests.

| Result on each target and candidate replay | Stacks | Meaning |
| --- | --- | --- |
| `MODEL_AND_MATCH` | 431 | Detached numeric correction succeeded and the result matched the fresh template. |
| `UNCHANGED` | 3,789 | The numeric executor made no change. This does not require all presentation or state fields to match a fresh template. |
| No current registered template | 5 | Historical AlchimiaVitae aliases remained physically intact and were excluded from numeric repair. |
| `CONFLICT` | 1 | The generic IE2 data card lacked its required mob variant identity and was preserved. |

Both targets produced the same per-item decisions, quantities and before/after numeric models. There were no `MODEL_ONLY`, readiness deferral, unexpected mutation, replay failure or executor failure results. Detached 63-plus-1 insertion checks for `RAW_CARBONADO`, `CARBON_CHUNK` and actual GEO-produced `SMALL_URANIUM` merged to 64 in every process without loss or duplication.

The five excluded legacy IDs are `AV_COMPRESSED_CARBON`, `AV_DAMASCUS_STEEL_INGOT`, `AV_HARDENED_METAL_INGOT`, `AV_REINFORCED_ALLOY_INGOT` and `AV_STEEL_INGOT`. Their original items and amounts survived; the candidate did not register fresh templates for those retired aliases. This census establishes preservation, **not conversion to canonical ingredients or recipe usability**. Alias-reading, identity migration and recipe compatibility need their own evidence. A missing template is not permission to replace the historical stack.

The excluded `IE_MOB_DATA_CARD` had no `infinityexpansion2:mob_data_id`. Its conflict result is intentional: do not invent a mob variant or copy the generic template over the stored item. The separately registered `IE_MOB_DATA_CARD_EMPTY` qualified for a numeric correction in this census. Three other fresh-template differences already occurred in the unchanged v4.1.83 control: `AV_BENEVOLENT_BREW_POTION`, `AV_MALEVOLENT_CONCOCTION_SPLASH_POTION` and `MAGIC_EXPANSION_MAGIC_WAND`. The fixture preserves their stored state; it does not use a fresh-template mismatch as a reason to overwrite it.

### Scope remaining outside this result

This census covers disposable physical chest persistence across the stated Paper builds and the production numeric Doctor on detached copies. It does not certify in-place chest writes, QuickShop databases, player or offline inventories, nested containers, private addon stores, rollback after actual repair, Folia ownership, or a different core/addon revision. Actual Networks drawer and quantum-storage writes require the separate owner-bound native write, receipt, restart and recovery evidence. Java/Geyser pack validation and AlbionMC acceptance also remain separate release gates.
