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

## Staged generic traversal integration

The numeric executor now gates live inventory traversal at the common executor
boundary (including explicit block/universal targets and actual menu holders).
For persisted rows it uses the new owned snapshot/rewrite APIs. Saved owner ID
changes and missing/ambiguous parents are rejected. Existing install/uninstall
paths do not use this additional policy.

The initial conservative policy defers IE2 StorageUnit, Fluffy Barrel (including
MiniBarrel), all Networks/NetworksExpansion implementation hierarchies, and
filtered Cargo nodes. Unknown or disabled registered owners and locationless
Slimefun virtual holders without an owner also defer. It does not depend on a
private slot marker or mutate a known private template independently of its
buffers. Ordinary registered owners remain eligible; other addon-specific
caches still require audit. An ordinary physical container with no cached
Slimefun block record retains the existing traversal semantics.

The counters distinguish known owner-managed and unresolved owner encounters
(live inventory/row visits, not unique storage counts). Deferred menu handling
does not initiate an inventory save for unchanged numeric menus. Existing
numeric native fixture now includes a legitimate universal parent and a
parentless row that must remain unchanged across restart.

This staged protection deliberately does not claim repair of these deferred
owner-managed groups. It needs the owner-specific preparation/commit adapters,
exact paired producer and storage tests, and a fresh integrated build before
merge. Core #744's green head remains unchanged.

## IE2 positive-reserve group preparation (staged)

The new paired API checks the actual registered StorageUnit owner and exact
authoritative slot selection (private 13, input 10, output 16), loaded region,
positive ledger, private marker and cached identity. It prepares numeric-only
after-images using the active authorized plan, requires the resulting
occupied output to match the resulting cache, and journals all changed
before-images in a single forced append before returning the group. Unknown
input is retained, not treated as stored balance. Every component other than
the first numeric model value and every amount is compared. The owner still
must check the live slots and cache, publish the group with conditional
rollback, and confirm normal persistence/restart behavior. An empty/zero-balance
unit and portable nested storage are separate cases. No complete owner adapter
or production qualification is claimed by this staged core API.

## Operator guidance

The owner reported a general scan of 160,958 stacks (72,914 Slimefun), 9,252 inventories and 88 backpacks, 1,342 model candidates, zero repairs and 2,146 failures. Shutdown, pending writes and active machine health were clean. The summary does not identify the exceptions or unique affected items. Investigate matching console warnings before confirmation.

General Doctor status previously suggested `item-models repair confirm`, which removes eligible stale bundled numeric values when mappings are zero, not the v84 texture update. Staged messages now distinguish numeric refresh preview from stale-model removal, report owner deferrals separately, and request review and backup before confirmation. These are reporting changes only. Update the simple README in SlimefunRP-item-models-yml.zip after the paired migration has actually qualified.

## AlbionMC live scan findings

The deployed 0d7edb6 build reported 2,146 failures. The supplied warning log contained exactly 2,146 distinct deferred block locations, not 2,146 item exceptions. A later numeric preview identified 1,342 live/backpack and 273 unloaded-row candidates, with 173 protected model conflicts and no writes. Cold/lazy block data is normal for some blocks: the controller only eagerly loads items whose loadDataByDefault returns true. Actual reason counts were not recorded in that build. Do not infer that every deferred location is safe to load or rewrite. The staged numeric-only report now separates readiness deferrals from actual failures, records the reason, limits individual warnings to eight per server run, and prints the twelve most frequent conflict IDs. Existing install/uninstall reporting stays unchanged. All cached block records are still excluded from the persisted write lane; synchronous loadBlockData callers can bypass the tracked read executor, so loosening the persisted exclusion without a stronger owner boundary would be unsafe. This is a reporting improvement, not a completed solution for cold cached inventory migration or addon-managed stores. Native tests must cover the new counters and the remaining migration gap before release.

## Cold cached inventory continuation

A second root cause of incomplete coverage is the all-or-nothing deferred chunk listener: a single lazy block kept every other ready menu waiting. Numeric-only continuation now processes ready owner-validated menus in four-record slices, with no forced chunk/data loads or repeated cold-block polling. The normal successful block loader notifies Doctor after releasing its lock; a captured active numeric executor schedules the exact cached owner for the next region tick, rechecks ownership/readiness, journals model-only mutations and saves only changed menus. Reopened authoritative BlockMenus use the same save-aware path. Existing identity pack install/uninstall remains on its prior path. The new owned snapshot counts saved rows belonging to cold cached owners during the existing gated read, without handing those rows to the rewrite API; counts include empty row envelopes, not confirmed stacks. A unit fixture verifies that both old and owner-bound rewrite routes continue to exclude cached owners even when their data is not hydrated. The disposable native numeric fixture simulates one delayed normal block loader beside a ready real Electric Furnace and requires the ready peer to migrate before the cold record is hydrated, then verifies its ordinary load continuation and restart persistence. This fixture is synthetic delayed state, not proof that all addon lazy classes are covered. There is still no forced server-wide hydration, and cold records that never naturally load remain explicitly protected; universal and addon-private storage require their own qualification. Tests are staged, not yet run.

## Built-in Cargo filter owner (staged)

The two exact registered core implementations CARGO_NODE_INPUT and CARGO_NODE_OUTPUT_ADVANCED now have a live owner adapter. It validates the actual loaded cached menu, region and recovery guards, selects only nine documented filter slots, prepares detached journaled item changes, rechecks each slot and removes cached immutable ItemFilter snapshots before publication. All registered CargoNet instances are considered, including disconnected networks with retained snapshots, so an outstanding old callback cannot republish into the current cache entry. No filter configuration, topology or global matching semantics change. Unknown custom models remain unchanged. Other CargoNode implementations and all persisted filtered-Cargo rows remain owner-managed until the real menu loads; no private row bypass. The new native fixture exercises actual registered filter menus, a synthetic CargoNet snapshot for each filter type, stored model and quantity equality, custom-model preservation, filter flags, cached predicate behavior and restart persistence. This is not a connected transfer-network throughput proof. Also corrected the staged universal fixture to use the already qualified non-preset slot and preserve the expected Folia virtual-owner deferral; a registered universal inventory is not necessarily uncached after startup. No new native or compile result is claimed.

## Fluffy Barrel owner-group preparation (staged)

Reviewed the held Fluffy 26.2.27 integration source at 389d55d7011005032a14963e7a3634856ef22dac. Normal and Mini Barrels use a single integer-1 fluffykey template at slot 31, separate saved stored reserve, pending inputs 19/20 and already-debited outputs 24/25. Added a bounded core preparation API for those exact implementation classes and authoritative cached menu/region. Validate the marker, nonnegative reserve, each slot, normal model plan and all other metadata; prepare the five detached after-images and journal all changes in one forced append. Zero reserve with occupied output is eligible; missing/invalid private identity and incompatible outputs defer. Preserve unrelated inputs and never adjust reserve, capacity, trash or hologram flags. Recheck raw saved policy values and live slots after journaling. Generic traversal now protects the private fluffykey even if a template appears outside its normal menu. Existing generic owner exclusion remains in place. A core regression covers marker protection and refusal paths. The Fluffy ticker must still take its activeDeliveries guard, call the paired API, validate after-images independently, publish changed slots with verified conditional rollback, save and verify restart/display/transport behavior. This is not yet a finished addon adapter; no new CI, native or release result is claimed.

### IE2 zero-reserve preparation (staged)

The distinct optional `prepareIe2ZeroReserveTextureGroup(Location, ItemStack[], ItemStack)` API binds the exact loaded StorageUnit and menu, owner region, saved raw zero ledger, recovery/lock status, unchanged void policy and exact three actual slots. It returns [nullable cache, private template, input, output] only after journaling all changed slot originals and revalidating the owner. Existing cache and marker may migrate together only when the encoded template decodes to the same exact identity; null cache, empty/foreign icon and unknown custom physical models remain unchanged. Already-debited physical input/output are authorized independently, never credited to the ledger or used to invent a cache. The addon retains its guard, rollback and dirty-callback ownership. This does not establish native zero-reserve persistence or hard-crash atomicity; qualify with the exact staged IE2 paired candidate (including a viewer-cleared icon, custom output and refill/restart), plus nonnull matching and mismatched cache/template cases before release.

## Networks drawer handoff for v4.1.84

Core offers a one-shot callback for the registered Networks plugin on the primary
server thread. Folia and unregistered providers continue to defer. This interface
does not open the addon database or prove migration of existing drawers.

1. Before opening the drawer database for normal use, check
   `isNetworksMaintenancePending(Plugin)` and inspect the addon's own pending
   receipts. The hint covers a restart awaiting refresh and unresolved work.
   Neither the hint nor its absence permits a write. Keep unresolved storage
   sealed. For manual sync, the owner must arrange exclusive maintenance before
   the operator confirms the pass.
2. While isolated, call `registerNetworksDrawerMaintenance(Plugin, Consumer)`
   with a callback defined by the same Networks class loader. The callback
   receives a `NetworksDrawerGrant` only at the end of a confirmed numeric
   repair, after the loaded and persisted phases have succeeded. A scan,
   live repair, mere restart with an active checkpoint, or ordinary gameplay
   cannot issue the grant. If no callback arrives, preserve any existing receipt.
3. Return promptly from the callback. Prepare bounded batches of detached
   templates on the primary thread with
   `prepareNetworksDrawerTemplate(grant, before)`. A null result supplies
   no replacement. It can mean an unchanged model, an unsupported or
   protected record, a conflict, or loss of authorization. Check the grant
   again. Stop on authorization loss. Otherwise leave those bytes untouched
   and count the result separately as unapproved or deferred. A null result
   alone never proves that a row was current or migrated. For every proposed
   replacement, preserve the encoded quantity and all metadata except the
   approved first numeric model. The addon must independently validate the
   candidate, collision checks, exact original bytes and stock totals.
4. Keep JDBC on a worker. Hold the addon's exclusive database lease throughout.
   Pass the grant as a live `BooleanSupplier` and `grant.authorization()` as
   the stable receipt identifier. Check both authority and ownership at each
   transaction boundary. Persist before-images before mutation. Independently
   read back the committed data and resolve and archive the matching receipt
   under that lease before calling `grant.complete()`. Do not admit gameplay
   on uncertain commit, inconsistent state, timeout or failed verification.
5. For long reviews, the owner may call `grant.reportProgress(long completedBatches)`
   after each completed, lease-checked batch. Count from one across the entire pass,
   including comparison batches. Stop on false. Repeated or decreasing counts revoke
   the grant. Older bridges keep the original two-minute timeout. Polls, scheduled
   tasks and attempted writes never count as progress.
6. A report in the second minute of a two-minute window allows core to check the
   same live grant, pending marker, backup identity, registry and model policy again.
   Only a successful check before expiry opens another two-minute window. All work
   stops at ten minutes from dispatch even with progress. The limit leaves room
   for a large, tick-batched review while bounding a stuck maintenance pass.
   Keep checking the live grant and independent lease throughout. No report guarantees
   renewal. Completion still requires verified readback and marker retirement.
7. Close the grant on failure. Timeout, shutdown or owner loss ends authorization.
   A pending marker protects the checkpoint from replacement. Resume checks the
   original receipt before inventory work and refuses an overlapping live window.
   Review failures and use an explicit resume of the same operation for
   recovery with a new grant. A digest alone never permits replay. Only verified
   completion retires the marker and consumes the registration.
8. Hold the exclusive lease until `grant.isRetirementAcknowledged()` returns
   true. Check asynchronously with a bounded wait. Then independently verify
   the addon lifecycle, lease and receipts before admitting gameplay. This
   process-local signal never grants write authority or survives a restart.
   If the owner unregisters or shutdown wins after marker deletion, core
   attempts to restore the original pending receipt without replacing any
   other marker. If acknowledgement is missing, keep storage sealed and
   review the original receipt and checkpoint, even if no marker is present.
   A crash or I/O failure can interrupt recovery. Never infer permission to
   retry a transaction from the state of the marker.

The receipt ID is SHA-256 of UTF-8 text consisting of the domain
`slimefun:networks:drawers:v1`, canonical backup UUID, operation, and full
numeric fingerprint joined with LF and no trailing newline. Sync includes the
hash of configured assignments. The grant is scoped to a single in-memory pass
even when recovery requires the same receipt ID.
