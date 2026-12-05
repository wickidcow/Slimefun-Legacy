# POI #695 — minimal Paper plugin getChunkAt/ticket A/B

**Diagnostic only — never a Slimefun Legacy release, CI waiver or issue closure.**

The real [core #695 failure](https://github.com/wickidcow/Slimefun-Legacy/issues/695#issuecomment-7438275030) on actual Paper 26.3/273 emitted POI chunk access errors after stop despite a normal Java exit and passing item-conservation checks. [Native comparison #700](https://github.com/wickidcow/Slimefun-Legacy/pull/700#issuecomment-7444122610) reproduced the fault with the full addon stack, while its independently pre-generated 81/81 FULL control shut down cleanly. The [Paper-only vanilla force-load #699](https://github.com/wickidcow/Slimefun-Legacy/pull/699) gave two clean arms; it had not exercised the original plugin-chunk-ticket API.

This *independent* experiment tests that remaining API distinction.

## Exact immutable provenance

Retrieve **only** the 361-MB frozen failure artifact, run **47517682994 attempt 2**, artifact ID **15933826190**. Extract the original server JAR and original Paper runtime libraries/versions, verifying the exact Paper 26.3 build 273 SHA256 **2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364**, the original captured tar SHA256 **ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe**, and original seed **-5989838413632257055**.

**Do not import** any part of the previously failed world, old region/POI files, any Slimefun plugin/addon JAR, database, historic config or pre-existing test helper. Build one fresh pinned Paper-only world, verify a clean bootstrap, and copy its stopped bytes into two separate arms (equal level.dat SHA).

The only plugin is [MinimalTicketProbe.java](MinimalTicketProbe.java), compiled from the checked-in source with the pinned runtime's own libraries and Java 25. Its plugin.yml is generated in the test-only Python harness. Require exactly **one** plugin JAR in both arms and compare its SHA256.

## Exact operations

On the server main thread, the command performs one **synchronous** world.getChunkAt(256,256) call, then one addPluginChunkTicket(this); it retains the same ticket until the plugin onDisable hook, where it executes one removePluginChunkTicket(this). No additional getChunkAt, asynchronous scheduling, extra tickets, Slimefun calls, force-loading in the native operation, region edits, admin workarounds or deliberate stop delay.

The controlling Python process writes that command, waits for a **distinct in-console completion marker** and sends the normal stop immediately afterward. It requires one request/start/completion/ticket-add/command-PASS marker, seed equality, exactly one successful removal during disable and **complete console validation after JVM exit**, not just a plugin PASS marker.

1. **On-demand:** run the minimal API operation on a fresh, previously ungenerated remote target.
2. **Pre-generated:** on a byte-identical stopped-world copy, individually issue and acknowledge the *same 81* 9x9 bounded Paper vanilla force-load/add/remove/query commands from #699. Verify 81/81 NBT chunk statuses are minecraft:full, and all forced tickets were removed with clean shutdown before executing the *same minimal plugin* command.

Always retain both complete logs and the 9x9 NBT status maps. If a native error appears, preserve the **stopped world** and its exact file-hash inventory. A passing command followed by a Paper shutdown POI error remains a **FAIL** even if the JVM exits 0. A failed preparation never counts as a prepared control, and a genuine native failure is **not retried**.

## Interpretation boundaries

If Paper-only on-demand with a plugin chunk ticket fails while prepared passes, the failure can be reproduced without Slimefun installed; that significantly strengthens the upstream Paper scheduling hypothesis but does not establish upstream exclusivity, all-providers safety, or a production fix. If both minimal arms are clean, the difference may lie in Slimefun/addon integration, command timing, world fixture specifics or nondeterminism. Neither outcome alone establishes causality; compare frozen world status patterns and thread/POI traces before recommending a code fix.

This workflow must remain outside the existing required [Paper full-stack release smoke](../../.github/workflows/paper-26.3-full-stack.yml). No production Java, release tags, configuration on AlbionMC, error scanners, addon pins, stored items or v4.1.84 release actions are changed. Keep core #695 open and diagnostic PRs #698–#700 unmerged until their own reviews.
