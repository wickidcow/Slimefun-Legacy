#!/usr/bin/env python3
"""Run the release shell offline. All archives, receipts and GitHub responses are synthetic."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile

if __package__:
    from .verify_sfl_release_assets import CARRIED_GEYSER_PIN
else:
    from verify_sfl_release_assets import CARRIED_GEYSER_PIN

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = (ROOT / ".github/workflows/reproducible-release.yml").read_text()
CARRY = "Carry unchanged optional server-side resource ZIP"
PREFLIGHT = "Refuse unqualified v84 pack acceptance before expensive release builds"
STAGE = "Require qualified v84 pack set from exact official source"
PUBLISH = "Publish exact validated Java-only core release"
VERIFY = "Verify release assets without mutation"
GEYSER = "SlimefunLegacyRP_Geyser.zip"
JAVA = "SlimefunLegacyRPv2.zip"
MODELS = "SlimefunRP-item-models-yml.zip"
BUNDLE = "SF_Addons_1.21.11-26.3.zip"
RECEIPT = "build/release-verification/v84-pack-set.json"
RUNTIME = "build/release-runtime-evidence/release-runtime-evidence.json"


def workflow_step(name):
    marker = "      - name: " + name + "\n"
    if WORKFLOW.count(marker) != 1:
        raise AssertionError("Expected one workflow step named " + name)
    return WORKFLOW.split(marker, 1)[1].split("\n      - name: ", 1)[0]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


FAKE_GH = r'''#!/usr/bin/env python3
import json, os, shutil, sys
from pathlib import Path
args = sys.argv[1:]
with open("calls.jsonl", "a") as log:
    log.write(json.dumps(args) + "\n")
repo = os.environ["GITHUB_REPOSITORY"]
tag = "v" + os.environ["LEGACY_ARTIFACT_VERSION"]
source = os.environ["GEYSER_SOURCE_TAG"]
if args == ["api", f"repos/{repo}/git/ref/heads/master", "--jq", ".object.sha"]:
    print(os.environ["GITHUB_SHA"])
elif args == ["api", f"repos/{repo}/releases/tags/{source}"]:
    print(Path("source.json").read_text())
elif args == ["api", f"repos/{repo}/releases/tags/{tag}"]:
    print(Path("target.json").read_text())
elif args == ["release", "view", tag, "--repo", repo]:
    sys.exit(0 if os.environ.get("EXISTS") else 1)
elif args == ["release", "view", tag, "--repo", repo, "--json", "assets", "--jq", ".assets[].name"]:
    for row in json.loads(Path("target.json").read_text())["assets"]:
        print(row["name"])
elif args[:2] == ["release", "download"] and args[2] in (tag, source) and args[3:6] == ["--repo", repo, "--pattern"]:
    name = args[6]
    folder = "source" if args[2] == source else "target"
    shutil.copyfile(Path(folder) / name, Path(args[args.index("--dir") + 1]) / name)
elif args[:3] == ["release", "create", tag]:
    for filename in args[3:args.index("--repo")]:
        if not Path(filename).is_file():
            sys.exit("Missing upload: " + filename)
else:
    sys.exit("Unexpected gh invocation: " + repr(args))
'''

FAKE_GIT = '''#!/bin/bash
case "$*" in
  "rev-parse HEAD") echo "$GITHUB_SHA" ;;
  "rev-list -n 1 v$LEGACY_ARTIFACT_VERSION") echo "$TAG_SHA" ;;
  "rev-parse -q --verify refs/tags/v$LEGACY_ARTIFACT_VERSION") exit 1 ;;
  *) exit 2 ;;
esac
'''


class BedrockReleaseWorkflowTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="release-shell-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        for folder in ("bin", "scripts", "compatibility", "source", "target", "dist", "tmp", "docs/releases",
                       "build/release-verification", "build/release-runtime-evidence"):
            (self.root / folder).mkdir(parents=True)
        (self.root / "scripts/v86-translation.json").write_text(json.dumps({
            "repository": "wickidcow/SFL_SlimefunTranslation",
            "revision": "b" * 40,
            "version": "1.0.0",
        }))
        for name, body in (("git", FAKE_GIT), ("gh", FAKE_GH)):
            path = self.root / "bin" / name
            path.write_text(body)
            path.chmod(0o755)
        env = WORKFLOW.split("\nenv:\n", 1)[1].split("\n\n", 1)[0]
        self.env = dict(re.findall(r'^  ([A-Z0-9_]+): "?([^"\n]+)"?$', env, re.MULTILINE))
        self.env.update(
            PATH=f"{self.root}/bin:{Path(sys.executable).parent}:/usr/bin:/bin",
            GITHUB_REPOSITORY="fixture/offline", GITHUB_EVENT_NAME="workflow_dispatch",
            GITHUB_REF="refs/heads/master", GITHUB_SHA="a" * 40, TAG_SHA="a" * 40, RELEASE_APPROVED="true",
            GITHUB_ENV=str(self.root / "env"), GITHUB_STEP_SUMMARY=str(self.root / "summary"),
            RUNNER_TEMP=str(self.root / "tmp"), PYTHONOPTIMIZE=str(sys.flags.optimize),
        )
        self.dist = self.root / "dist"
        self.log = self.root / "calls.jsonl"

    def run_step(self, name):
        self.log.unlink(missing_ok=True)
        body = workflow_step(name).split("\n        run: ", 1)[1]
        command = textwrap.dedent(body[2:]) if body.startswith("|\n") else body.strip()
        return subprocess.run(["bash", "-c", command], cwd=self.root, env=self.env,
                              capture_output=True, text=True, timeout=15)

    def calls(self):
        return [json.loads(line) for line in self.log.read_text().splitlines()] if self.log.exists() else []

    def assert_read_only(self):
        for call in self.calls():
            if call[0] == "api":
                self.assertIn(call[2:], ([], ["--jq", ".object.sha"]))
            else:
                self.assertIn(call[:2], (["release", "view"], ["release", "download"]))

    def test_version_routing_and_future_release_guard(self):
        self.assertIn("if: env.LEGACY_ARTIFACT_VERSION != '4.1.84' && env.LEGACY_ARTIFACT_VERSION != '4.1.85'", workflow_step(CARRY))
        for step in (PREFLIGHT, STAGE):
            self.assertIn("if: env.LEGACY_ARTIFACT_VERSION == '4.1.84' || env.LEGACY_ARTIFACT_VERSION == '4.1.85'", workflow_step(step))
        for version in ("4.1.83", "4.1.84", "4.1.85", "4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91", "4.1.92", "4.1.085"):
            with self.subTest(version=version):
                (self.root / "gradle.properties").write_text("projectVersion=" + version + "\n")
                output = self.root / "env"
                output.unlink(missing_ok=True)
                result = self.run_step("Resolve Slimefun Legacy version")
                if version in ("4.1.92", "4.1.085"):
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn("requires a reviewed resource-pack contract", result.stderr)
                    self.assertFalse(output.exists())
                else:
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertIn("LEGACY_ARTIFACT_VERSION=" + version, output.read_text())
                    if version in ("4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91"):
                        self.assertIn("TRANSLATION_REVISION=" + "b" * 40, output.read_text())
                self.assertEqual([], self.calls())

    def test_legacy_carry_still_uses_exact_historical_source(self):
        pin = CARRIED_GEYSER_PIN
        self.assertEqual(GEYSER, self.env["CANONICAL_GEYSER_PACK"])
        for key, expected in (("TAG", pin["target_tag"]), ("RELEASE_ID", pin["target_release_id"]),
                              ("ASSET_ID", pin["target_asset_id"]), ("SIZE", pin["size"]),
                              ("SHA256", pin["digest"].removeprefix("sha256:"))):
            self.assertEqual(str(expected), self.env["GEYSER_SOURCE_" + key])

    def prepare_carry(self, corrupt=False):
        self.env["LEGACY_ARTIFACT_VERSION"] = "4.1.83"
        path = self.root / "source" / GEYSER
        with zipfile.ZipFile(path, "w") as z:
            z.writestr("fixture.txt", "synthetic drop-in")
        if corrupt:
            path.write_bytes(b"invalid ZIP with matching size and digest pins")
        self.env.update(GEYSER_SOURCE_SIZE=str(path.stat().st_size), GEYSER_SOURCE_SHA256=sha(path))
        asset = dict(name=GEYSER, id=int(self.env["GEYSER_SOURCE_ASSET_ID"]), state="uploaded",
                     size=path.stat().st_size, digest="sha256:" + sha(path))
        return dict(tag_name=self.env["GEYSER_SOURCE_TAG"], id=int(self.env["GEYSER_SOURCE_RELEASE_ID"]),
                    draft=False, prerelease=False, assets=[asset])

    def test_historical_carry_requires_unique_exact_published_metadata_before_download(self):
        source = self.prepare_carry()
        asset = source["assets"][0]
        changes = [{"id": 1}, {"tag_name": "v4.1.77"}, {"draft": True}, {"prerelease": True},
                   {"assets": []}, {"assets": [asset, asset]}]
        changes.extend({"assets": [dict(asset, **change)]} for change in (
            {"id": 2}, {"name": "obsolete.zip"}, {"state": "new"}, {"size": 1}, {"digest": "sha256:" + "0" * 64}))
        for change in changes:
            with self.subTest(change=change):
                (self.root / "source.json").write_text(json.dumps(dict(source, **change)))
                result = self.run_step(CARRY)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual([["api", "repos/fixture/offline/releases/tags/v4.1.78"]], self.calls())
                self.assertEqual([], list(self.dist.iterdir()))

    def test_changed_missing_or_invalid_historical_zip_never_stages(self):
        path = self.root / "source" / GEYSER
        for change in ("same-size", "truncated", "missing", "invalid-zip"):
            with self.subTest(change=change):
                source = self.prepare_carry(corrupt=change == "invalid-zip")
                (self.root / "source.json").write_text(json.dumps(source))
                if change == "same-size":
                    with zipfile.ZipFile(path, "w") as z:
                        z.writestr("fixture.txt", "alternate drop-in")
                    self.assertEqual(source["assets"][0]["size"], path.stat().st_size)
                elif change == "truncated":
                    path.write_bytes(path.read_bytes()[:-1])
                elif change == "missing":
                    path.unlink()
                result = self.run_step(CARRY)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(["release", "download", "v4.1.78"], self.calls()[-1][:3])
                self.assert_read_only()
                self.assertEqual([], list(self.dist.iterdir()))

    def test_unqualified_v84_stops_before_any_carry_or_download(self):
        for path in (ROOT / "scripts").glob("*_v84_*.py"):
            if not path.name.startswith("test_"):
                shutil.copyfile(path, self.root / "scripts" / path.name)
        manifest = json.loads((ROOT / "compatibility/v84-pack-set.json").read_text())
        self.prepare_inputs("4.1.84")
        reviews = ("java_client", "geyser_runtime", "bedrock_client", "distribution_rights", "official_source")
        manifest["review_evidence"] = dict.fromkeys(reviews, "synthetic fixture")
        manifest["assets"]["geyser"]["sha256"] = self.env["GEYSER_SOURCE_SHA256"]
        for status, error in (("STAGING", "v84 pack set not qualified"),
                              ("VERIFIED", "Historical Geyser carry refused")):
            manifest["status"] = status
            (self.root / "compatibility/v84-pack-set.json").write_text(json.dumps(manifest))
            for step in (PREFLIGHT, STAGE):
                with self.subTest(status=status, step=step):
                    result = self.run_step(step)
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn(error, result.stderr)
                    self.assertEqual([], self.calls())
                    self.assertEqual({self.core, BUNDLE}, {p.name for p in self.dist.iterdir()})

    def prepare_inputs(self, version):
        self.core = f"Slimefun-Legacy{version}.jar"
        self.env.update(LEGACY_ARTIFACT_VERSION=version, OUTPUT_NAME=self.core)
        (self.root / f"docs/releases/{version}.md").write_text("Offline fixture")
        for name in (self.core, BUNDLE):
            (self.dist / name).write_bytes(name.encode())

    def check_create(self, files):
        result = self.run_step(PUBLISH)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        tag = "v" + self.env["LEGACY_ARTIFACT_VERSION"]
        calls = [call for call in self.calls() if call[0] == "release" and call[1] != "view"]
        self.assertEqual(1, len(calls))
        args = calls[0]
        self.assertEqual(["release", "create", tag] + ["dist/" + name for name in files], args[:args.index("--repo")])
        self.assertEqual("fixture/offline", args[args.index("--repo") + 1])
        self.assertEqual(self.env["GITHUB_SHA"], args[args.index("--target") + 1])
        self.assertNotIn("--clobber", args)

    def test_historical_create_carries_only_the_four_expected_files(self):
        (self.root / "source.json").write_text(json.dumps(self.prepare_carry()))
        result = self.run_step(CARRY)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assert_read_only()
        self.assertEqual((self.root / "source" / GEYSER).read_bytes(), (self.dist / GEYSER).read_bytes())
        self.prepare_inputs("4.1.83")
        (self.dist / "SlimefunLegacyRP.zip").write_bytes(b"legacy player pack")
        self.check_create([self.core, BUNDLE, "SlimefunLegacyRP.zip", GEYSER])

    def prepare_v84(self, version="4.1.84"):
        self.prepare_inputs(version)
        self.files = [self.core, BUNDLE, JAVA, MODELS, GEYSER]
        for name in (JAVA, MODELS, GEYSER):
            (self.dist / name).write_bytes(("synthetic v84 " + name).encode())
        for name in self.files:
            shutil.copyfile(self.dist / name, self.root / "target" / name)
        self.assets = [dict(name=name, digest="sha256:" + sha(self.dist / name)) for name in self.files]
        (self.root / "target.json").write_text(json.dumps({"assets": self.assets}))

    def prepare_publication(self, version="4.1.84"):
        self.prepare_v84(version)
        # Stand in for external pack qualification only. The actual acceptance gates have
        # their own archive fixtures. These doubles require the correct publication arguments.
        scripts = self.root / "scripts"
        for name in ("verify_v84_staged_receipt.py", "promote_v84_assets.py"):
            shutil.copyfile(ROOT / "scripts" / name, scripts / name)
        (scripts / "verify_v84_pack_set.py").write_text("""
import os, sys
expected = ["--manifest", "compatibility/v84-pack-set.json", "--source-map", "src/main/resources/item-models.yml",
            "--java", "dist/SlimefunLegacyRPv2.zip", "--models", "dist/SlimefunRP-item-models-yml.zip",
            "--geyser", "dist/SlimefunLegacyRP_Geyser.zip", "--release-dir", "dist",
            "--core-version", os.environ["LEGACY_ARTIFACT_VERSION"]]
if sys.argv[1:] != expected or os.environ.get("REFUSE_PACK"):
    sys.exit("Pack rejected by fixture")
""")
        (scripts / "stage_v84_pack_set.py").write_text("""
import json, os, sys
from pathlib import Path
from verify_v84_staged_receipt import verify
expected = ["--root", ".", "--dist", "dist", "--core-version", os.environ["LEGACY_ARTIFACT_VERSION"],
            "--verify-receipt", "build/release-verification/v84-pack-set.json"]
if sys.argv[1:] != expected:
    sys.exit("Unexpected receipt arguments")
verify(Path("dist"), json.loads(Path(sys.argv[-1]).read_text()), "fixture",
       json.loads(Path("pins.json").read_text()), (os.environ["OUTPUT_NAME"], "SF_Addons_1.21.11-26.3.zip"),
       lambda: "fixture-assets")
""")
        hashes = {name: sha(self.dist / name) for name in self.files}
        (self.root / "pins.json").write_text(json.dumps({name: hashes[name] for name in (JAVA, MODELS, GEYSER)}))
        pack_receipt = dict(source="fixture", assets="fixture-assets", file_sha256=hashes)
        (self.root / RECEIPT).write_text(json.dumps(pack_receipt))
        source = self.env["GITHUB_SHA"]
        inputs = {role: dict(bytes=(self.dist / name).stat().st_size, sha256=hashes[name])
                  for role, name in (("core", self.core), ("bundle", BUNDLE))}
        runtime = dict(schema=1, source=source, status="PASS", release_inputs=inputs)
        for key, status in (("native", "PASS_EXACT_RELEASE_NATIVE_PAIR"), ("full_stack", "PASS")):
            runtime[key] = dict(schema=1, source=source, status=status, **inputs)
        runtime["live_monitor"] = dict(source=source, status="PASS_EXACT_RELEASE_LIVE_MONITOR",
                                       core_sha256=hashes[self.core])
        (self.root / RUNTIME).write_text(json.dumps(runtime))

    def test_v84_create_has_exactly_five_separate_files(self):
        self.prepare_publication()
        self.check_create(self.files)

    def test_v85_requires_five_files_and_its_own_core_receipt(self):
        self.prepare_publication("4.1.85")
        self.check_create(self.files)
        self.assertIn("Slimefun-Legacy4.1.85.jar", self.files)

    def test_publish_and_verify_require_approved_manual_master_dispatch(self):
        self.prepare_publication()
        for key, value in (("GITHUB_EVENT_NAME", "push"), ("GITHUB_REF", "refs/heads/other"),
                           ("RELEASE_APPROVED", "false")):
            old = self.env[key]
            self.env[key] = value
            for step in (PUBLISH, VERIFY):
                with self.subTest(key=key, step=step):
                    self.assertNotEqual(0, self.run_step(step).returncode)
                    self.assertEqual([], self.calls())
            self.env[key] = old

    def test_v84_pack_and_both_receipts_are_required_before_creation(self):
        self.prepare_publication()
        self.env["REFUSE_PACK"] = "1"
        result = self.run_step(PUBLISH)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Pack rejected by fixture", result.stderr)
        self.assertEqual([], self.calls())
        del self.env["REFUSE_PACK"]
        (self.dist / GEYSER).write_bytes(b"changed since staging")
        result = self.run_step(PUBLISH)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Staged release bytes changed before publication: " + GEYSER, result.stderr)
        self.assert_read_only()
        shutil.copyfile(self.root / "target" / GEYSER, self.dist / GEYSER)
        runtime = json.loads((self.root / RUNTIME).read_text())
        runtime["source"] = "b" * 40
        (self.root / RUNTIME).write_text(json.dumps(runtime))
        result = self.run_step(PUBLISH)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Missing successful exact-source runtime evidence", result.stderr)
        self.assert_read_only()

    def test_existing_release_never_uploads_replaces_or_deletes_assets(self):
        self.prepare_publication()
        self.env["EXISTS"] = "1"
        result = self.run_step(PUBLISH)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("already exists at identical source", result.stdout)
        self.assert_read_only()
        self.env["TAG_SHA"] = "b" * 40
        result = self.run_step(PUBLISH)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Refusing to overwrite", result.stderr)
        self.assert_read_only()

    def test_published_v84_geyser_metadata_and_download_must_both_match(self):
        self.prepare_v84()
        result = self.run_step(VERIFY)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("Updated optional Geyser pack: " + GEYSER, (self.root / "summary").read_text())
        self.assert_read_only()
        for change in ("missing", "legacy-extra", "wrong-name", "digest", "bytes"):
            with self.subTest(change=change):
                assets = [dict(row) for row in self.assets]
                if change == "missing":
                    assets.pop()
                elif change == "legacy-extra":
                    assets.append(dict(name="SFL_AddonsNDependencies.zip"))
                elif change == "wrong-name":
                    assets[-1]["name"] = "SFL_GEYSER_RP_experimental_v1.0.3_complete.zip"
                elif change == "digest":
                    assets[-1]["digest"] = CARRIED_GEYSER_PIN["digest"]
                else:
                    (self.root / "target" / GEYSER).write_bytes(b"substituted after upload")
                metadata = self.root / "target.json"
                before = json.dumps({"assets": assets})
                metadata.write_text(before)
                result = self.run_step(VERIFY)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(before, metadata.read_text())
                self.assert_read_only()
                if change == "bytes":
                    self.assertIn("Published Java release bytes changed: " + GEYSER, result.stderr)
                else:
                    self.assertFalse(any(call[:2] == ["release", "download"] for call in self.calls()))
                    if change == "digest":
                        self.assertIn("Published Java release digest mismatch: " + GEYSER, result.stderr)


if __name__ == "__main__":
    unittest.main(argv=[sys.argv[0]], verbosity=2)
