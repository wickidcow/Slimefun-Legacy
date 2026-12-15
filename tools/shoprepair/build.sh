#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
: "${PAPER_HOME:?Set PAPER_HOME to a Paper server directory with libraries}"
: "${SLIMEFUN_JAR:?Set SLIMEFUN_JAR to your Slimefun Legacy jar path}"
: "${HIKARI_JAR:?Set HIKARI_JAR to your QuickShop-Hikari jar path}"
mkdir -p build/classes
CP="$SLIMEFUN_JAR:$HIKARI_JAR:$(find "$PAPER_HOME/libraries" -name '*.jar' | paste -sd :)"
javac --release 25 -encoding UTF-8 -proc:none -cp "$CP" -d build/classes src/main/java/dev/shoprepair/Repair.java
jar cf build/QuickShop_Hikari_Repair-0.2.0-rc2.jar -C src/main/resources plugin.yml -C src/main/resources legacy-v84.tsv -C build/classes dev/shoprepair
