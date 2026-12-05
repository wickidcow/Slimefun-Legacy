# POI #695 — pinned Paper-only world-generation A/B experiment

**Diagnostic only. Never a Slimefun Legacy, addon, or release acceptance gate.**

## Frozen negative-control source

The authentic failing PR #698 Paper 26.3/273 native test is
[run 47517682994, attempt 2](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47517682994).
Its captured stopped-world artifact is **15933826190**, named native-r135-failure-47517682994-2.

The archive contains the exact failing server:

- Inner runtime-state.tar.gz SHA-256:
  ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe
- runtime/server.jar size 55,322,066 bytes; SHA-256:
  2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364
- Original overworld seed: **-5989838413632257055**
- Original request chunk (256,256) FULL; off-main POI failures (253,253) and
  (259,259) at minecraft:initialize_light after ticket release and shutdown.

This experiment extracts **only the pinned server JAR and Paper runtime
libraries/versions**. It does **not** reuse the failed world, plugin database,
or its data. All runs use new, disposable, offline test worlds.

## Experimental arms

One seed-fixed, no-plugin Paper bootstrap world is shut down cleanly and
copied to two independently staged directories. Both arms use identical
Paper binary, JDK, server.properties, seed and initial world bytes.

1. **On-demand**: one vanilla forceload add at block (4096,4096),
   remove and query the forced-load state; stop after command receipt.
2. **Prepared**: bounded 9×9 vanilla forceload covering chunks 252–260
   in both directions, flush, remove all forced tickets, query, flush and
   stop. A stopped-world Anvil/NBT scan must find **all 81 chunks FULL** and
   the preparation shutdown clean before repeating the same one-chunk
   request as arm 1.

### First-arm result and controlled preparation correction

The [first exact-head workflow 47523058445](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47523058445)
passed six offline Python contract tests and verified the original 361-MB archive
digest. The no-plugin on-demand Paper-only arm exited cleanly with **zero POI or
watchdog lines**. Its 9×9 stopped-world map was one FULL chunk, 8 initialize_light,
17 terrain and 55 biomes. An attempted **bulk** 9×9 vanilla forceload made all
81 chunks FULL but triggered a genuine **10-second synchronous server-thread
watchdog diagnostic**; the experiment correctly marked preparation FAILED and
never executed its prepared-arm comparison.

The next revision replaces that synchronous 81-chunk bulk request with **81
independently acknowledged single-chunk forceload requests**, ordered from the
central chunk outward. Each is unforced and queried before the next is sent,
using a unique console marker for synchronization (not an arbitrary delay).
The exact server binary, seed, requested region, final native error scanner
and stopped-world 81-FULL requirement remain unchanged. A second test can
still produce a watchdog or incompletely saved chunk and must fail if so.

The harness waits for command-completion markers, not a sleep to conceal
a bad shutdown. Full consoles and process codes are retained; POI errors,
abnormal exit, watchdog warnings or missing command receipts cannot be PASS.

## Interpretation limits

This uses **vanilla forceload commands without Slimefun installed**.
It tests whether pinned Paper and a fixed seed can demonstrate the
shutdown POI failure on their own. It does **not** reproduce the plugin's
Java getChunkAt or plugin-ticket lifecycle, the 729-chunk halo or which
task initiated the original generation. A clean Paper-only outcome therefore
cannot exonerate any plugin or close #695.

The original real failed-world archive and red native CI check must never
be overwritten, reclassified, rerun for release qualification or hidden.
A pre-generation phase that fails or saves any incomplete chunk is
**not a successful prepared control**.

This isolated workflow must not alter the required paper-26.3-full-stack.yml,
production Java, addon pins, published releases, native error classifier
or failure-retention contract. Preserve draft status until independently
reviewed logs and full raw source/world provenance qualify the experiment.
