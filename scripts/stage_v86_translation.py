"""Build the separately installable Translation asset for Slimefun Legacy 4.1.86 through 4.1.91."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import BadZipFile, ZipFile


# These plugins manipulate inventories, permissions or test balances. They belong only on loopback fixtures.
TEST_PLUGINS = {"StackProbe": "StackProbe", "TranslationWireTest": "WirePlugin", "SftTestLedger": "Ledger"}
TEST_CLASSES = {f"test/{cls.lower()}.class" for cls in TEST_PLUGINS.values()}
TEST_JAR = re.compile(r"(?:%s)(?:[-_.0-9].*)?\.jar" % "|".join(TEST_PLUGINS), re.IGNORECASE)
TEST_DESCRIPTOR = re.compile(
    r"""^(?:name:\s*['"]?(?:%s)|main:\s*['"]?test\.(?:%s))\b"""
    % ("|".join(TEST_PLUGINS), "|".join(TEST_PLUGINS.values())), re.IGNORECASE | re.MULTILINE)


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


APPROVAL_DIGESTS = ("approved_jar_sha256", "approved_core_sha256", "approved_bundle_sha256")


def load_approval(lock, path, source_commit):
    require(path is not None and path.is_file(), "Final staging requires --approval-file")
    approval = json.loads(path.read_text(encoding="utf-8"))
    require(approval.get("schema") == 1, "Unsupported Translation approval receipt")
    require(lock.get("version") == "1.0.0" and approval.get("version") == lock["version"],
            "Translation is not qualified for publication")
    require(approval.get("translation_repository") == lock.get("repository")
            and approval.get("translation_revision") == lock.get("revision"),
            "Translation approval does not match the pinned source")
    require(re.fullmatch("[0-9a-f]{40}", str(source_commit or "")) is not None
            and approval.get("core_source_commit") == source_commit,
            "Translation approval does not match the exact core source")
    require(all(re.fullmatch("[0-9a-f]{64}", str(approval.get(field))) for field in APPROVAL_DIGESTS),
            "Translation approval is missing an exact artifact digest")
    return approval


def check_container(archive, label):
    """Inspect entries without extracting or executing the reviewed release inputs."""
    for entry in archive.infolist():
        name = entry.filename.replace("\\", "/").lower()
        require("dev/albionmc/translation/" not in name,
                f"Translation classes embedded in {label}")
        require(name not in TEST_CLASSES, f"Translation test fixture class embedded in {label}")
        if name in ("plugin.yml", "paper-plugin.yml"):
            descriptor = archive.read(entry).decode("utf-8")
            require(not TEST_DESCRIPTOR.search(descriptor), f"Translation test fixture embedded in {label}")
            require(not re.search(r"""(?im)^name:\s*['"]?Slimefun(?:Legacy)?Translation\b""", descriptor),
                    f"Translation plugin embedded in {label}")
        if name.endswith(".jar"):
            require(not TEST_JAR.fullmatch(Path(name).name),
                    f"Translation test fixture jar embedded in {label}")
            require("slimefunlegacytranslation" not in name and "slimefuntranslation" not in name,
                    f"Translation jar embedded in {label}")
            with ZipFile(io.BytesIO(archive.read(entry))) as child:
                check_container(child, f"{label}/{entry.filename}")


def verify_separation(core_bytes, bundle):
    try:
        with ZipFile(io.BytesIO(core_bytes)) as core:
            check_container(core, "Legacy core")
        with ZipFile(bundle) as addons:
            require(any(name.lower().endswith(".jar") for name in addons.namelist()), "Empty addon bundle")
            check_container(addons, "addon bundle")
    except BadZipFile as exc:
        raise SystemExit(f"Unreadable release archive: {exc}") from exc


def verify_pair(approval, core_bytes, bundle):
    require(approval.get("approved_core_sha256") == digest(core_bytes),
            "Legacy core differs from the tested release candidate")
    require(bundle is not None and bundle.is_file(), "Final staging requires --addon-bundle")
    with bundle.open("rb") as archive:
        checksum = hashlib.sha256()
        for block in iter(lambda: archive.read(1024 * 1024), b""):
            checksum.update(block)
    require(approval.get("approved_bundle_sha256") == checksum.hexdigest(),
            "Addon archive differs from the tested release candidate")


CORE_VERSIONS = ("4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91")


def verify_core(core_bytes, preview=False, core_version=CORE_VERSIONS[0]):
    require(core_version in CORE_VERSIONS, "Unreviewed Legacy version")
    with ZipFile(io.BytesIO(core_bytes)) as core:
        require(core.namelist().count("plugin.yml") == 1, "Expected one Legacy descriptor")
        lines = core.read("plugin.yml").decode().splitlines()
        require("name: Slimefun" in lines and
                "website: https://github.com/wickidcow/Slimefun-Legacy" in lines and
                "io/github/thebusybiscuit/slimefun4/core/services/stability/ItemPresentationDoctor.class" in core.namelist(),
                "Expected Slimefun Legacy")
        versions = [line for line in lines if line.startswith("version:")]
        require(versions == [f"version: {core_version}"]
                or (preview and core_version == "4.1.86" and versions == ["version: 4.1.85"]),
                "Unexpected Legacy version")


def verify_translation(data, version, expected_descriptor=None):
    with ZipFile(io.BytesIO(data)) as plugin:
        names = plugin.namelist()
        entry = "dev/albionmc/translation/LegacyTranslation.class"
        require(entry in names and "plugin.yml" in names and len(names) == len(set(names)),
                "Invalid entry point or duplicate files")
        for name in names:
            require(name.endswith("/") or name in ("META-INF/MANIFEST.MF", "plugin.yml") or
                    (name.startswith("dev/albionmc/translation/") and name.endswith(".class")),
                    f"Unexpected payload {name}")
        descriptor = plugin.read("plugin.yml")
        if expected_descriptor is not None:
            require(descriptor == expected_descriptor, "Wrong plugin descriptor")
        lines = descriptor.decode().splitlines()
        for key, value in (("name", "SlimefunLegacyTranslation"), ("version", version),
                           ("main", "dev.albionmc.translation.LegacyTranslation"), ("depend", "[Slimefun]")):
            require([line for line in lines if line.startswith(key + ":")] == [f"{key}: {value}"],
                    f"Wrong Translation descriptor field {key}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path, help="SFL_SlimefunTranslation checkout")
    parser.add_argument("output", type=Path, help="New staging directory")
    parser.add_argument("--preview", action="store_true", help="Allow development builds for isolated tests")
    parser.add_argument("--addon-bundle", type=Path, help="Exact tested addon archive for final staging")
    parser.add_argument("--approval-file", type=Path, help="External exact-commit qualification receipt")
    parser.add_argument("--core-version", choices=CORE_VERSIONS, default=CORE_VERSIONS[0],
                        help="Exact reviewed Legacy release version")
    args = parser.parse_args()
    lock = json.loads(Path(__file__).with_name("v86-translation.json").read_text())
    version = lock["version"]
    require(not (args.preview and args.approval_file), "Preview staging cannot consume a release approval")
    approval = None if args.preview else load_approval(lock, args.approval_file, os.environ.get("SOURCE_COMMIT"))
    core_bytes = Path(os.environ["LEGACY_JAR"]).read_bytes()
    if not args.preview:
        verify_pair(approval, core_bytes, args.addon_bundle)
    if args.addon_bundle is not None:
        verify_separation(core_bytes, args.addon_bundle)
    verify_core(core_bytes, args.preview, args.core_version)
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for name, expected in lock["files"].items():
            data = (args.checkout / name).read_bytes()
            require(digest(data) == expected, f"Source mismatch at {name}")
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
        # Compile against the same bytes that passed the Legacy and release checks.
        core_path = root / "Slimefun.jar"
        core_path.write_bytes(core_bytes)
        subprocess.run(["bash", "legacy/build.sh"], cwd=root, check=True,
                       env={**os.environ, "LEGACY_JAR": str(core_path.resolve())})
        jar = root / "legacy/build" / f"SlimefunLegacyTranslation-{version}.jar"
        data = jar.read_bytes()
        verify_translation(data, version, (root / "legacy/plugin.yml").read_bytes())
        checksum = digest(data)
        if not args.preview:
            require(checksum == approval["approved_jar_sha256"], "Unqualified binary")
        args.output.mkdir(parents=True, exist_ok=False)
        (args.output / jar.name).write_bytes(data)
        (args.output / "SHA256SUMS.txt").write_text(f"{checksum}  {jar.name}\n")
        print(lock["revision"], jar.name, checksum)


if __name__ == "__main__":
    main()
