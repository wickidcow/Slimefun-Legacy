# The four missing machine heads

Four InfinityExpansion2 machines had icons in the original Albion pack that were absent from the official v4.0.3 player-head selectors. The v84 Java pack includes all four at their current model numbers.

| Machine | Slimefun ID | Previous number | Current number |
| --- | --- | ---: | ---: |
| Advanced GEO Miner | IE_ADVANCED_GEO_MINER | 2305114 | 2302006 |
| Advanced Nether Star Reactor | IE_ADVANCED_NETHER_STAR_REACTOR | 2305117 | 2302008 |
| Infinity Capacitor | IE_INFINITY_CAPACITOR | 2305107 | 2302046 |
| Void Capacitor | IE_VOID_CAPACITOR | 2305106 | 2302198 |

If your existing machines already look right, leave live repair off. If a new copy looks right and an older one has a generic head, back up the server and preview `/sf doctor rp sync scan`. Check that your loaded `item-models.yml` has the current numbers before confirming. Sync follows your loaded values. It does not adopt the new configuration. See the [upgrade guide](RESOURCE_PACK.md) for the refresh option.

## How the four identities were established

The original report gave a count. Comparing the archived player-head selectors identifies the four items. The published [v4.0.3 ZIP](https://github.com/wickidcow/SFL_RP_Official/releases/tag/v4.0.3) contains 1,218 thresholds in each head layer. Both the early merged server pack and the separate head correction have the same 1,218 plus exactly the four previous numbers above. The first standalone IE2 MobCards correction has the same 1,218 plus exactly the four current numbers. These pairs also appear in the bundled Doctor alias file. They are separate from the original InfinityExpansion items.

The four model definitions and their PNGs match the early standalone correction byte for byte. The base and 26.1 selectors use the matching machine model and restore their own vanilla head fallback at the next number. The 26.2 overlay inherits the 26.1 selector through 26.4. The Void Capacitor still has its three-tick animation interval. This comparison identifies the original omissions by their files. It does not establish how a particular client or a merged server pack renders them.

### Compared ZIP files

| Input | SHA-256 |
| --- | --- |
| Official v4.0.3 | `794f4d325ad09f2a6984e2cb3830edeba4994022e582992e4d1de1014aaa79b7` |
| Archived head correction | `552c457d061686acf572837ff897764ef28d5dbe6372941fcfe42f70cec3346e` |
| Early merged IE2 pack | `4b432571b6a96c547b3e1cbfe9a6badf2e7bcd252d2f8126d8adab73b7fce7ab` |
| First standalone MobCards correction | `60319552fe0c670945fcf723300a97b2625eaca07af7ab0c87b194a781ea7cb0` |
| Staged Java v2 | `a7cfeb06c4aac8764c34f4db9a522daa5c0a5b111873745c7d967ef00ccbc242` |

## Rechecking a candidate

The route list in `compatibility/v84-texture-bundle.json` includes the four machines within the 106 original entries, plus 67 additional mob cards. For the 89 card entries, the default carrier follows the [pinned IE2 source](https://github.com/wickidcow/SF_InfinityExpansion2/tree/870ee0e23d1b75f9c25e967cbc3123f2a41ebd24). The empty card uses chainmail. The filled cards use iron for 38 passive mobs, copper for 16 neutral mobs, diamond for 30 hostile mobs and netherite for four bosses. Administrators can change groups. The separate 458-route check retains alternative carriers.

Set `SFL_V84_CORE_JAR` to the shaded candidate JAR and `SFL_V84_JAVA_ZIP` to the matching standalone pack. Run the following from the matching source checkout.

```sh
python3 -B -m unittest scripts.test_verify_v84_texture_bundle -v
python3 -B -O -m unittest scripts.test_verify_v84_texture_bundle -v
```

The staging test checks the actual embedded map and aliases, all 173 required routes, the machine textures and their fallback behavior. Official release identity, client rendering and distribution review remain separate requirements.
