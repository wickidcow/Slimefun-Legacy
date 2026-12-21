"""Build the separately installable Translation asset for Slimefun Legacy 4.1.86."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path, help="SFL_SlimefunTranslation checkout")
    parser.add_argument("output", type=Path, help="New staging directory")
    parser.add_argument("--preview", action="store_true", help="Allow development builds for isolated tests")
    args = parser.parse_args()
    lock = json.loads(Path(__file__).with_name("v86-translation.json").read_text())
    version = lock["version"]
    if not args.preview:
        require(version == "1.0.0" and lock.get("approved_jar_sha256"),
                "Translation is not qualified for publication")
    with ZipFile(os.environ["LEGACY_JAR"]) as core:
        lines = core.read("plugin.yml").decode().splitlines()
        require("name: Slimefun" in lines and
                "website: https://github.com/wickidcow/Slimefun-Legacy" in lines and
                "io/github/thebusybiscuit/slimefun4/core/services/stability/ItemPresentationDoctor.class" in core.namelist(),
                "Expected Slimefun Legacy")
        require("version: 4.1.86" in lines or (args.preview and "version: 4.1.85" in lines),
                "Unexpected Legacy version")
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for name, expected in lock["files"].items():
            data = (args.checkout / name).read_bytes()
            require(digest(data) == expected, f"Source mismatch at {name}")
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
        subprocess.run(["bash", "legacy/build.sh"], cwd=root, check=True)
        jar = root / "legacy/build" / f"SlimefunLegacyTranslation-{version}.jar"
        with ZipFile(jar) as plugin:
            names = plugin.namelist()
            entry = "dev/albionmc/translation/LegacyTranslation.class"
            require(entry in names and len(names) == len(set(names)), "Invalid entry point or duplicate files")
            for name in names:
                require(name.endswith("/") or name in ("META-INF/MANIFEST.MF", "plugin.yml") or
                        (name.startswith("dev/albionmc/translation/") and name.endswith(".class")),
                        f"Unexpected payload {name}")
            descriptor = plugin.read("plugin.yml")
            require(descriptor == (root / "legacy/plugin.yml").read_bytes() and
                    f"version: {version}" in descriptor.decode().splitlines(), "Wrong plugin descriptor")
        data = jar.read_bytes()
        checksum = digest(data)
        if not args.preview:
            require(checksum == lock["approved_jar_sha256"], "Unqualified binary")
        args.output.mkdir(parents=True, exist_ok=False)
        (args.output / jar.name).write_bytes(data)
        (args.output / "SHA256SUMS.txt").write_text(f"{checksum}  {jar.name}\n")
        print(lock["revision"], jar.name, checksum)


if __name__ == "__main__":
    main()
