# Geyser inventory mapping check

Use Java 25 in a disposable directory. Copy `NativeGeyserMappingProbe.java` into it and set `PACK` to the absolute path of a staged `SlimefunLegacyRP_Geyser.zip`. Run the commands below from that directory. The first command downloads the official Geyser Standalone 2.12.2 build 1333. Check the digest before compiling or running the probe. The probe runs offline and reads the ZIP in place.

```sh
curl -fLSs https://download.geysermc.org/v2/projects/geyser/versions/2.12.2/builds/1333/downloads/standalone -o geyser.jar
echo 'd4175b4346180deab0a5d2dce6a51d0844f3f82c39f3e4158dff353c089cb310  geyser.jar' | sha256sum -c -
javac -proc:none -cp geyser.jar NativeGeyserMappingProbe.java
java -Xmx240m -cp geyser.jar:. NativeGeyserMappingProbe "$PACK"
```

The probe pins each review ZIP by SHA-256. It expects 2,601 Slimefun definitions in the cube review (8f3b7a89) and 2,607 in the Infinity inventory review (0dbd26a7). Both require all 507 Valhalla definitions. Check future candidates separately before adding a new digest and count.

The process fails if any declared item definition loses at its own threshold. It also fails if the item reader discards a row, changes the advertised icon or priority, or returns an unexpected numeric predicate. Check the printed ZIP digest and counts against the matching staging manifest. Run the pack verifier separately for archive contents, carrier coverage, asset identity and review status.

## Scope

The probe uses Geyser’s provider registry, version 2 item reader, predicate implementations and item registration comparator. It constructs a sorted group per Java carrier using the declared default item model. It checks the first definition passing all predicates at each mapping’s declared first numeric value. Two external crossbow tests supply their respective projectile types. Only the provider lookup, numeric component and projectile context are simulated. The comparator is internal to Geyser, so recheck its behavior and the translator when changing versions.

In this build a legacy numeric predicate accepts every value at or above its threshold. A passing result establishes that each tested definition wins at its own value. It cannot prove the intended fallback between thresholds, compatibility with custom server mappings, or behavior on a running client. The probe does not register items with a live server, load a player session, fetch textures, check skull mappings or render the pack.
