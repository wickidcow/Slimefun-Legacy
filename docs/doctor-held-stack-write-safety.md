# Doctor held-stack write safety

The explicit held-stack repair and rollback commands now protect the physical
hotbar slot and the surrounding player inventory throughout each write attempt.
Repair eligibility remains strictly presentation-only, with the existing
operator-only CARBONADO blank-lore exception.

## Reproduced failure

On unchanged core source `9c4a1c7e106e9783acbef7484ee7e85371906cd5`, controlled
synchronous inventory faults exposed gaps in `DoctorHistoricalStackRepair`:
repair could write after the target, offhand, selected slot or registered template
changed during the backup window; failed write/readback recovery could overwrite
a foreign replacement; an unrelated offhand change could go unnoticed.

The regression fixture invokes the actual repair, session rollback and
receipt-based rollback command paths. It uses MockBukkit inventory contents and
serialized item bytes, mocks registration, and injects faults through an
inventory proxy. This demonstrates behavior under those controlled faults. It
does not establish that ordinary native inventory setters invoke such callbacks
or that an exploit was observed on a running server.

The unchanged-production baseline ran **35 cases: 12 targeted assertion
failures, zero errors and zero skips**. All 19 pre-existing cases and four new
controls passed. The initial corrected focused class ran **42 cases, all passing**,
including additional own-write exception, hotbar-selection and session-rollback
eligibility controls. Its scoped formatting also passed.

## Native restart finding

Fresh [PR #688 CI](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47170071633)
on head `22b43d2a33017586184bcd950ecfae7fdcc20b9a`
(merge execution `425cbdef11e188d758d89a8883f1b7690376ffd6`) passed the real
connected-player seed commands on Paper 26.2 build 129 and Folia 26.2 build 7,
then failed the exact receipt rollback assertion after a normal restart.

An isolated diagnostic replay on Paper 26.2 build 129, using the unchanged
head's core binary and the original fixture inventory, identified the refusal.
That Paper diagnostic confirmed the command refused before writing and the
held target and all unrelated items retained their original native bytes.
Unrelated slots 1 and 2 contained ordinary 32-item iron-ingot stacks with custom
model and typed PDC data. Each live stack serialized repeatably, but a native
decode/re-encode swapped the order of two `PublicBukkitValues` compound keys;
a second round trip restored the initial ordering. All tag types, values and
quantities remained identical. The selected target and offhand reference were
already byte-stable. Requiring unrelated items to re-encode identically therefore
blocked a safe held operation even though those items would never be replaced.

Nine focused controls were added before changing production. On unchanged
`22b43d2a`, the valid baseline ran **51 cases with exactly three targeted
assertion failures, zero errors and zero skips**: repair, session rollback and
receipt rollback each refused the unrelated repeatable alternate encoding.
The original 42 cases and six new unstable-inventory, strict-target, strict-batch
and decoded-identity controls passed. The test adapter uses a valid reordered
MockBukkit object-stream map, with explicit checks for material, amount,
presentation, PDC keys, typed LONG ownership and opaque BYTE_ARRAY contents.
It models representation drift; the native compound-order observation above
comes from the actual server diagnostic.

After the narrow snapshot correction, **all 51 historical-stack cases pass**.
The combined focused verification runs **87 cases, all passing with zero errors
or skips**: 51 historical-stack cases, seven existing live-inventory rollback
cases and 29 existing live-item update cases. Scoped Spotless selected and
formatted the five combined Java inputs. These local focused results do not
substitute for fresh fixed-source native command/restart acceptance.

## Write and recovery rules

At the beginning of a held-item transaction, Doctor captures the selected numeric
hotbar index and a stable, double-read native-byte snapshot of the complete
player inventory. The existing preview still binds the held item, reference and
registered template; the full-inventory guard protects the subsequent execution
window.

Held operations use a separate internal snapshot entry point. Every slot retains
bounded, cloned original native bytes, and a complete second read must match
those bytes exactly. Decoding must preserve each item's material and positive
quantity. The selected target additionally must re-encode to the identical byte
sequence. Unrelated slots are compared in their original encoding; Doctor never
normalizes, rewrites or substitutes their decoded copies. Repair and receipt
rollback still independently require strict native snapshots of the fresh
reference and registered template. Session rollback retains its existing
reference-independent eligibility.

The original `snapshotStorage` entry point remains strict for every slot. The
held milestone initially left live-batch and inventory-recovery callers on that
strict path. The subsequent [batch native-encoding correction](doctor-live-batch-postrestart-rollback.md#unrelated-native-item-encodings)
gives each batch or receipt operation its own explicit write selection while
retaining the same original-byte checks for all unrelated slots. Held operations
still use `snapshotHeldStorage`; replacement construction, receipt verification
and conditional undo retain their exact-byte requirements.

Repair retains and independently verifies the original receipt before writing.
After backup I/O it rechecks inventory bytes, the selected slot, the offhand
reference and current registration. Receipt-based restoration applies equivalent
checks against its verified original. Each setter targets the captured numeric
slot, so a hotbar selection change cannot redirect the write or recovery to a
different item.

After a write, Doctor checks the exact expected target bytes and every unrelated
slot, including armor and offhand. It also rechecks registration for operations
whose existing eligibility depends on a fresh reference. Failure recovery undoes
the selected slot **only when it still exactly contains the bytes written by
that attempt**. A foreign target or unrelated-slot change is preserved. An
interruption is reported without claiming that a foreign item was restored or
that the whole inventory remained unchanged.

The shared snapshot helper imposes conservative live refusal bounds:

| Boundary | Limit |
| --- | --- |
| Ordinary player storage layout | Exactly 36 slots |
| Complete inventory snapshot, including equipment | At most 54 slots |
| Selected write target | Captured hotbar index 0–8 |
| One serialized item | 256 KiB |
| Complete serialized inventory | 2 MiB |

An oversized, unsupported or unstable inventory is refused without a Doctor
write. These live guards do not alter the independent 16 MiB saved-receipt limit.

## Eligibility and receipt continuity

Typed PDC, Slimefun ID, material, amount, meaningful text, template eligibility
and the existing presentation-only classifier remain unchanged. No new repair
category or automatic updater is introduced.

Session rollback continues to require the exact repaired held stack and its
owner-scoped original receipt; it does **not** acquire a fresh-offhand or current
registration requirement. Its current surrounding inventory is still protected
during execution. An interrupted session rollback retains its restoration record
for an explicit retry. A failed repair confirmation consumes its preview as
before and requires a new scan.

Original backup bytes, owner scoping, UUIDs, filenames, verification and expiry
rules are preserved. Receipts are not deleted or rewritten by failure recovery.
There is no public API, serialized item or storage-format change.

## Evidence limits

The focused test results are local controlled-fixture evidence for this command
boundary. Full integration and fresh fixed-source native Doctor command/restart
gates remain separate acceptance requirements; the initial PR #688 native run
did not complete restart acceptance. This change supplies no new proof of
arbitrary concurrent plugin effects, abrupt process failure, historical AlbionMC
items or persistent QuickShop transactions. Issues #578, #615 and the broader
#618 acceptance requirements remain open.

The commands remain explicit held-player operations. Physical container, machine,
Cargo, shop and offline-player migration are outside this change. See the
[existing-item contract](old-item-compatibility-contract.md) and the separate
[live-batch recovery contract](doctor-live-batch-postrestart-rollback.md).
