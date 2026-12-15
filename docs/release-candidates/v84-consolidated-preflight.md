# v84 consolidated Doctor source preflight

## Verified result

[Run 49457049459, attempt 1](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49457049459)
passed the source invariant checks, nine focused Java suites and core packaging.
The 56 tests executed with zero failures, errors or skips. This is a focused
qualification of the Doctor and Guide changes, not final release approval or a
new native server/client qualification.

The branch-only runner checked out the immutable candidate instead of building
its own workflow commit. It applied the repository formatter once, retained
corrections only in five candidate Java files, and discarded formatting changes
in 350 unrelated files. The exact tested formatting was subsequently retained
in [commit 088bcd33e5ee7b1237f0690b4a330fa30740c1bb](https://github.com/wickidcow/Slimefun-Legacy/commit/088bcd33e5ee7b1237f0690b4a330fa30740c1bb).
Independent comparison found identical Java tokens and literals apart from
whitespace and import ordering. All 1,789 compiled input hashes and the complete
compiled Git tree matched after applying the retained patch.

| Source identity | SHA |
| --- | --- |
| Raw candidate commit | `0261f45050110440e0fea574ad77d9918935a216` |
| Candidate parent | `11ec463d7776862f092f9ef3337d6e0825a44827` |
| Raw candidate tree | `09ed9b2cc6b3e55deffa3542a36135453a71a438` |
| Compiled and tested tree | `e1b291874fbd6af5b487bded76976e3364947431` |
| Runner commit, excluded from integration | `a13a790171f24d9a415db3b0400db9d6d40e3d6a` |
| Retained formatter patch SHA-256 | `b1a28bdf7f804485b3bb6b3d22b9c67d57ea7a51469fdbb9c3f6d67b22356a2d` |

## Changes covered

Numeric Sync and Refresh in the Doctor Guide now use the same admission checks
as the service. Unavailable actions display the actual reason, and a stale
confirmation is checked again before work starts. A fresh standalone or
qualified Networks owner can start without an existing checkpoint. Pending
durable receipts retain their original refusal precedence and are not modified
by the read-only availability check. Live and Off keep their independent
semantics.

The inherited owner-status correction preserves an already completed, verified
pass after the owner retires, while making it clear that the owner cannot start
further work. It does not turn an incomplete pass into a successful one.

| Executed suite | Tests |
| --- | ---: |
| `TestDoctorPackAction` | 4 |
| `TestLegacyModelChangeGate` | 3 |
| `TestNetworksDrawerCoverage` | 8 |
| `TestNetworksDrawerGrant` | 9 |
| `TestNetworksDrawerPreparation` | 4 |
| `TestNetworksDrawerResume` | 20 |
| `TestNumericRefreshInventoryOwners` | 2 |
| `TestNumericRefreshReadinessReport` | 2 |
| `TestResourcePackPassProgress` | 4 |
| **Total** | **56** |

## Evidence identity and limits

[Artifact 16840454595](https://api.github.com/repos/wickidcow/Slimefun-Legacy/actions/artifacts/16840454595)
is 333,392 bytes, SHA-256
`3fc49771ccc2fb562818216d89591655d2f4d09d3e70c1916b63a4d8bba0b4e7`.
It contains the nine JUnit XML files, build/source logs, exact input hashes,
formatter patch, source identity and packaged class identity. Its recorded JAR
is 9,211,878 bytes, SHA-256
`b1b5b84fbba6fb82b233cba9df13e5ce52bbd35a41485949a1b92550d26e4a67`;
all 4,333 packaged classes meet the Java 21 bytecode target. The JAR itself is
not included in this evidence artifact and is not an official release asset.

The evidence explicitly records `release_eligible=false` and
`native_runtime_executed=false`. Later pack/source changes require their own
checks and the final consolidated integration must still pass its required
gates. The temporary preflight workflow must not be added to PR #747. Do not
rerun this focused build solely to apply the exact already tested formatting.

The coordinated publication hold for Networks 1.0.71 and MagicExpansion 1.1.24
remains in effect. This result changes neither the active addon matrix nor the
pending resource-pack runtime, client or distribution review decisions.

## Subsequent Bedrock armor qualification

The consolidated source also pins the separate 1.0.11 Bedrock armor successor.
[Official pack staging run 49460754253](https://github.com/wickidcow/SFL_RP_Official/actions/runs/49460754253)
passed at source
[`ae7384f5664d94b5ad023e725defc96ed47f7b56`](https://github.com/wickidcow/SFL_RP_Official/commit/ae7384f5664d94b5ad023e725defc96ed47f7b56).
The actual Geyser 2.12.2 build 1333 reader, numeric predicates and comparator
accepted all 2,734 legacy definitions with zero selection mismatches at their
declared thresholds. No server or player session was started. This does not
establish client rendering, live registration or arbitrary-number fallbacks.

The downloaded source artifact `16842920763` was independently checked:
8,798,736 bytes, SHA-256
`9e3e600761b6dd52a9eafd2018e59935edbae461321a53358f372cef8b575704`.
Its three ZIP members match the local checked candidates byte for byte. The
receipt artifact `16842701001` is 2,189 bytes, SHA-256
`693fe6fc20c5ba4e8802b2961c40b4fd9e9fd244e537f134a6a35e12019d46e0`.
The native log binds the exact Geyser JAR, adapted probe source and pack hashes.

| Component | SHA-256 |
| --- | --- |
| Corrected outer Geyser ZIP, 1,284,070 bytes | `80f09d20715f925e82c0c23d0a19dee484aa1df2b66dc4e4edc24796895a1e69` |
| Embedded 1.0.11 mcpack | `98d5aad27023c74789cbc233cb80925ca141cbf8b5f54617473d434a5976735f` |
| Pinned Geyser 2.12.2 build 1333 JAR | `d4175b4346180deab0a5d2dce6a51d0844f3f82c39f3e4158dff353c089cb310` |
| Adapted offline reader probe | `f31c921359083e8456368731837aeff9da60fcd13df1d338d44d179da66b1bab` |
| Shared core/official armor verifier | `c79c8e753b820f668efe7fb2badd0b2e387eb7be9ef19cfac628d568667f1431` |

The core static pack check now requires all 127 source-confirmed armor routes
in addition to the existing IE2, head, pet, sword, archive and metadata checks.
It reports 2,596 model IDs, 2,734 item mappings, 3,178 atlas entries, 458 IE2
pairs per Java layer and zero companion metadata issues. The operator guide
correctly retains its pending release status. See the
[source and preservation review](https://github.com/wickidcow/SFL_RP_Official/blob/ae7384f5664d94b5ad023e725defc96ed47f7b56/docs/v84-armor-icon-repair.md)
for the exact registry scope, 127 routes, original artwork preservation,
first-frame Supreme icons, dye limits and installation instructions.

The approval lock and core pack manifest remain pending. No historical
release asset, current player item, database or server configuration was
changed by this pack preparation. The Doctor Java result above and this
independent pack result cover different components; the final combined
integration still requires its normal build and runtime gates.
