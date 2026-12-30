# Legacy 4.1.90 recipe candidate and addon bundle r179

Use the core crafting changes from [Slimefun #836](https://github.com/wickidcow/Slimefun-Legacy/pull/836) with the following five updates. The other 40 addon releases retain their r178 checksums, including Networks and InfinityExpansion2.

| Addon | Version | What to verify |
| --- | --- | --- |
| DynaTech | 1.1.06 | The End Growth Chamber upgrade yields one MK2. |
| MagicExpansion | 1.1.26 | Each of the four Water Cloud lures has its own Enhanced Crafting Table recipe. |
| FlowerPower | 1.0.6 | The Magic Basin accepts any frame order and rejects missing or extra ingredients. The Knockback Resistance Charm requires strong Slowness. |
| MilitaryArsenal | 1.1.11 | The Military Crafting Table accepts the complete 4 by 4 Military Machine Fabricator recipe. |
| IDreamOfEasy | 1.0.5 | The Magic Workbench crafts the Bad Omen potion using Medicine in the center. |

The core update separates conflicting apple pie recipes and checks all required grid slots. It recognizes the stock ValhallaMMO empowered Slowness ingredient for crafting. These fixes do not require a Doctor repair or an item migration.

## Paper recipe checks

The local test used Paper 26.4.1 build 93, Java 25, all 45 maintained addons and the release builds of the five addons above. Tests ran in disposable worlds. The second run loaded a saved pickaxe from the first run.

| Setup | Distinct outputs checked | Craft checks | Total assertions | Failures |
| --- | ---: | ---: | ---: | ---: |
| ValhallaMMO 1.10.5 | 2,906 | 229 | 5,931 | 0 |
| Without ValhallaMMO | 2,906 | 166 | 5,596 | 0 |

The output count combines station checks and recipe lookups across 38 recipe owners. The ValhallaMMO run also exercised 117 ingredient variants. Both runs covered the SMG Cobblestone Generator and Magic Workbench Soulbound Bow. The ValhallaMMO run produced a Spark world statistics timeout during startup. These results cover recipes only.

## ToolStats and the SMG Cobblestone Generator in #837

The published 4.1.89 core rejected the observed ToolStats crafting stamp. In a reproduction with the same lore and three typed fields, the correctly filled dispenser retained all nine inputs. The plain and ValhallaMMO-only controls crafted normally.

The candidate recognizes the default ToolStats 2.0.8-fix crafting stamp when a recipe asks for plain equipment. Only the detached crafting comparison ignores the stamp. This leaves item identity, inventory stacking, storage and Doctor unchanged. Existing fresh tools with the same stamp can be used directly.

To verify with the live plugin, use the Enhanced Crafting Table with SMG 1.0.8. Fill the top and bottom rows with smooth stone. Put a lava bucket on the left, a freshly crafted iron pickaxe in the center and a water bucket on the right.

| Paper 26.4.1 build 93 | Normal workbench pickup | Shift-click pickup |
| --- | --- | --- |
| ToolStats 2.0.8-fix | 1 generator, 2 empty buckets | 1 generator, 2 empty buckets |
| ToolStats 2.0.8-fix and ValhallaMMO 1.10.5 | 1 generator, 2 empty buckets | 1 generator, 2 empty buckets |

Both runs used the published r179 addon JARs and verified that the received pickaxes carried the ToolStats keys. The combined run verified the ValhallaMMO keys as well. In the initial #837 test, regular stone, wear, a custom name or an additional mined-block counter prevented crafting and left all nine slots unchanged. Customized lore formats were outside the test. The isolated servers could not reach the plugins' version services and logged Spark world-statistics timeouts.

## Player-activated tool recipes after #837

**The Enhanced Crafting Table, Magic Workbench and Armor Forge can consume valuable custom tools.** If a recipe calls for a plain piece of equipment, a player can deliberately supply a tool with the same vanilla material, including a worn, renamed, modeled, enchanted or Slimefun tool. The result does not inherit those properties. Keep tools you want to save out of the dispenser.

Normal recipes are checked first. The material match runs only when the grid has no normal match. The full grid, quantities, other materials and any explicitly required custom ingredients still matter. A Slimefun backpack or a tool rejected by its virtual item handler cannot serve as a substitute. The material match does not apply to guide autofill, automated crafting, storage or stacking.

For SMG, the Cobalt Pickaxe and Pickaxe of Containment both count as iron pickaxes. A diamond pickaxe fails the material check. The six smooth stone blocks and both filled buckets remain required.

The [manual crafting build](https://github.com/wickidcow/Slimefun-Legacy/pull/838) was tested on Paper 26.4.1 build 93 with all 45 addons and ToolStats 2.0.8-fix, with and without ValhallaMMO 1.10.5. Each setup passed 16 generator crafts, two Soulbound Bow crafts and five rejection or cancellation checks. The Icy Bow and a damaged, enchanted bow with a custom model each produced one Soulbound Bow. The crossbow and cancelled craft retained all inputs. The server with ValhallaMMO logged a Spark world statistics timeout before the crafting tests.

## Protecting items across crafting stations

Run `TestRebarCrafting` and `VanillaCrafterListenerTest` with the normal Gradle test suite. They use the saved identity key `rebar:rebar_item_key` without installing either plugin. The tests cover normal matches, manual equipment substitutions, explicit custom ingredients, preloaded Crafter slots and the workbench opt-in.

For a live check, use an isolated Paper 26.3 server with SMG 1.0.8, [Rebar 0.48.1](https://github.com/pylonmc/rebar/releases/tag/0.48.1-26.3) and [Pylon 0.46.1](https://github.com/pylonmc/pylon/releases/tag/0.46.1-26.3). Use a survival player with research unlocked or disabled. Test a real result pickup and a single redstone pulse into a Crafter facing an empty chest. Preload the Crafter directly so the insertion listeners cannot mask the result.

| Station | Input to check | Expected result |
| --- | --- | --- |
| Enhanced Crafting Table | Freshly crafted Pylon Iron Hammer in the SMG generator grid | No generator. All nine slots unchanged. |
| Enhanced Crafting Table | Rebar Guide instead of the book in Portable Crafter | No output or change to the inputs. |
| Magic Workbench and Armor Forge | Pylon Steel Pickaxe in Soulbound Pickaxe or Bronze Helmet in Elytra Cap | No output or change to the inputs after the animation interval. |
| Player workbench and powered Crafter | Slimefun tin replacing iron in Pylon Iron Hammer, Weighted Shaft and Water Pump | Reject the substitution. The normal Pylon ingredients must still work. |
| Powered Crafter | Slimefun tin in an iron block recipe, Auto Anvil alone or Cobalt Pickaxe with an iron pickaxe | No output or change to the inputs, including with Rebar and Pylon removed. |
| Player workbench and powered Crafter | Nine Pylon tin ingots, then the resulting tin block | One Pylon tin block, then nine Pylon tin ingots. |

Check the full input stacks, output identity and quantities. Pylon's own Ingot Mold in a Water Pump recipe behaved differently between the player workbench and the Crafter even with Slimefun absent. Legacy leaves Pylon's own recipes to Rebar.
