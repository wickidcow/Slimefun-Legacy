# Legacy 4.1.90 addon bundle r180

Revision 180 replaces Networks 1.0.76 with [Networks 1.0.77](https://github.com/wickidcow/SF_NetworksExp/pull/177). The 44 other addon JARs keep the hashes from [revision 179](v90-addon-r179.md), including the five recipe updates. InfinityExpansion2 stays on 2.0.26.

## Survival block drops

On Paper 26.3 build 273 with Legacy `a958561`, a player placed real Networks blocks, then broke them with an ordinary iron pickaxe or a Silk Touch iron pickaxe. Networks 1.0.72 and 1.0.76 removed the block record inside the break handler. Legacy cancelled the break after its owner check. The Bridge was already air. A second break of a detached Import yielded vanilla glass with Silk Touch. In the extended 1.0.76 test, a Cell became honeycomb and a Network Grid became a note block.

The 1.0.77 candidate passed 129 cases on the same server build. Each of 62 machine types, including 56 glass-based types, dropped exactly one item with the original Networks ID under both tools. The Cell also returned 23 diamonds and seven Slimefun tin ingots. The two vanilla glass controls kept their normal behavior. Three cancelled breaks retained their owners, and the Cell retained both stacks in their original slots.

The Quantum Storage cases used empty units. Check reserve and physical output separately when rehearsing a move of a populated unit. The fix does not reconstruct blocks whose saved records were already removed.

## Upgrade from Networks 1.0.72

A second test placed two Bridges, Cells, Grids, Crafting Grids, Imports and `NTW_QUANTUM_STORAGE_1` units on 1.0.72. The server shut down normally, then restarted on the 1.0.77 candidate with the same world and databases. The player recovered all 12 machine items on the first break, using an iron pickaxe on one of each pair and Silk Touch on the other. Both Cells kept the original contents until the break. Each Quantum unit started with 256 Slimefun tin ingots. The dropped unit carried 192 and the output slot released 64, accounting for all 256 without counting the display item.
