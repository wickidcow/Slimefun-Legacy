# Proposed read-only QuickShop H2 denominator

## Status and decision

**No reusable H2 adapter has been implemented or qualified.** The initial
design review and checkpoint `9275acadb48dc2f9f89d2a66325ea5d2ead2275a` opened
no JDBC connection. The separate empty ZIP experiments recorded in section 9
followed that checkpoint; their bounded results do not qualify the proposed
adapter, nonempty records, a matched census, migration or release acceptance.

A future denominator reader should be a small standalone process using the
exact H2 driver already loaded by the pinned official QuickShop binary. It
should read a separately verified, immutable snapshot of a normally stopped
store and return a bounded private record projection for the existing census
comparison. It must not load QuickShop, construct its database helper, initialize
tables, invoke maintenance, or contact a running server.

The first supported profile should be explicit: official QuickShop-Hikari
6.3.0.4, its reviewed schema version 21, and H2 2.1.214. Other versions,
backends, unexpected schemas and unverifiable snapshot provenance should
refuse. This is a census design, not a migration adapter.

## 1. Observed identity and source evidence

On **2026-12-09**, the official QuickShop `6.3.0.4` tag was reviewed at
commit `7c75feea625d45cf20f77683e8182f54e4af1539`; the official H2
`version-2.1.214` tag was reviewed at
`1ba3590b5d29581a14b018b966e5da0a8ff2994c`. These are dated tag resolutions;
all source references below use the immutable commits.
Seventeen relevant source files were retrieved at those immutable commits and
checked against their Git blob IDs and SHA-256 hashes. The
[reviewed source manifest](v84-quickshop-h2-sources.json) records the review
date, tag resolutions, and each immutable URL, commit, blob, size and SHA-256.

| Evidence | Identity |
| --- | --- |
| Official QuickShop 6.3.0.4 binary | SHA-256 `ce1e36d4bd6081b1258a9943ed28416b3e26c3bf0bbca6ec69cf0a397e320b5d` |
| Official Maven Central H2 2.1.214 binary, independently downloaded and byte-identical to native driver | SHA-256 `d623cdc0f61d218cf549a8d09f1c391ff91096116b22e2475475fce4fbe72bd0`, 2,543,012 bytes |
| `DataTables.java` source | Git blob `d1c3a6b13bfaa575e9b77ea68d5b1672175ec909`; SHA-256 `2d29fd6b66f611f394b4d347a1f9e1a407cf3dae7b15855a6255cfae29690a2a` |
| `SimpleDatabaseHelperV2.java` source | Git blob `fc69b45ed2a2c545732ae479f4e48896e1918008`; SHA-256 `4b996bc0e36621ad68f703d43bd21c774e786f0c85b969083f9feb09f5b75bb1` |
| `QuickShop.java` source | Git blob `a709c37764e620964a9dd4da0acf68cdd5eee755`; SHA-256 `4697b37958a217bb137c1cbdd58c26e6b7efc2715215c6acb68d582a1aaa8a35` |
| `DataTables.class` in official QuickShop binary | SHA-256 `6161f4c0f94509e03b6a65e61a735f8d56fbf2415dc051a00c4f0810b1f6825e` |
| `SimpleDatabaseHelperV2.class` in official binary | SHA-256 `cf83a1feab7d5a3f58f61b0de567e9af7fc7406eab1f25d696acd881b2c1d136` |

The upstream source configuration and library list match the corresponding
official JAR resources after CRLF/LF normalization. Their byte differences
were preserved and reported, not treated as exact byte equality. Selected
database initialization and prefix behavior were also checked with `javap`
against the official binary. This is source/binary cross-checking, not a claim
that the full QuickShop binary was independently rebuilt.

Primary sources:

- [QuickShop backend initialization and prefix](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/7c75feea625d45cf20f77683e8182f54e4af1539/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/QuickShop.java)
- [QuickShop table definitions](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/7c75feea625d45cf20f77683e8182f54e4af1539/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/database/DataTables.java)
- [QuickShop database helper and schema upgrades](https://github.com/QuickShop-Community/QuickShop-Hikari/blob/7c75feea625d45cf20f77683e8182f54e4af1539/quickshop-bukkit/src/main/java/com/ghostchu/quickshop/database/SimpleDatabaseHelperV2.java)
- [H2 connection read-only and timeout implementation](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/jdbc/JdbcConnection.java)
- [H2 engine open behavior](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/engine/Engine.java)
- [H2 database open/close and temporary-file handling](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/engine/Database.java)
- [H2 mode command implementation](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/command/dml/Set.java)
- [H2 2.1.214 documented read-only and ZIP database modes](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/docsrc/html/features.html)

## 2. What the already stopped local fixture establishes

The disposable empty fixture reviewed on **2026-12-09** used official Paper
26.3/273, official QuickShop 6.3.0.4, and Java 25. Its unchanged native census
probe came from Slimefun source commit
`99002953e4e2d6159dba00210ebed80af679cb02`, with probe JAR SHA-256
`420f315f50e4a759f4bfd7ec2f8299afa5ba87565b74f4d8471d6fc826e085c4`.
Two normal shutdowns and four successful runtime-only captures were recorded
in the retained native receipt, SHA-256
`50106e97a00ce2dd06015cd755c7ccd55516c2b4e70a5b5fa9c9ca90619ac504`.
This dated fixture evidence does not qualify another source revision or a
release candidate.

The fixture's retained local H2 store, `shops.mv.db`, was independently
rehashed without opening a database connection. It was 61,440 bytes with
SHA-256
`52f910534e063a4c10ec35aba6b0c92553fddcedf80cf46af4bbcab3db74075c`.
The retained provider directory contains no `shops.lock.db` or matching
temporary/trace database file. The source configuration was unchanged across
both boots. Startup logs report database version 21 and zero loaded shop rows.

At the initial design checkpoint these were file/log observations, with no
independent database denominator or catalog fingerprint. Section 9 records
the later observations from separate ZIP copies. The retained original store
was never opened through JDBC.

## 3. Schema and API conclusions

QuickShop uses an embedded H2 file at `shops` with MySQL compatibility mode.
Its `dbPrefix` starts empty; only the MySQL branch reads `database.prefix`.
Therefore the configured `qs_` value must not be assumed to describe the H2
tables. A future reader should require an explicit backend/profile and resolve
the exact catalog identifiers from validated metadata. It should not guess
prefixes or scan unrelated schemas looking for a plausible match.

Relevant logical schema from the exact source:

| Logical table | Minimal fields | Role |
| --- | --- | --- |
| `metadata` | `key`, `value`; key `database_version` | Require one valid schema version 21 record |
| `shop_map` | `shop`, `world` | Persisted mapping denominator; composite location primary key is `world,x,y,z`, with an index on `shop` |
| `shops` | `id`, `data` | Stable shop parent and selected data record; primary identity and data index |
| `data` | `id`, `inv_wrapper` | Existence of the selected data record and inventory-provider key |

Do not read item encodings, owners, prices, stock, inventory symbol links,
coordinates, purchase logs or transaction history for this denominator. The
source permits many historical data rows; those rows are not all active shops.

The census relationship is `shop_map.shop -> shops.id -> data.id`. Start from
the mapping table with LEFT JOINs so missing parents/data remain observable.
Read all parent IDs and selected data-row pointers separately, under the same
bounds, including unmapped parents. This supports the parent-union and shared
pointer counts described below; unmapped parents are not assumed to be active
shops or deletion candidates.

QuickShop's normal `listShops` query starts with INNER JOINs, reads broad row
data and can return only successfully assembled records. Its database-helper
constructor calls table creation, column upgrades and version checks. Neither
is an appropriate independent, read-only denominator source.

Section 9 records actual column types, identifier casing and primary keys
from one empty snapshot. A reusable profile still needs independent schema,
index and nonempty qualification. MySQL-style source declarations alone do
not establish the normalized H2 catalog representation.

## 4. Proposed snapshot and process boundary

1. Require independent evidence that the clone and its database are stopped
   normally, all provider connections are closed, and no writer can resume.
   Bind that evidence to the exact runtime capture hashes and a documented
   quiescence boundary. Equal repeated captures are not an epoch or lock.
2. Validate a regular, nonsymlink source file and permitted snapshot manifest.
   Record size/hash before and after copying. Refuse a missing file, unexpected
   store companions, active lock, changing hash/size, unsupported encryption,
   or unverifiable provenance. Do not remove sidecars or repair an input to
   make it acceptable.
3. Preserve the source directory untouched. Create a separate snapshot with
   a controlled basename in a fresh private directory. Prefer qualifying H2's
   documented read-only ZIP form first: a bounded archive with exactly one
   `shops.mv.db` entry whose bytes/hash equal the stopped source. The ZIP is a
   byte container, not a SQL export, conversion or recreated schema. Check ZIP
   size/entry/CRC bounds before opening. Do not run defragmentation or any
   maintenance command to improve its performance.
4. Execute only the small reader and checksum-pinned H2 JAR in a separate,
   resource-bounded process with no network or production credentials. Enforce
   read-only access to the snapshot and no access to the original store. Keep
   an isolated writable temporary/output directory if the runtime needs one.
   If the intended filesystem/process isolation cannot be enforced, refuse
   that profile rather than presenting it as qualified.
5. Hash the source, snapshot and output again after the process exits. An
   unexpected source/snapshot change or companion file invalidates the result,
   even if queries appeared successful.

The ZIP route has only the bounded empty experiment in section 9; the broader
profile still requires qualification before adoption. Its random-access
behavior can be slower than ordinary files. A later normal-file snapshot
profile would need independent immutable-filesystem qualification; it must
never fall back to opening the retained provider directory.

## 5. Actual read-only connection requirements

Use a fixed, internally assembled local snapshot URL. H2 `ACCESS_MODE_DATA=r`
must be present and `IFEXISTS=TRUE` must prevent accidentally creating an empty
database. Keep automatic server mode off, disable trace-file output, and allow
no arbitrary URL properties or initialization commands. Confirm the exact
driver/product version and `Connection.isReadOnly()` before reading rows.
Specify `MODE=MYSQL` in the reviewed fixed URL, matching QuickShop's explicit
H2 connection configuration. Record the observed active mode before applying
its strict MySQL guard. It is connection/database-object state, not a persisted
schema marker: H2 initializes REGULAR, consumes an optional connection `MODE`
property, and its `Set.MODE` branch only calls the in-memory mode setter.
The original requirement to infer MySQL mode from the reopened snapshot was
incorrect. Do not issue SQL `SET MODE`, accept caller-supplied mode properties,
or change a guard dynamically to clear a refusal.

`Connection.setReadOnly(true)` is insufficient: H2 2.1.214's implementation
ignores that setter. H2 also calls temporary-file cleanup on open/close, so a
read-only data mode is not a guarantee that an adjacent writable directory
will be untouched. The independent snapshot/process boundary is required.

Do not call QuickShop initialization, Hikari pool initialization, schema
creation/upgrade, backup/export tools, recovery, compaction, shutdown commands,
maintenance APIs or any arbitrary SQL supplied by a caller. A standalone
reader needs JDBC and the pinned H2 driver, not Bukkit or QuickShop classes.

## 6. Bounded projection and validation

Before the main projection, validate exactly the permitted catalog/schema and
base tables. Reject views, linked/custom tables, ambiguous names, missing keys,
unsupported generated expressions or an unexpected schema version. Compare a
normalized metadata fingerprint with the separately reviewed profile. Retain
the fingerprint and relevant column/key metadata privately in the receipt.

The planned mapping projection contains only the stable shop ID, a bounded
world key, parent/data existence, and a bounded provider key. The second
projection contains each unique parent ID and its selected data-row pointer,
including parents absent from `shop_map`. Validate both IDs and pointers as
positive Java-long values; refuse null, fractional, nonpositive or overflowing
pointers. Count repeated pointers across all parents before filtering by
mapping or runtime registration. Use metadata-verified quoted identifiers;
validate an explicit prefix against the existing strict identifier policy.
Bind data parameters and keep the SQL text fixed.

Initial bounds should match the current Python census contract: at most
100,000 mapped rows and 100,000 parent IDs, Java-positive-long IDs only,
world/provider keys at most 255 characters, and no duplicate stable mapping
IDs. Request one extra row/string character to detect excess, then refuse
rather than truncate, coerce, deduplicate or report a partial success.
Multiple mapped locations for one stable ID need separate schema/behavior
review before any more permissive policy is considered.

Bound connection time, each query, total process wall time, heap, snapshot
size, private result bytes and metadata rows explicitly. A row LIMIT alone
does not bound join work, startup or I/O. Use JDBC query timeout plus an outer
process watchdog; H2 implements that timeout as a session setting, and it
does not replace the external deadline. Initial values should be documented
in the implementation proposal and qualified on synthetic controls before
being used with owner data. Do not silently raise them on failure.

Return exact integer IDs as decimal strings in the private bounded protocol;
do not pass IDs through floating-point JSON or log raw SQL errors/records.
Public output contains counts and coarse refusal reasons only. Existing
Python validation should still independently check the helper's complete
output before comparing it with the native runtime JSON.

## 7. Outcome and refusal semantics

The native runtime report remains valid independently, with
`total_coverage: UNVERIFIED` when no qualified denominator is available. A
failed H2 comparison must return failure plus UNVERIFIED, never empty persisted
counts, a partial CENSUS_ONLY result, or a fallback to a live provider.

On a fully qualified stopped snapshot, let M be mapped IDs and P all parent
IDs. Keep `persisted_mapped`, `persisted_registered`, `persisted_loaded` and
`persisted_unrepresented` mapped-only. Report the size of M union P as
`persisted_id_union`, and the union IDs absent from runtime registration as
`persisted_total_unrepresented`. Split P minus M into
`persisted_unmapped_registered` and `persisted_unmapped_unrepresented`;
`registered_not_persisted` excludes IDs present in either M or P.

For all parent IDs whose data pointer is used by multiple parents, report
`persisted_shared_pointer_parents`, plus its registered and unmapped subsets
as `persisted_shared_pointer_registered` and
`persisted_shared_pointer_unmapped`. These count parent IDs, not pointer
groups. A shared pointer may reference no data row; it proves neither shared
physical stock nor migration safety.

Retain missing-parent/data and unavailable-world/provider classifications.
Missing availability evidence leaves the cause unknown. A saved record absent
from registration is not a registered unloaded shop.

Even a complete persisted snapshot count does not prove that its records and
the runtime capture describe the same epoch. If that relationship is not
independently established, report the standalone snapshot census separately
and keep combined total coverage UNVERIFIED. Only the documented fully
qualified comparison may report CENSUS_ONLY. `migration_verified` stays false
in every outcome; no census result authorizes mutation or a release.

Refuse at least: mismatched plugin/driver/helper/snapshot hashes; missing or
changing source; active/uncertain writer state; unsupported backend/version or
schema; wrong metadata version; ambiguous prefix/case/schema; missing base
tables/columns/keys; duplicate/nonpositive/overflow/fractional IDs; oversized
input/output; null/oversized required keys; timeout; incomplete output; lost
read-only status; unexpected file changes; or unverified capture/snapshot
alignment. Do not expose raw provider exceptions or private identifiers.

## 8. Proposed adapter qualification sequence

The one-off empty experiments below do not implement or qualify this sequence.

1. Add a focused reader and protocol in an independent change, with explicit
   compile/runtime/source pins. Keep existing SQLite behavior separate.
2. Qualify the adapter's own read-only opening, metadata and parent-pointer
   projection on a byte-identical snapshot of the stopped empty fixture.
   The one-off measured zeros below are not a test of that future adapter.
3. In separately created synthetic stores, exercise nonempty IDs, maximum
   Java-long precision, unloaded runtime shops, missing parents/data, unmapped
   parents, duplicate mappings, invalid IDs, version/type/prefix mismatches,
   oversize inputs, timeout, active-lock refusal, incomplete output and hash
   changes. Verify neither source nor immutable snapshot changes on success
   or refusal. These fixture creations are future test work, not performed
   here.
4. Independently review the schema fingerprint, bounds, all paths that can
   open a database, refusal behavior and source-pinned native receipts.
5. Only then consider a properly stopped, independently isolated owner clone
   with an established capture/snapshot epoch. Keep real migration, stock,
   non-op economy transactions and Albion acceptance as separate gates.

## 9. Dated empty ZIP experiments and mode correction (2026-12-09)

Two separately authorized experiments used fresh single-entry ZIP copies of
the same trusted, normally stopped empty fixture. The first result was
preserved unchanged. Source review of H2 `Set.java`, blob
`d0020a7307089c39ed71ef5f30350b5dbbfceb05`, SHA-256
`9b46d853a2058967649a2b9bd903acd3edcdd7eb38d8365fa691d0f09f32c426`,
confirmed the mode-state correction above. The second reader changed only
its fixed snapshot path, the internally specified `MODE=MYSQL`, and reporting
the observed active mode before the unchanged strict guard. All other
read-only, identity, schema and bounds checks were retained.

| Experiment | Result | Evidence |
| --- | --- | --- |
| First ZIP URL without explicit mode | Refused at its MySQL-mode guard; exit 1 in 0.500 seconds | Receipt SHA-256 `f46cc20f397a6cd2a9c3d97da08527b9eeff231531f74645321b232acf1ea748` |
| Fresh ZIP URL with fixed `MODE=MYSQL` | Empty ZIP-profile checks passed; exit 0 in 0.451 seconds | Receipt SHA-256 `c88cb3c6d9912ed81dd1cdf6a587a076cfdf4dd75f679a404302331927a1486a` |

The first attempt verified read-only access and driver version, then stopped
before catalog, schema and count checks. Its exact mode string was not
retained; no specific returned value is claimed. The corrected attempt
observed `MySQL`, driver/product `2.1.214 (2022-06-13)`, read-only engine state
before and after, catalog `SHOPS`, schema `PUBLIC`, twelve base tables, and
database version `21`. Required column and primary-key metadata passed.

The corrected attempt executed eight fixed bounded SELECT statements and
measured zero mapped rows, shop parents, data rows, LEFT JOIN rows, parent-ID
rows and unmapped-parent rows. Its parent query selected **IDs only**. It did
not execute the prospective parent `(id, data pointer)` projection or qualify
shared-pointer, parent-union or nonempty census behavior. The observed
four-table metadata fingerprint was
`f84e9a6006b7efaaeb3e1428392ceb4da229084ffbceb0963dce7ac91391d733`;
it is evidence from this empty fixture, not an adopted universal schema profile.

The stopped store and each ZIP entry retained SHA-256
`52f910534e063a4c10ec35aba6b0c92553fddcedf80cf46af4bbcab3db74075c`.
The single-entry ZIP retained SHA-256
`ef831800368dacaf31d92259a8dbb65850d681e86476db2ed6de81ee5e9187e8`.
Both source/snapshot directory inventories were unchanged, including all 130
entries in the original provider directory. The original path was never
passed to either JDBC child. Independent verification of the corrected
receipt, source/class/driver hashes, SQL, ZIP CRC/content and before/after
inventories is recorded in verification receipt SHA-256
`cc8138e80a5ad1cf3ca0537d2321d29b006a2ff1c65ddb6453aaf2f6a11606a2`.

Each child had a 128 MiB heap, 32 MiB direct-memory cap, 30-second process
deadline, five-second query timeout and 32 KiB combined-output bound. These
limits were not stress-tested. No caller-authored SQL SET, DDL, explicit
transaction, maintenance, provider initialization, mutation or network
connection was requested. JDBC timeout/read-only APIs retain their own
session operations. There was no normal-file fallback or further attempt.

These experiments do not establish OS isolation, nonempty validation,
capture/snapshot epoch alignment, matched-census acceptance, migration or
release qualification. The earlier native runtime captures remain runtime-only
with total coverage UNVERIFIED. The proposed reusable H2 adapter and its
remaining qualification gates are still open.
