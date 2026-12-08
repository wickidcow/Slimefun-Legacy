# v84 numeric refresh: persisted owner-ID boundary (staged, not qualified)

This is a dependency of the owner-aware numeric refresh, not a complete private
storage migration. Based on core #744 at 477e3cf268fbc338a7250e76e6fb233c87687172.

## Storage primitive

`PersistedItemStorageMaintenance.snapshotOwned()` reads each unloaded inventory
row together with its persisted parent Slimefun ID under the same idle read/write
gates. The block and universal namespaces are separate. Missing, malformed and
duplicate parent records remain visible as unresolved owners. The new
`rewriteOwned()` rejects unknown owners at request construction and rechecks
the exact parent ID, original inventory bytes and unloaded ownership in the
existing gated rewrite, retaining the original rollback behavior. Older
`snapshot()` and `rewrite()` callers retain their behavior and descriptors.

This is an owner-*type* binding, not a generation token. It is not permission
to treat a private ledger/cache as an ordinary inventory. It does not claim
to identify a same-ID recreation with identical persisted bytes.

## Required integration before merging #744

- Numeric refresh must use the owned snapshot and rewrite path. Resolve exact
  owner IDs against qualified owner policies, defer unknown/unregistered and
  addon-owned private groups. Do not silently continue the generic row write.
- Loaded, deferred chunk-load, physical tile and inventory-open paths must
  enforce the same exclusions on the correct owner immediately before mutation.
  A locationless addon GUI is not an ordinary owned inventory.
- Preserve legacy install/uninstall behavior and old APIs. Keep the original
  native migration gates; seed actual universal parent records in new tests.
- Coordinate a journaled owner preparation/commit boundary for IE2, Networks
  and Fluffy, including occupied physical outputs, private template and cache,
  reserve/ledger, restart, failure rollback and exact before-images. Portable
  nested PDC storage needs its actual codec owner. Cargo filter invalidation
  must retain whitelist/blacklist and other configuration.
- Do not merge or release until the integrated batch has passed exact-head
  regression and native tests. This isolated branch does not modify #744
  or invalidate the existing bundle retry or native evidence.

The staged test cases cover owner replacement with identical inventory bytes,
missing/blank/duplicate parents, block/universal scope distinction, newly
loaded ownership, changed bytes, duplicate requests, busy gates and rollback.
No actual Gradle or native test result is claimed here.
