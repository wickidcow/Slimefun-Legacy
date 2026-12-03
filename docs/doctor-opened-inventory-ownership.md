# Automatic Doctor repair after an inventory opens

`stability.item-doctor.repair-opened-inventories` schedules a presentation repair
after the inventory-open event. On Folia, that callback follows the player's
entity scheduler. The player can close the inventory, open another one, or move
to another region before it runs; the original chest or machine does not follow
the player.

## Guarded behavior

The open event captures the inventory source while the event's owner is present.
The delayed callback checks that Doctor and automatic open repair remain enabled,
the service has not shut down, and the player remains online, valid, and owned by
the executing scheduler. Player inventory and cursor repair use that owner.

The captured top inventory is eligible only while it is still the player's
current view. Its source also has to remain safe:

- Physical containers must remain loaded, owned, and backed by the same live
  inventory. Removing or replacing the block must not authorize repair of the
  detached inventory wrapper. Pending loot is not materialized by this check.
- Moving inventory entities must still be owned and valid before their live
  state or backing inventory is read.
- Machine menus must still be the loaded menu in the block-data cache and must
  permit inventory mutation. The check does not create or load a menu.
- Backpacks must retain their valid backing inventory. On Folia, another viewer
  prevents this automatic callback from treating the virtual inventory as local
  to the current player.
- Paper retains generic plugin-menu handling on its main thread. A generic
  ownerless menu does not establish Folia ownership. Combined double chests are
  deferred on Folia; Paper validates both physical halves.

The callback does not transfer a closed inventory to another scheduler or reopen
it. A later legitimate open can perform the existing eligible presentation
repair. Item eligibility, registered names and lore, typed persistent data,
quantities, and the manual Doctor commands retain their existing contracts.

## Regression evidence

The published [v4.1.83 core](https://github.com/wickidcow/Slimefun-Legacy/releases/tag/v4.1.83)
reproduced the closed-chest mutation on Paper 26.3 build 145 and Folia 26.3 build
30. The official core SHA-256 was
`1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73`, from source
`07999236e2a66a55fb4fb510c869afc3f19194b4`. The Folia baseline additionally matched
the changed item bytes to the exact expected canonical-name repair, establishing
that the queued operation had repaired the closed inventory.

The native regression extends the existing two-client Paper/Folia monitor
harness with a separate automatic-repair phase **after** the read-only monitor
assertions. It exercises real inventory-open events and verifies:

- A chest closed before the queued callback keeps its exact serialized item
  bytes.
- Replacing the current view preserves the old chest and permits repair of the
  newly opened chest.
- Disabling Doctor or automatic open repair before the callback prevents that
  queued repair.
- A current eligible chest receives only the expected name repair, preserving
  its 37 items, typed long owner, byte-array payload, and custom English Adventure
  lore with insertion metadata.
- Registered template bytes remain unchanged and the automatic repair failure
  counter does not increase.

The harness requires the cases on both ordinary boots. Mandatory
receipt fields and the release evidence verifier reject omitted repair cases or
a probe archive without the automatic-repair class. Unit tests cover additional
ownership, retirement, backing-identity, and service-lifecycle branches.

These controlled fixtures exercise the automatic opened-inventory path. They do
not establish a real historical AlbionMC inventory migration, every addon menu's
ownership model, or general cross-region gameplay compatibility.
