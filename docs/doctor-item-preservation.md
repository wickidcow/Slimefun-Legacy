# Doctor repair: preserve existing item state

## Reproduced defect

Refreshing an eligible translated item's charge lore previously called the normal Rechargeable setter on the live item. That setter rounds charge to two decimal places. In a real project regression using the historical Bukkit object-stream encoding, Doctor therefore changed a saved FLOAT charge of `123.4567` to `123.46` while repairing presentation. Addon-provided state-reading or restoration callbacks also received the live item, so a defective callback could change its identity or amount even during inspection or before throwing.

The negative control in [run 36756298646](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/36756298646) ran the original Doctor and failed specifically at the exact float-bit comparison: expected `1123477973`, actual `1123478405`. It was not a compilation, setup or unrelated failure.

## Correction and unchanged gameplay

Dynamic presentation capture and restoration now run on an isolated item clone. A clone that returns the original instance is rejected. A restoration hook that changes item ID, material or amount is refused instead of being committed to the live item. A failed callback leaves the original live amount and metadata untouched.

The result starts from the original ItemMeta and receives the repaired display name/lore. Existing typed persistent values are not overwritten. The existing legacy-lore recovery path can still add previously missing dynamic markers; this compatibility behavior is retained rather than stripping markers required by older items. A recovered missing charge marker receives the exact captured float, not the rounded display value. Display precision and the stored charge are separate.

Original PDC values, backpack/owner identity, stack amount, damage, enchantments, flags and custom-model components remain protected. Normal `ChargeUtils` and `Rechargeable` charging/gameplay implementations are unchanged. No item registration, research, recipe, table schema, serializer output, migration default or resource-pack mapping is changed. This is not an automatic item-template replacement or general authorization to migrate an unknown addon.

The existing orphan-name configuration remains honored. Unknown addon lore/identity is not guessed by this correction. Already-English items are not rebuilt. Dedicated resource-pack cleanup, provider-specific fingerprinted migrations and incomplete-inventory recovery remain separate operations; see [the owner workflow](doctor-inventory-recovery.md).

## Preserve component identity during translation repair

The v4.1.83 candidate also preserves the complete Adventure components used by
eligible translation repairs. The previous legacy-text round trip could flatten
registered lore trees and discard insertion metadata, leaving a translated static
item different from its registered stacking template. Repairing one translated
line could also rewrite a neighboring English component that the text merge had
intended to leave untouched.

Doctor still uses its existing translation and dynamic-state eligibility rules.
At the final presentation commit, a name or same-slot lore line whose serialized
text is unchanged retains the exact original component. An eligible replacement
matching the registered text receives that slot's complete registered component.
Changed dynamic text keeps the validated restoration result. Components from
different lore slots are never substituted merely because their text matches.
Typed PDC, amount, identity, ownership and the registered template remain unchanged.

Two executable regressions in `ItemDoctorPreservationTest` failed against the
unchanged production code and pass with this correction. They check a translated
static stack with nested/RGB/insertion components for exact registered presentation,
Bukkit `isSimilar` stacking eligibility and retained quantity, and separately check
that repairing CJK lore preserves a neighboring English component exactly. All
twelve existing preservation cases pass alongside them. These local MockBukkit
fixtures are synthetic; they do not certify all older addon versions or authorize
automatic storage, shop or world migration.

## Actual pre-promotion validation

Run `36756298646` passed the real Java 25/Gradle build and complete source invariants after reproducing the original defect. Downloaded JUnit XML, archive digest and the two formatted source blob hashes were checked independently. Their Java tokens match the reviewed correction/tests, excluding comments and import formatting.

| Check | Verified result |
| --- | --- |
| New actual Doctor preservation cases | 12 passed, none failed/skipped. |
| Recovery snapshot cases | 12 passed. |
| Recovery command cases | 10 passed. |
| Full JUnit report | 477 entries: 476 reported passed, one pre-existing historical-fixture skip, no failures/errors. |
| Explicit compiler deprecation/removal report | 0 / 0. |
| Source compatibility and dependency boundaries | Passed without expanding production suppressions or dependency allowlists. |

As in the existing suite, one passing core report entry is an empty external-database factory when URLs are not configured. It is not external database validation. The single skip remains the pre-existing historical database fixture test; none of these new tests was skipped.

The 12 cases cover historical decoding followed by exact fractional-charge preservation; read-only scanning; a mutating capture callback; a restoration failure; identity/amount mutation refusal; name-only repair; legacy backpack owner/numeric identity; bound backpack UUID/owner; unknown-addon preservation when orphan-name repair is disabled; unchanged English items; exact lore-only charge recovery; and repeated native round trips and repairs. Assertions compare complete protected metadata trees, including primitive-array contents and scalar types, not merely visible item names.

The fixtures use the actual Doctor, codecs and existing isolated Slimefun/MockBukkit constructor. Historical encodings are generated by the test harness, not claimed captures from every old Minecraft build. No production player data is accessed. These tests do not certify every addon callback, arbitrary world edits, concurrent Folia access or full historical-world upgrades.

Evidence artifact: `11116900603`; SHA-256 `50f2e8682b5a2d668d7ed6ce92df8c0809da2ef8c7dad31268646cf5c9f4d567`. Only the validated production file, test file and this document are promoted; temporary workflows and patch scripts are excluded. The combined PR candidate must separately pass its normal platform/API/addon/database checks and preserve concurrent master changes before any release claim.
