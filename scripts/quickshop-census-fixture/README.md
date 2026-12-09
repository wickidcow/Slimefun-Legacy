# Disposable QuickShop census probe (unqualified native fixture)

Use only on an isolated, backed-up Paper 26.3 test clone with the exact
QuickShop-Hikari 6.3.0.4 binary. Never distribute this as part of Slimefun or
install it on production. Confirm shop/economy connections are isolated and
corrupt-record deletion is disabled before boot.

The probe reads only the two public manager collections and stable long IDs
on the primary thread. It rejects duplicate, nonpositive, oversized or
inconsistent captures, and repeats both observations. No world/chunk,
inventory, matcher, database or provider mutation/access is performed.
The provider itself creates the entire registered list copy before we can
check its size; this is not a streaming or strictly time-bounded API.
Two equal observations are not a lock or generation/epoch guarantee:
quiesce trades, shop creation/removal and asynchronous provider changes
independently. Loaded shop flags do not prove chunk residency.

Local helper controls (Java 21 or newer):
```sh
javac -Xlint:all -Werror QuickShopCensusSnapshot.java QuickShopCensusSnapshotTest.java
java -ea QuickShopCensusSnapshotTest
```

Proposed native build using Java 25 and the exact resolved Paper 26.3 API
compile classpath (including its dependencies). The operator must supply
and verify this classpath; no native compile or execution claimed here.
```sh
mkdir -p classes
javac -cp "$PAPER_API_CLASSPATH" -d classes QuickShopCensusSnapshot.java QuickShopCensusProbe.java
jar --create --file QuickShopCensusProbe.jar -C classes . plugin.yml
```

Install only the fixture jar on the stopped clone. After boot and independent
quiescence, run `sflqscensus` from the local server console. The output is
a new private JSON file in the fixture data directory. Repeat independently
before a normal stop and a consistent snapshot of the actual database backend.
Official QuickShop-Hikari 6.3.0.4 defaults to local H2 and also supports MySQL;
neither backend has a persisted-store adapter in the current Python comparator.
For these backends, supply only the captured runtime JSON to the comparator:
`total_coverage` remains `UNVERIFIED` and `migration_verified` remains false.
Its optional `--stopped-sqlite-copy` argument is only for independently verified
compatible SQLite snapshots, including the synthetic SQLite fixtures; do not
pass the H2 store or a MySQL dump to it. Keep these files out
of public CI artifacts and protect the directory with private permissions.
Run the parent census comparator as described in
[the census instructions](../../docs/v84-quickshop-census.md).
World/provider availability lists are deliberately omitted; do not infer
availability from registered shops. A successful probe is CENSUS_ONLY,
not migration or transaction proof.

Exact upstream tag: ShopManager blob f869fd2409ed6275f0bdda50824ad4c92f6e7c18
(List getAllShops, Set getLoadedShops); ShopMeta blob
2a487b968dcef580c16ed05b2a72b3e036cab100 (long getShopId, -1 during
creation); AbstractShopManager blob dfab0df076e16970faf8f26fc6f3171de2513d78
(registered list copy and live loaded set). Exact binary ABI and native
capture, source/JAR hashes, restart, persistence and non-op trade acceptance
are still required. No release or Albion acceptance implication.
