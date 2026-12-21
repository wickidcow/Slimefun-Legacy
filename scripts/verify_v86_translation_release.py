"""Check a saved GitHub release response and freshly downloaded assets. No network or writes."""
import argparse
import json
from pathlib import Path
import re

if __package__:
    from .stage_v86_translation import digest, require, verify_pair, verify_separation
else:
    from stage_v86_translation import digest, require, verify_pair, verify_separation

TAG = "v4.1.86"
RELEASE = f"https://github.com/wickidcow/Slimefun-Legacy/releases/tag/{TAG}"
CORE = "Slimefun-Legacy4.1.86.jar"
TRANSLATION = "SlimefunLegacyTranslation-1.0.0.jar"


def verify_release(lock, release, directory):
    require(lock.get("version") == "1.0.0" and lock.get("approved_jar_sha256"),
            "Translation is not qualified for publication")
    require(release.get("html_url") == RELEASE and release.get("tag_name") == TAG
            and release.get("draft") is False and release.get("prerelease") is False
            and release.get("published_at"), "Expected the published stable Legacy 4.1.86 release")
    assets = release.get("assets")
    require(isinstance(assets, list), "Missing release assets")
    by_name = {}
    for asset in assets:
        name = asset.get("name")
        require(isinstance(name, str) and name not in by_name, "Missing or duplicate asset name")
        by_name[name] = asset
    require({name for name in by_name if name.lower().endswith(".jar")} == {CORE, TRANSLATION},
            "Expected only the exact core and separate Translation jars")
    bundles = [name for name in by_name if re.fullmatch(r"(?:SFLAddons|SF_Addons)_[0-9.]+-[0-9.]+\.zip", name)]
    require(len(bundles) == 1, "Expected one Legacy addon bundle")
    bundle = bundles[0]
    expected = {CORE: "approved_core_sha256", TRANSLATION: "approved_jar_sha256",
                bundle: "approved_bundle_sha256"}
    for name, key in expected.items():
        asset = by_name[name]
        path = directory / name
        require(path.is_file() and asset.get("state") == "uploaded"
                and path.stat().st_size == asset.get("size") and path.stat().st_size > 0,
                f"Incomplete or missing asset {name}")
        require(asset.get("digest") == f"sha256:{lock.get(key)}", f"Unapproved release metadata for {name}")
    require(digest((directory / TRANSLATION).read_bytes()) == lock["approved_jar_sha256"],
            "Downloaded Translation differs from approved jar")
    core = (directory / CORE).read_bytes()
    verify_pair(lock, core, directory / bundle)
    verify_separation(core, directory / bundle)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release_json", type=Path)
    parser.add_argument("downloads", type=Path)
    args = parser.parse_args()
    lock = json.loads(Path(__file__).with_name("v86-translation.json").read_text(encoding="utf-8"))
    verify_release(lock, json.loads(args.release_json.read_text(encoding="utf-8")), args.downloads)
    print(f"Verified {TAG} downloaded core, bundle and separate {TRANSLATION}")


if __name__ == "__main__":
    main()
