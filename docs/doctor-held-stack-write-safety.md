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
controls passed. The corrected focused class runs **42 cases, all passing**,
including additional own-write exception, hotbar-selection and session-rollback
eligibility controls. Scoped formatting also passes.

## Write and recovery rules

At the beginning of a held-item transaction, Doctor captures the selected numeric
hotbar index and a stable, double-read native-byte snapshot of the complete
player inventory. The existing preview still binds the held item, reference and
registered template; the full-inventory guard protects the subsequent execution
window.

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

The 42-case result is local controlled-fault evidence for this command boundary.
Fresh exact-source integration and existing native Doctor command/restart gates
remain separate acceptance requirements. This change supplies no new proof of
arbitrary concurrent plugin effects, abrupt process failure, historical AlbionMC
items or persistent QuickShop transactions. Issues #578, #615 and the broader
#618 acceptance requirements remain open.

The commands remain explicit held-player operations. Physical container, machine,
Cargo, shop and offline-player migration are outside this change. See the
[existing-item contract](old-item-compatibility-contract.md) and the separate
[live-batch recovery contract](doctor-live-batch-postrestart-rollback.md).
