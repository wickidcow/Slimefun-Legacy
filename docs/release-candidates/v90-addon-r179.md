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
