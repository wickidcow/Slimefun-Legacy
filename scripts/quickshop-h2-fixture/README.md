# QuickShop H2 denominator producer — trusted fixtures only

This tooling implements the missing JDBC producer for the reviewed QuickShop-Hikari
6.3.0.4 / schema 21 / H2 2.1.214 profile. It creates an actual bounded projection of
all parent IDs/data pointers and mapped LEFT JOIN rows. The existing independent
projection and snapshot validators check its output and inputs.

**It is not an operational census adapter.** No independently enforced process and
filesystem isolation profile has been implemented. The ordinary entry point
`python scripts/quickshop_h2_census.py` always refuses with
`NO_QUALIFIED_PROCESS_ISOLATION_PROFILE`; there is no flag that waives this boundary.
The importable `produce_fixture` function is only for explicitly trusted, normally
stopped test fixtures. Neither the fixture API nor the Java helper should be run on
an operator store or untrusted database. A hash or fresh directory cannot establish
writer exclusion, origin, sandboxing, or alignment with a runtime capture.

Every result keeps `os_isolation_guarantee`, `epoch_verified`, and
`migration_verified` false, and `total_coverage` remains `UNVERIFIED`.
`FIXTURE_PRODUCER_PASS` describes only the bounded fixture producer checks.
`operational_acceptance` remains `REFUSED_UNQUALIFIED_ISOLATION`, including on pass.

## Fixed reader contract

The child receives a copied `snapshot.zip`, copied checksum-pinned H2 JAR, compiled
reader classes, and two SHA-256 arguments. It receives no original store path,
arbitrary SQL, URL, table prefix, connection property or production credential.
Its internally assembled URL is:

```text
jdbc:h2:zip:<controlled-absolute-path>/snapshot.zip!/shops;MODE=MYSQL;IFEXISTS=TRUE;ACCESS_MODE_DATA=r;AUTO_SERVER=FALSE;TRACE_LEVEL_FILE=0;TRACE_LEVEL_SYSTEM_OUT=0
```

The absolute path uses a deliberately narrow POSIX character profile that excludes
URL/property delimiters. `MODE=MYSQL` is explicit connection state; it is not
inferred from a persisted setting. The helper checks engine read-only status before
and after SELECTs and does not call `setReadOnly`, initialization, maintenance,
upgrade, backup, compaction, or repair methods. The reader loads H2 only, not Bukkit,
QuickShop or Hikari.

| Check | Required profile |
| --- | --- |
| H2 driver bytes | 2,543,012; SHA-256 `d623cdc0f61d218cf549a8d09f1c391ff91096116b22e2475475fce4fbe72bd0` |
| Driver and engine version | `2.1.214 (2022-06-13)` |
| Catalog / schemas | `SHOPS`; exactly `PUBLIC` and `INFORMATION_SCHEMA` |
| Public tables | Exact 12 table identities from the retained native empty store |
| Table implementations | `BASE TABLE`, `CACHED`, `org.h2.mvstore.db.MVTable`, null commit action |
| Denominator tables | Exact four-table column/type/size/nullability/identity/generated and primary-key fingerprint |
| Fingerprint | `f84e9a6006b7efaaeb3e1428392ceb4da229084ffbceb0963dce7ac91391d733` |
| Primary keys | `DATA(ID)`, `SHOPS(ID)`, `SHOP_MAP(WORLD,X,Y,Z)`, `METADATA(KEY)` |
| Secondary indexes | Nonunique ascending `DATA(OWNER)`, `SHOPS(DATA)`, `SHOP_MAP(SHOP)`; exact source names, no filter |
| Other constraints | Only the expected primary-key constraint on each denominator table |
| Metadata version | Exactly one `database_version` value equal to `21` |

The reader rejects visible public routines, triggers, domains, synonyms, constants,
and explicit sequences. These are post-open fixed-profile checks, not an
adversarial database sandbox. In this H2 build, `BASE TABLE` alone also includes
linked/custom implementations, so storage type and class are checked separately.
The `ROUTINES` view may omit a function alias whose method loading failed, and H2
can process stored metadata before a JDBC connection returns. A zero routine count
does not prove absence of every executable database object. The other eight tables'
row contents/default expressions are not part of this denominator projection.

The normalized index check excludes generated primary-index names, index row order,
cardinality and page statistics; it retains exact secondary names, uniqueness,
ordered columns, ascending direction and null filter. The newly measured empty
fixture index fingerprint is
`d2a936f02386efa2248698220497d00135c2db09c3ef4ea2fa411535df230ac5`.

## Projection and refusal

Private protocol output is exactly:

```json
{
  "format": "hikari-6.3.0.4-h2-schema21-projection-v1",
  "parents": [["1", "7"]],
  "mapped": [["1", "world", "1", "7", "vanilla"]]
}
```

The all-parent query LEFT JOINs `DATA` so a dangling pointer on an **unmapped**
parent is also visible. The mapped query LEFT JOINs both parents and data. Missing
parents/data, duplicate mappings, contradictory pointers, invalid provider/world
keys, or nonpositive IDs refuse the whole producer result. A missing row is never
discarded through an INNER JOIN or reported as a complete denominator. The older
projection validator intentionally supports missing-row observations; this
producer applies the stricter agreed refusal contract before successful output.

IDs are exact positive Java-long decimal strings, never floating-point JSON
numbers. The observed schema's ID/pointer columns are specifically INTEGER, so
valid JDBC controls cover `2147483647`. Changing a column to BIGINT to store
`9007199254740993` is an unsupported schema and refuses. Separate existing protocol
tests cover the full positive Java-long range without claiming that schema variant
is supported by this reader.

| Bound | Limit |
| --- | ---: |
| Stopped store | 256 MiB |
| Snapshot | Single conventional unencrypted ZIP_STORED `shops.mv.db` member; bounded central directory |
| All-parent and mapped queries | 100,000 rows each, request one extra and refuse excess |
| World/provider key | 255 characters; no NUL or malformed surrogate encoding |
| Private projection | 32 MiB UTF-8; incomplete pending output is never accepted |
| Metadata | 8 schemas, 64 tables/columns, 8 PK positions, 32 index-column rows per table |
| JDBC query timeout | 5 seconds, configured on fixed statements |
| Outer reader/compiler deadline | At most 30 seconds each; a tighter fixture watchdog is allowed |
| Reader/compiler Java heap | 128 MiB each; reader additionally caps metaspace/code cache |
| Each captured process log | 65,536 bytes; excess terminates/refuses |

The heap flags are not an OS-wide memory limit. The outer watchdog bounds connection
and I/O as well as queries; the JDBC timeout alone cannot do so. A timeout or output
overflow kills the launched process group, records termination, and refuses.
Source/snapshot verification runs again after success or failure. Unexpected child
files, changed input bytes or unavailable final identity confirmation invalidate
acceptance. A late refusal removes the accepted denominator/projection fields but
retains the child's unaccepted forensic receipt.

## Local qualification

`produce_fixture` requires a fresh private scratch directory outside this checkout
and the input directories. It records the chosen `java`, `javac`, release-file,
reader-source and compiled-class identities. The H2 binary is enforced against the
constant pin; JDK identities are observed, not silently treated as an enforced
portable toolchain profile. The local qualification uses the available pinned
JDK 25 and compiles with `--release 21 -Xlint:all -Werror`.

The test factory copies only the independently pinned empty ZIP, then creates
separate bounded synthetic stores. Its fixed scenarios contain no owner data,
arbitrary SQL, aliases, executable functions or network database URLs. No database
bytes or runtime outputs belong in Git.

Run with explicit private fixture inputs and a fresh evidence directory:

```bash
PYTHONDONTWRITEBYTECODE=1 \
QUICKSHOP_H2_TEST_JAR=/private/fixtures/h2-2.1.214.jar \
QUICKSHOP_H2_TEST_JAVA_HOME=/private/toolchains/jdk-25 \
QUICKSHOP_H2_TEST_TEMPLATE_ZIP=/private/fixtures/empty-h2.zip \
QUICKSHOP_H2_TEST_WORK=/private/evidence/fresh-h2-controls \
python -m unittest discover -s scripts -p 'test_quickshop_h2*.py' -v
```

The required empty template is 61,560 bytes, SHA-256
`ef831800368dacaf31d92259a8dbb65850d681e86476db2ed6de81ee5e9187e8`;
its 61,440-byte payload is SHA-256
`52f910534e063a4c10ec35aba6b0c92553fddcedf80cf46af4bbcab3db74075c`.
With no fixture environment, the JDBC class is explicitly skipped; such a run is
not actual JDBC qualification. Partially supplied fixture inputs fail.

Controls exercise shared pointers across mapped/unmapped parents, union counts,
exact integer strings, missing relationships, invalid IDs/keys, schema/key/index/
constraint mismatches, both row limits, actual output overflow, actual watchdog
termination, and a modeled final-verifier refusal after real reader success.
The existing 17 projection and 17 snapshot controls remain unchanged.

## Source evidence and remaining acceptance

The column profile and initial empty provenance are in
`docs/v84-quickshop-h2-denominator-design.md` and
`docs/v84-quickshop-h2-sources.json`, based on QuickShop source
`7c75feea625d45cf20f77683e8182f54e4af1539` and H2 source
`1ba3590b5d29581a14b018b966e5da0a8ff2994c`.
The producer uses the unchanged validators introduced by detached commits
`8fffaddcd75fb553ec03d38445363a00016e3039` and
`40ec78a84fc1a4a2b8e198c966bd30e637c5835d`.

Additional exact H2 source supporting the table/index and post-open limitations:

- [Table classification](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/table/Table.java)
- [Information-schema metadata](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/table/InformationSchemaTable.java)
- [JDBC metadata/index behavior](https://github.com/h2database/h2database/blob/1ba3590b5d29581a14b018b966e5da0a8ff2994c/h2/src/main/org/h2/jdbc/meta/DatabaseMetaLocal.java)

Independent stopped custody, enforced process/filesystem/network isolation and an
aligned native runtime epoch remain prerequisites for any operational denominator
comparison. Physical/shop migration, stock/economy behavior, owner permissions,
Windows qualification, restart recovery and release acceptance remain separate.
