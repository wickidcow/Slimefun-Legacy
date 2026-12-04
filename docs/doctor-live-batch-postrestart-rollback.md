# Doctor — operator-only live batch recovery after server restart

## Problem

The existing /sf doctor identity live scan/confirm writes up to eight strictly
style-only repaired stacks in the operator's 36 player storage slots. Before
writing, it retains exact old native bytes in private owner-scoped backups under
plugins/Slimefun/recovery/identity. Those bytes survive server restarts, but
there was no equivalent per-slot operator command to restore an old styling
after a restart. The held-item single-stack repair has a separate rollback
workflow; it does not cover the batch player-inventory slots.

## Opt-in operator commands

1. After an existing live batch update, retain each original backup UUID and
   its zero-based player storage slot, and independently back up the server.
2. With that updated item still in the *same* player storage slot:
   /sf doctor identity live rollback-preview <original-receipt> <slot>
3. With no changes to any ordinary storage, armor or offhand slot, within 60 seconds:
   /sf doctor identity live rollback-confirm
4. The completed restore reports a **second independently verified private
   receipt containing the *updated* stack**, which must also be kept. The
   original receipt remains unchanged; nothing is deleted automatically.

The preview and commit are operator-only, player-owned, region-thread
synchronous and never run when opening inventories or loading chunks.

## Required safety evidence

- The old receipt must pass owner-scoped verified SHA-256 original-byte readback,
  no symlinks, and strict byte limits.
- The current item and registered template must match the historical original's
  exact Slimefun ID and material, count, opaque native typed data and protected
  metadata. Doctor's existing strict style-only predecessor check must pass;
  meaningful lore, amount, custom names, unknown IDs and changed functional
  PDC fields are refused.
- Bind the preview to the entire player inventory, including armor and
  offhand, by a complete exact native-byte snapshot and checksum. An unrelated
  storage or equipment slot change invalidates the preview rather than being repaired.
- Before the slot write, reopen the original receipt and store a *second* durable,
  readback-verified native backup of the current updated stack. Repeat the
  full-storage checksum check after disk I/O.
- After the write, compare the exact original bytes and all unrelated storage
  slots. If an error occurs, revert the selected slot to the repaired version
  **only** if the observed slot still exactly contains the old bytes written
  by this operation. Never overwrite a foreign item inserted concurrently;
  both receipts are left on disk for manual recovery.
- Explicitly refuse any inventory whose ordinary storage area is not exactly
  36 slots. Snapshot the complete player inventory (up to 54 slots, including
  equipment), but allow writes only to ordinary positions 0-35. No physical-
  container snapshot APIs are used.

## Unrelated native item encodings

A live item can serialize repeatably while decoding and serializing its copy
changes the order of native compound fields. An unrelated item's encoding must
not prevent a repair merely because its decoded copy uses a different order.
Doctor retains and compares that item's original bytes; it never replaces it
with the decoded copy.

The batch identifies its complete selection before capturing the inventory.
Each selected original still must decode and re-encode to exactly the same
bytes, as must its replacement and private recovery receipt. Every other slot,
including armor and offhand, keeps its bounded original-byte snapshot and must
match on repeated reads and after each write. Decoding must preserve material
and positive quantity in all slots. Malformed bytes, changed unrelated items,
stale templates and foreign replacements remain refusals.

Explicit receipt recovery applies the same rule to its single numeric target:
the target retains strict native roundtrip and receipt requirements, while all
unrelated slots remain comparison-only. The full inventory checksum still
invalidates a plan if any unrelated storage or equipment slot changes.

The connected native fixture tests two selected stacks, unchanged surrounding
items with genuinely differing native re-encodings, exact original receipts,
and restoration. A separate JVM reopens those receipts and exercises recovery
after reconstructing the selected repaired fixture stacks from saved bytes.
Each recovery must create exactly one new owner-scoped backup containing its
repaired after-image, preserve the original receipt and leave unrelated slots
unchanged. CI retains and hashes only these synthetic batch captures and the
six distinct original/after-image receipts for independent byte comparison.
That latter check proves receipt continuity and command recovery; it is not
evidence that a selected live player slot itself persisted unchanged through
restart, nor proof for authentic historical AlbionMC items.

## Non-goals and release gate

This does **not** touch chest, barrel, shop, Cargo, machine, QuickShop SQL,
offline player, armor, offhand, Hopper, item template data or other player
inventories. It does not authorize broad native migrations or non-presentation
changes. It does not replace the server's whole-world backup.

Changes require formatting, focused and complete Java tests, native player
command/receipt checks, compatibility and applicable exact-source addon bundle
checks. Broader historical-item, container and shop acceptance remains separate
from these bounded player-inventory checks.
