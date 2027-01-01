# v92 server-thread measurements

## What changed

Legacy verifies a group's last known position in the live registry. If its key moved or disappeared, Legacy searches the list again. This preserves addon-controlled ordering, replacements with an equal key and late registrations. Legacy checks membership when registering an item and again when adding it to its guide group.

[FastMachines #28](https://github.com/wickidcow/SF_FastMachines/pull/28) checks available materials once when the inputs change in a viewed machine. A built-in recipe with a missing first exact ingredient can be ruled out immediately. A recipe still needs to pass the world rules, typed ingredient comparison and quantity planner. An addon predicate can match something other than its example stack. The material set lasts for one refresh.

An exact ingredient also exposes its immutable single-entry map on demand. Sorting, previewing and planning can use its validated item and quantity directly.

## Results for the selected operations

On Paper 26.4.1 #94, compare each operation in the same Java 25 process. Use five warmups, then 21 alternating pairs. Record median server thread CPU and allocated bytes using the thread management bean. Verify that each recipe reference appears in the same position in both lists.

| Work per sample | CPU before | CPU after | Bytes before | Bytes after |
| --- | ---: | ---: | ---: | ---: |
| Check the 10,543 visible item memberships in 233 groups | 53.79 ms | 0.43 ms | 48 | 48 |
| Filter every recipe with empty inputs | 3.76 ms | 1.08 ms | 1,072,864 | 21,864 |
| Filter every recipe with cobblestone | 5.08 ms | 1.13 ms | 1,235,320 | 37,880 |
| Filter every recipe with 18 input types | 41.32 ms | 34.53 ms | 11,315,816 | 10,582,936 |

The mixed case used 12 vanilla items, including smooth stone, both buckets, an iron pickaxe and a bow, and six Slimefun items. The group measurement compares a full live list search against checking the previous position after warmup. Real registrations include first lookups and reordering. The preview comparison runs the previous filtering loop and the new implementation over all 18 machines together. Each returned the same 0, 8 and 130 candidates respectively. Normal ticks only refresh an open machine whose inputs changed. These figures exclude the unchanged maximum crafting calculation, menu updates, transfers and energy charges. Production TPS depends on the actual workload.

With MagicExpansion #71 on both sides, the Paper recipe comparison found 4,966 matching recipes and 21,364 matching ingredient and output entries. All 34 distinct serialization differences passed native equality and similarity. Decoding showed only differences in the order of the hidden tooltip components. All 13,640 exact ingredients reached the first inspection without allocating a singleton map. The native FastMachines test covers typed stock variants, a predicate accepting a different material than its sample, multiple ingredients, clearing the inputs and read-only ingredient maps.

## Item preservation

The Paper comparison enumerates every FastMachines recipe in order. Compare the machine, recipe type, ordered choices, alternatives, amounts, Slimefun IDs and all output stacks. For byte differences, deserialize both stacks and require Bukkit equality and similarity. Check the Magic Wand against its registered item and its typed altar marker.

**Bundle requirement.** Include a verified build containing [MagicExpansion #71](https://github.com/wickidcow/SF_MagicExpansion/pull/71). The r183 build of 1.1.26 generates different colors at registration. Even two runs of the same baseline showed 63 different name and lore color values on the Magic Wand. That can prevent stacking. MagicExpansion #71 stabilizes newly created wands. Keep historical player items intact and use Doctor to inspect differences before any repair.

Keep the storage fixture offline between boots. Compare all rows and item bytes in the block and profile databases before and after each run. Doctor flagged the expected three of six Networks Quantum and InfinityExpansion2 storage records and one of eight backpack identities. The link scan reached all four nesting layers. The six tables stayed identical. A separate local schema 2 migration test exercised 256 block and 256 universal inventory entries with named items, lore and enchanted swords.

## Startup measurements

Use a disposable loopback server with 45 addons from r183, Translation, WorldEdit and ValhallaMMO 1.10.5. Replace only FastMachines and core for the timing comparison. Use the fixed MagicExpansion build on both sides of the separate recipe test. Never use a production inventory for these measurements.

Compare Legacy `ba07f9af5` with `827fc6072` and FastMachines `5756b20` with `e77c7cc`. Each pair starts from the same fixture and then restarts on its own data. Use Java 25 with one available processor, tiered compilation capped at level 1, a 640 MiB initial heap and a 3,600 MiB maximum. Keep Spark, watchdogs and protections enabled. Java Flight Recorder captures the Legacy startup task, FastMachines registry listener and calls to Minecraft's `RecipeManager.addRecipe` with ValhallaMMO frames.

All times below are seconds. FastMachines and stop-the-world pauses are included in Legacy's elapsed time. The ValhallaMMO column sums only the 410 additions on the server thread. Those calls began after the Legacy task returned. Exclude nested recipe finalizations from the sum to avoid double counting.

| Runtime | Source | Boot | Legacy | GC during Legacy | FastMachines | ValhallaMMO additions | Spark warnings |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| Leaf 26.3 #51 | Baseline | First | 5.66 | 1.74 | 0.56 | 6.38 | 1 |
| Leaf 26.3 #51 | Baseline | Restart | 6.06 | 1.70 | 0.58 | 6.38 | 1 |
| Leaf 26.3 #51 | Candidate | First | 9.39 | 2.98 | 1.11 | 11.50 | 2 |
| Leaf 26.3 #51 | Candidate | Restart | 9.86 | 3.24 | 0.97 | 10.04 | 3 |
| Paper 26.4.1 #94 | Baseline | First | 5.56 | 1.79 | 0.54 | 10.20 | 2 |
| Paper 26.4.1 #94 | Baseline | Restart | 11.10 | 2.51 | 1.18 | 12.18 | 3 |
| Paper 26.4.1 #94 | Candidate | First | 5.16 | 1.47 | 0.83 | 6.63 | 2 |
| Paper 26.4.1 #94 | Candidate | Restart | 5.96 | 1.57 | 0.58 | 6.94 | 2 |

**Interpretation.** The constrained runs still timed out. Leaf logged more warnings on the candidate and Paper logged fewer. The host also ran builds and isolated probes on other cores during parts of this series. Even the unchanged ValhallaMMO call time moved substantially. Use this trace to locate waits. It cannot establish a change in overall startup time.

On the candidate, six of the nine warning timestamps fell in seconds overlapping ValhallaMMO registration and three in seconds overlapping Legacy startup. Spark reports the end of a wait with one-second log resolution. It can span more than one task. The earlier single-processor control without ValhallaMMO logged no warnings on Leaf and one across two Paper boots.

**Next measurements.** Compare serial runs with flight recording off. Record first boot and restart with identical plugin data, machine load and CPU availability. Measure wall time and GC around the Legacy task separately from the subsequent recipe calls. Check registry listeners under those same conditions. Avoid delaying recipe visibility, skipping world rules or changing Spark timeouts. Keep testing on the server operator's exact ValhallaMMO build before drawing conclusions about a live server.
