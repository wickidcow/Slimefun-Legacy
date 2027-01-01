# Slimefun Legacy 4.1.92 development checkpoint

The published baseline is [4.1.91](../releases/4.1.91.md) with [bundle r183](v91-addon-r183.md). These are development results. Repeat the release checks on the final versioned commit.

## 1. TPS and server load

### Cargo

Use `CargoRoutingWorkTest` for absent, empty and active channels, first and last slots and furnace results. In the native comparison, run four loaded InfinityExpansion2 2.0.26 presses with whitelisted Single through Quadruple Compressed Cobblestone. Give each a separate input frequency. Provide one empty output list and one unrelated output frequency. Then attach real receivers, test a cancelled withdrawal and a full chest, and route 448, 8, 17 and 29 items over the plot boundary with SlimeGlue 1.0.8.

On Paper 26.3 #273, the idle phase generated 2,544 unnecessary withdrawal events before the change and zero afterward. Cancelled and full-destination transfers left the source slots byte-identical. All 502 items arrived in the correct chests with original metadata on both builds. The channel decision uses the snapshot after the Cargo tick event. An output added on the next tick makes the channel eligible again.

| Work on the server thread | Before | After | Allocated before / after |
| --- | ---: | ---: | ---: |
| Four idle inputs per task | 64.00 µs | 1.09 µs | 24,808 / 136 bytes |
| 54-slot inventory, slot 0 free | 4.07 µs | 2.30 µs | 4,560 / 512 bytes |
| 54-slot inventory, slot 53 free | 26.88 µs | 25.38 µs | 21,520 / 21,288 bytes |

These are per-operation medians over 41 measured batches after 12 warmups in one local JVM per build. Each batch ran 12 four-input tasks and 48 inserts per inventory case. Insertion measurements include clearing one slot and invoking the insertion method. The two runs used the same fixture, Java 25 with tiered compilation capped at level 1 and thread allocation counters. Expect the largest savings when a channel is idle or an early slot is available. Use [the profiler guide](../performance-profiler-interpretation.md) when measuring an actual server.

### Startup

[PR #854](https://github.com/wickidcow/Slimefun-Legacy/pull/854) reuses one rendered upgrade for identical world settings during registration. Each world still has its own configuration. Retain operator comments and overrides. A restart with complete settings must leave every file alone.

On a disposable upgrade of 11 identical policies, the first run added only the missing Networks contributor default. The next boot made no policy changes. These single-run times cover the **worlds and listeners** phase alone. Spark counts are for the entire startup on the development build, with the upgrade first and the restart second.

| Server | Published v91 | #854 | Spark with ValhallaMMO | Spark without ValhallaMMO |
| --- | ---: | ---: | ---: | ---: |
| Leaf 26.3 #51 | 2,347 ms | 881 ms | 5 / 4 | 3 / 1 |
| Paper 26.4.1 #94 | 3,506 ms | 877 ms | 3 / 4 | 2 / 1 |
| Purpur 26.4.1 #2670 | 2,572 ms | 612 ms | 4 / 3 | Untested |

The controls used the same 45 addons and removed ValhallaMMO 1.10.5. Spark also timed out with that plugin absent. On both Paper and Leaf, Java Flight Recorder sampled Minecraft recipe rebuilds during ValhallaMMO registration in multiple waits. Other waits overlapped Legacy registration. Samples overlap and do not measure exclusive time. These tests cannot establish the behavior of another ValhallaMMO build or a production TPS change.

**Registry and recipe checks.** The [server thread measurements](v92-server-thread.md) cover group lookups, FastMachines registration and recipe previews, item comparisons and the remaining Spark waits. The operation timings improved. Constrained startup still needs testing with a quiet host. Keep Spark, the watchdog and all protections enabled.

## 2. Doctor and storage recovery

**Reproduction and fix.** In Paper 26.3 #273 with InfinityExpansion2 2.0.26 and DynaTech 1.1.06, change the numeric mappings for steel, the coal oscillator, Cow and Camel Husk on a copy. With #854, Doctor and the guide followed the configured mob models while fresh infuser results retained the generic model. The recipe fix now checks the exact configured values against the guide and generic output. [Model configuration](../RESOURCE_PACK.md) must agree with the artwork in the active client pack.

**Acceptance test.** Compare all 89 mob definitions to 178 registered infuser outputs and seven oscillator targets to 14 table recipes. The custom mappings matched. The generic crafted IDs and typed mob or target data remain intact. This verifies server output, not client rendering.

In a 17-slot chest, `/sf doctor scan` found seven candidates and changed nothing. After `/sf doctor repair confirm`, seven items matched fresh outputs and the next scan found zero candidates. All expected slot bytes matched. The fixture included an item four shulker boxes deep, two shared container cases, protected lore, ownership data, foreign models, conflicting tags and Ender Flame. Shared contents stayed untouched. The server model file remained byte-identical.

On copies of a seeded database, run `/sf doctor storage recovery scan` and `/sf doctor storage recovery links`. The Paper fixture flagged three of six Quantum and InfinityExpansion2 units and one of eight backpack identities. The link scan saw all four layers, ten references and six flagged slots, including misplaced displays. All six tables and item bytes survived the upgrade and restart. A display is insufficient evidence for reconstructing a balance. Use the [recovery procedure](../doctor-inventory-recovery.md) on a stopped copy before attempting repairs.

## 3. Compatibility and release readiness

- Verify and pin new addon builds containing [FastMachines #28](https://github.com/wickidcow/SF_FastMachines/pull/28) and [MagicExpansion #71](https://github.com/wickidcow/SF_MagicExpansion/pull/71). Repeat the cross-restart recipe and wand comparisons against the published JARs.
- [PR #853](https://github.com/wickidcow/Slimefun-Legacy/pull/853) fixed the scheduled full-stack download. The [corrected run](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/53074793096) verified the published ZIP.
- The #854 runtime comparison used the packaged addon set on the three servers above. Folia 26.3 #31 ran one storage check with 13 declared-compatible addons. No full-bundle Folia claim follows from that run.
- Before publishing, check the exact release commit on the 1.21.11 floor and maintained modern builds, run the upgrade and restart fixtures again, and verify the pinned addon archive and both pack inputs. Require the release build, provenance, API compatibility and all mandatory checks to pass. Record any remaining startup warnings in the release notes. Never overwrite a published asset.
