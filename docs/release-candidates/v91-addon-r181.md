# Legacy 4.1.91 addon candidate r181

[SlimeGlue 1.0.8](https://github.com/wickidcow/SF_SlimeGlue/releases/tag/v1.0.8) replaces 1.0.7. All 44 other addon sources and JARs match [r180](v90-addon-r180.md), including Networks 1.0.77 and InfinityExpansion2 2.0.26. The released v90 archive stays unchanged.

## Cargo across plots

SlimeGlue no longer applies Towny or WorldGuard checks to Cargo. In a Paper 26.3 test with both plugins enabled, Cargo moved 502 units of compressed cobblestone across a plot boundary. All four compression tiers reached the intended chests with their metadata intact. The test also verified that SlimeGlue respected existing event cancellations.

Check public Cargo routes before upgrading. Automated transfers can now cross town, wilderness and region boundaries. Keep your protection plugins enabled and check that nonresidents cannot open or break protected machines. Old SlimeGlue land integration settings are ignored. Existing machines and items need no conversion.
