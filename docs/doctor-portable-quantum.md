# Portable Quantum Storage in Doctor

Development builds only. Pair this branch with [Networks 4a38569](https://github.com/wickidcow/SF_NetworksExp/commit/4a385694f98fcf72b38d9ddbe61c830494c59212). The published RC2 pair does not include this integration.

## Testing on a restored server copy

1. Stop the server and make a full backup, including player files, worlds, plugin data and external databases. Install both development builds on an isolated copy. Keep the original backup.
2. Start Networks normally with `database.doctor-maintenance-only: false`. Verify the active item model configuration and registered templates agree. This operation does not install a pack or replace `item-models.yml`.
3. Put a single known portable storage item in a top-level player slot, Ender Chest or loaded ordinary barrel. Keep the player online and the inventory still. Record the stored item, count, capacity and settings.
4. During maintenance run `sf doctor update auto` in the console. This runs the usual server-wide automatic update as well. It can change other eligible items. There is no text file to edit. The journal under `plugins/Slimefun/backups/resource-pack-doctor/<operation-id>/items.tsv` contains original items, not a full server backup.
5. Check the completion report and `sf doctor update status`. Restart normally, reconnect and compare the saved contents with the original. Keep backups if anything is deferred or fails. Never clear drawer receipts to force a retry.

## Boundaries

Only the explicit one-time auto pass uses the portable bridge. Neither catch-up nor editable review runs authorize it. No changes to placed Quantum Storage, offline player files, unloaded vanilla storage, nested portable items, managed shops or private database drawers are included. Folia is excluded from this bridge pending native validation.

Core supplies the configured numeric model policy. Networks validates the registered owner, single template, aliases, ledger and exact native images. Only the first model number of the stored template can change. Private lore, quantity, owner keys, additional model components and unrelated metadata must survive. Unknown models, ambiguous records, active Item Mover data and unstable images are deferred.

A slot slice yields after a portable item. The disk worker receives serialized originals. On return, Doctor checks the original against the forced journal entry and prepares the change again on the owner thread. A moved item, retired owner or failed backup cannot authorize a write. No performance guarantee is inferred from the synthetic test.

## Local acceptance evidence

Core base `f9017976f653651406267cc7ad51a50ae6ff2cf1` with this branch's code, Java 25. Local core SHA-256 `6a9fe7cd002ac2ed0b1d6e435e4dde1b904f36e0d780283f778a59c9fc7210d9`. Local Networks SHA-256 `0ac410a2e34476fe63bbe2da2a46d5378efdd37e19469602fee8fe05c30722fd`.

- Paper 26.3 build 277 and 26.4 build 64 each passed 43 initial and 15 restart checks in disposable servers. Each actual auto command repaired two eligible barrel items with zero failures. The unstable owner and unrelated diamonds stayed protected. Tests also covered changing slots, ownership loss, failed journal writes, receipt reuse and invalid metadata.
- A separate Paper 26.4 build 64 run with two non-operator protocol clients checked one portable item per player inventory and Ender Chest, plus the barrel. Six eligible owners were repaired, six exact originals were found in the journal, and all were verified after reconnecting to a fresh JVM.
- These tests used synthetic data and did not load any production world. No client rendering, live TPS, full addon matrix or offline migration was established.
