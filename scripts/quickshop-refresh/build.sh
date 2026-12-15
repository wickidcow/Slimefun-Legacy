#!/usr/bin/env bash
# Pass a stopped disposable Paper server folder, an exact core jar, and an exact Hikari jar.
set -euo pipefail
[[ $# == 3 ]] || { echo "Usage: bash build.sh SERVER CORE_JAR HIKARI_JAR" >&2; exit 2; }
server=$(realpath "$1")
core=$(realpath "$2")
qs=$(realpath "$3")
here=$(cd "$(dirname "$0")" && pwd)
[[ $(sha256sum "$core" | cut -d' ' -f1) == e2de616120b41ab90094720e679ca18a2627d260ac2883b39a7026b6da00ef63 ]]
[[ $(sha256sum "$qs" | cut -d' ' -f1) == 71426669cb38edd7dda09c2a969ae8288fc29790e859d972b4cb79b7f61e4294 ]]
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cp="$qs:$core:$(find -L "$server/libraries" -name '*.jar' -print | LC_ALL=C sort | paste -sd: -)"
javac --release 25 -proc:none -cp "$cp" -d "$tmp" "$here"/{ListingPolicy,ShopImage,ShopRefresh}.java
jar --create --file SFShopRefresh-0.1.0-test.1.jar --date=2026-12-15T00:00:00Z -C "$tmp" local -C "$here" plugin.yml
javac --release 25 -proc:none -cp "$tmp:$cp" -d "$tmp" "$here/RefreshChecks.java"
sha256sum SFShopRefresh-0.1.0-test.1.jar
