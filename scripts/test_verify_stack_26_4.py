"""Reject inconsistent experimental full-stack launchers, logs and installed plugins."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import verify_stack_26_4 as stack


class ExperimentalStackTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_pins_and_no_fallback(self):
        row = stack.paper_pin()
        path = self.root / "pins.json"
        for rows in ([], [row, row], [dict(row, experimental=False)], [dict(row, sha256="xyz")],
                     [dict(row, url=row["url"] + "?latest")], [dict(row, size=True)], [dict(row, java="21")]):
            path.write_text(json.dumps({"additional_numeric_runtimes": rows, "runtimes": [row]}))
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                stack.paper_pin(path)

    def test_purpur_launchers_are_version_specific_and_do_not_follow_latest(self):
        for version, build, size, sha in (
            ("26.4", "2667", 58579711, "0a0720b1cb2f372c6f4c9019b390e5eb38fbfa30a222c6e79798ccd571733b03"),
            ("26.4.1", "2669", 58656012, "4c6e57420e29dde177ce2650f1701d0e7c70a9849c263eff9a9c3f8e1939983d"),
        ):
            name, actual, channel, row = stack.profile("purpur", version)
            self.assertEqual(("Purpur", build, "experimental"), (name, actual, channel))
            self.assertEqual(f"https://api.purpurmc.org/v2/purpur/{version}/{build}/download", row["url"])
            self.assertEqual((size, sha), (row["size"], row["sha256"]))
            self.assertTrue(row["experimental"])
            self.assertEqual("25", row["java"])
        for software, version in [("purpur", "26.4.2"), ("leaf", "26.4.1"), ("folia", "26.4")]:
            with self.subTest(software=software, version=version), self.assertRaises(ValueError):
                stack.profile(software, version)

    def test_all_45_installed_files_are_checked(self):
        root = self.root
        plugins = root / "plugins"
        plugins.mkdir()
        (root / "bundle").mkdir()
        for path in (root / "server.jar", plugins / "Slimefun-Legacy-full-stack.jar", plugins / "WorldEdit-runtime.jar"):
            path.write_bytes(b"test")
        rows = []
        names = []
        for index in range(45):
            file = f"test{index}.jar"
            payload = str(index).encode()
            (plugins / file).write_bytes(payload)
            rows.append(dict(jar=file, sha256=hashlib.sha256(payload).hexdigest()))
            names.append(file + "\t" + f"plugin{index}\n")
        (root / "bundle/SF_ADDON_MANIFEST.json").write_text(json.dumps(dict(addons=rows)))
        (root / "expected-addons.txt").write_text("".join(names))
        gated = root / "dependency-gated-addons.txt"
        gated.touch()
        server = dict(size=4, sha256=hashlib.sha256(b"test").hexdigest())
        self.assertEqual(45, len(stack.inspect_stack(root, server)["addons"]))
        for path in [root / "server.jar", gated, *[plugins / r["jar"] for r in rows]]:
            original = path.read_bytes()
            path.write_bytes(b"bad")
            with self.subTest(file=path.name), self.assertRaises(ValueError):
                stack.inspect_stack(root, server)
            path.write_bytes(original)
        (plugins / "extra.jar").touch()
        with self.assertRaises(ValueError):
            stack.inspect_stack(root, server)
        (plugins / "extra.jar").unlink()
        (plugins / rows[-1]["jar"]).unlink()
        with self.assertRaises(ValueError):
            stack.inspect_stack(root, server)

    def test_completed_logs_reject_wrong_launchers_disabled_addons_and_late_errors(self):
        stamp = "[12:34:56 INFO]: "
        body = ["[bootstrap] Loading Paper 26.4-64-main@abc for Minecraft 26.4",
                "[Slimefun] Enabling Slimefun v4", "[WorldEdit] Enabling WorldEdit v7",
                "[Addon] Enabling Addon v1", "Done (18s)!",
                "Pending database writes: 0", "Currently failing machines: 0",
                "Previous clean shutdown: Yes", "Stopping server", "[Addon] Disabling Addon v1"]
        log = "".join(stamp + line + "\n" for line in body)
        stack.verify_boot(log, "paper", ["Addon"], True)
        patch = log.replace("26.4-64", "26.4.1-73").replace("Minecraft 26.4", "Minecraft 26.4.1")
        stack.verify_boot(patch, "paper", ["Addon"], True, "26.4.1")
        for wrong in (log, patch.replace("26.4.1-73", "26.4.1-72"), patch.replace("Minecraft 26.4.1", "Minecraft 26.4")):
            with self.assertRaises(ValueError):
                stack.verify_boot(wrong, "paper", ["Addon"], True, "26.4.1")
        for version, original, previous, current in (
            ("26.4", log, "Paper 26.4-64", "Purpur 26.4-2667"),
            ("26.4.1", patch, "Paper 26.4.1-73", "Purpur 26.4.1-2669"),
        ):
            good = original.replace(previous, current)
            stack.verify_boot(good, "purpur", ["Addon"], True, version)
            for wrong in (original, original.replace(previous, "Purpur 26.4-2665"),
                          original.replace(previous, "Purpur 26.4.1-2667"), good + good):
                with self.subTest(version=version, wrong=wrong), self.assertRaises(ValueError):
                    stack.verify_boot(wrong, "purpur", ["Addon"], True, version)
        for wrong in [log + log, log.replace("-64-", "-640-"), log.replace("Yes", "No"),
                      log.replace("Addon v1", "Another v1"), log.replace("Stopping server", "Crash"),
                      log.replace("Done (18s)!", "[Addon] Disabling Addon v1\n" + stamp + "Done (18s)!"),
                      log.replace("Stopping server", "Pending database writes: 1\n" + stamp + "Stopping server"),
                      log.replace("Stopping server", "Previous clean shutdown: No\n" + stamp + "Stopping server"),
                      log.replace("writes: 0", "writes: 1"), log + "[12:34:57 ERROR]: late error\n",
                      log + "Accessing poi chunk off-main", log + "InvalidConfigurationException"]:
            with self.subTest(log=wrong), self.assertRaises(ValueError):
                stack.verify_boot(wrong, "paper", ["Addon"], True)

    def test_pr_inputs_trigger_the_matching_bundle(self):
        workflows = stack.PINS.parents[1] / ".github/workflows"
        def pr_paths(path):
            text = path.read_text().split("  pull_request:\n    paths:\n", 1)[1]
            return {line[9:-1] for line in text.split("\n  workflow_dispatch:", 1)[0].splitlines()
                    if line.startswith("      - '")}
        preflight = workflows / "paper-26.4-integrated-rc2.yml"
        paths = pr_paths(preflight)
        for required in ("scripts/verify_stack_26_4.py", "compatibility/sfl-addon-release-matrix.json",
                         ".github/workflows/build-sfl-addons-compat-bundle.yml"):
            self.assertIn(required, paths)
        bundle = pr_paths(workflows / "build-sfl-addons-compat-bundle.yml")
        for path in paths:
            self.assertTrue(path in bundle or any(p.endswith("/**") and path.startswith(p[:-2]) for p in bundle), path)
        source = preflight.read_text()
        self.assertIn('--head "$PR_HEAD_SHA" --source "$GITHUB_SHA"', source)
        self.assertIn("software: [paper, purpur]", source)
        self.assertIn("sha256sum --check --strict candidate/core.sha256", source)


if __name__ == "__main__":
    unittest.main()
