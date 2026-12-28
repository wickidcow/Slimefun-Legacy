"""Check staged assets or compare downloads against a saved GitHub release response. No network or writes."""
import argparse
import json
from pathlib import Path
import re

if __package__:
    from .stage_v86_translation import (
        CORE_VERSIONS, digest, load_approval, require, verify_core, verify_pair, verify_separation, verify_translation)
else:
    from stage_v86_translation import (
        CORE_VERSIONS, digest, load_approval, require, verify_core, verify_pair, verify_separation, verify_translation)

TAG = f"v{CORE_VERSIONS[0]}"
RELEASE = f"https://github.com/wickidcow/Slimefun-Legacy/releases/tag/{TAG}"
CORE = f"Slimefun-Legacy{CORE_VERSIONS[0]}.jar"
TRANSLATION = "SlimefunLegacyTranslation-1.0.0.jar"


def verify_release(lock, approval, release, directory, core_version=CORE_VERSIONS[0]):
    tag = f"v{core_version}"
    url = f"https://github.com/wickidcow/Slimefun-Legacy/releases/tag/{tag}"
    require(release.get("html_url") == url and release.get("tag_name") == tag
            and release.get("draft") is False and release.get("prerelease") is False
            and release.get("published_at") and release.get("target_commitish") == approval["core_source_commit"],
            f"Expected the published stable Legacy {core_version} release at the approved source")
    assets = release.get("assets")
    require(isinstance(assets, list), "Missing release assets")
    by_name = {}
    for asset in assets:
        name = asset.get("name")
        require(isinstance(name, str) and name not in by_name, "Missing or duplicate asset name")
        by_name[name] = asset
    bundle = select_bundle(by_name, core_version)
    expected = {core_name(core_version): "approved_core_sha256", TRANSLATION: "approved_jar_sha256",
                bundle: "approved_bundle_sha256"}
    for name, key in expected.items():
        asset = by_name[name]
        path = directory / name
        require(path.is_file() and asset.get("state") == "uploaded"
                and path.stat().st_size == asset.get("size") and path.stat().st_size > 0,
                f"Incomplete or missing asset {name}")
        require(asset.get("digest") == f"sha256:{approval.get(key)}", f"Unapproved release metadata for {name}")
    verify_files(lock, approval, directory, bundle, core_version)


def core_name(core_version):
    require(core_version in CORE_VERSIONS, "Unreviewed Legacy version")
    return f"Slimefun-Legacy{core_version}.jar"


def select_bundle(names, core_version):
    require({name for name in names if name.lower().endswith(".jar")} == {core_name(core_version), TRANSLATION},
            "Expected only the exact core and separate Translation jars")
    bundles = [name for name in names if re.fullmatch(r"(?:SFLAddons|SF_Addons)_[0-9.]+-[0-9.]+\.zip", name)]
    require(len(bundles) == 1, "Expected one Legacy addon bundle")
    return bundles[0]


def verify_files(lock, approval, directory, bundle, core_version):
    translation = (directory / TRANSLATION).read_bytes()
    require(digest(translation) == approval["approved_jar_sha256"], "Translation differs from approved jar")
    core = (directory / core_name(core_version)).read_bytes()
    verify_pair(approval, core, directory / bundle)
    verify_separation(core, directory / bundle)
    verify_core(core, core_version=core_version)
    verify_translation(translation, lock["version"])


def preflight(lock, approval, directory, core_version=CORE_VERSIONS[0]):
    require(directory.is_dir(), "Expected assembled release directory")
    bundle = select_bundle([path.name for path in directory.iterdir()], core_version)
    for name in (core_name(core_version), TRANSLATION, bundle):
        path = directory / name
        require(path.is_file() and not path.is_symlink(), f"Expected regular asset {name}")
    verify_files(lock, approval, directory, bundle, core_version)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preflight", action="store_true", help="Check the release directory before publishing")
    parser.add_argument("--approval-file", required=True, type=Path,
                        help="External exact-commit qualification receipt")
    parser.add_argument("--source-commit", required=True, help="Exact Legacy source commit")
    parser.add_argument("release_json", nargs="?", type=Path)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--core-version", choices=CORE_VERSIONS, default=CORE_VERSIONS[0],
                        help="Exact reviewed Legacy release version")
    args = parser.parse_args()
    lock = json.loads(Path(__file__).with_name("v86-translation.json").read_text(encoding="utf-8"))
    approval = load_approval(lock, args.approval_file, args.source_commit)
    if args.preflight:
        if args.release_json is not None:
            parser.error("Preflight takes only the assembled release directory")
        preflight(lock, approval, args.directory, args.core_version)
        print(f"Verified v{args.core_version} staged core, bundle and separate {TRANSLATION}")
        return
    if args.release_json is None:
        parser.error("Provide release JSON and downloads, or use --preflight")
    verify_release(lock, approval, json.loads(args.release_json.read_text(encoding="utf-8")), args.directory, args.core_version)
    print(f"Verified v{args.core_version} downloaded core, bundle and separate {TRANSLATION}")


if __name__ == "__main__":
    main()
