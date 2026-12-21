"""Fail-closed checks for the separate experimental v84 full-stack runs."""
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
        for software in stack.SERVERS:
            row = stack.pin(software)
            path = self.root / "pins.json"
            for rows in ([], [row, row], [dict(row, experimental=False)], [dict(row, sha256="xyz")],
                         [dict(row, url=row["url"] + "?latest")], [dict(row, size=True)], [dict(row, java="21")]):
                path.write_text(json.dumps({"additional_numeric_runtimes": rows, "runtimes": [row]}))
                with self.subTest(software=software, rows=rows), self.assertRaises(ValueError):
                    stack.pin(software, path)

    def test_previous_purpur_pin_cannot_substitute_for_current_build(self):
        previous = dict(stack.pin("purpur"), label="purpur-26.4-2664-experimental",
                        url="https://api.purpurmc.org/v2/purpur/26.4/2664/download", size=58578766,
                        sha256="82932239474549b82a0df2ecdee7239c232c35c6fbd5f0393a7436f0b0049528")
        current = stack.pin("purpur")
        path = self.root / "pins.json"
        for rows in ([previous], [dict(previous, label=current["label"])], [dict(current, url=previous["url"])]):
            path.write_text(json.dumps({"additional_numeric_runtimes": rows}))
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                stack.pin("purpur", path)
        path.write_text(json.dumps({"additional_numeric_runtimes": [previous, current]}))
        self.assertEqual(current, stack.pin("purpur", path))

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
        with self.assertRaises(ValueError):
            stack.profile("purpur", "26.4.1")
        stack.verify_boot(log.replace("Paper 26.4-64", "Purpur 26.4-2665"), "purpur", ["Addon"], True)
        with self.assertRaisesRegex(ValueError, "Wrong runtime"):
            stack.verify_boot(log.replace("Paper 26.4-64", "Purpur 26.4-2664"), "purpur", ["Addon"], True)
        for wrong in [log + log, log.replace("-64-", "-640-"), log.replace("Yes", "No"),
                      log.replace("Addon v1", "Another v1"), log.replace("Stopping server", "Crash"),
                      log.replace("Done (18s)!", "[Addon] Disabling Addon v1\n" + stamp + "Done (18s)!"),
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
