"""Separate numeric repair probes from API, full-stack and connected-player qualification."""
from fnmatch import fnmatchcase
import json
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[1]
MATRIX = ROOT / "compatibility/resource-pack-doctor-runtimes.json"


class NumericDoctorRuntimes(unittest.TestCase):
    def test_shop_and_doctor_build_from_the_same_checkout_metadata(self):
        workflows = ROOT / ".github/workflows"
        for name in ("resource-pack-doctor.yml", "quickshop-hikari-abi.yml"):
            body = (workflows / name).read_text()
            build = body.index("./gradlew shadowJar --no-daemon")
            for line in ('export SOURCE_COMMIT="$(git rev-parse HEAD)"',
                         'export SOURCE_DATE_EPOCH="$(git show -s --format=%ct HEAD)"'):
                self.assertIn(line, body[:build], name)
            self.assertIn("python3 scripts/verify_release_artifact.py", body[build:], name)
        self.assertIn('test "$SOURCE_COMMIT" = "$GITHUB_SHA"', body[:build])

    def test_normal_play_checker_runs_with_synthetic_controls(self):
        body = (ROOT / ".github/workflows/resource-pack-doctor.yml").read_text()
        for mode in ("", "-O "):
            command = (f"python3 {mode}-B -m unittest scripts.test_verify_v84_normal_play "
                       "scripts.test_verify_v84_normal_play_files")
            self.assertEqual(body.count(command), 1)
        for pattern in ("verify_v84_normal_play*.py", "test_verify_v84_normal_play*.py"):
            self.assertEqual(body.count("      - 'scripts/" + pattern + "'"), 2)

    def test_exact_workflow_matrix_and_build_identities(self):
        workflow = (ROOT / ".github/workflows/resource-pack-doctor.yml").read_text()
        lines = [line for line in workflow.splitlines() if 'echo "numeric_value=' in line]
        self.assertEqual(1, len(lines))
        expression = lines[0].split("jq -c '", 1)[1].split("'", 1)[0]
        included = json.loads(subprocess.check_output(["jq", "-c", expression, MATRIX]))["include"]
        expected = ["paper-26.3-145", "folia-26.3-30", "paper-26.3-273",
                    "folia-26.3-31-stable", "leaf-26.3-39-alpha",
                    "paper-26.4-64-alpha", "purpur-26.4-2665-experimental"]
        self.assertEqual(expected, [row["label"] for row in included])
        for row in included:
            self.assertEqual("25", row["java"])
            self.assertEqual("26.4" in row["label"], row.get("experimental", False))
            self.assertEqual(row["label"].startswith("folia-"), row.get("folia", False))
            self.assertFalse(row.get("connected_players", False))
        from scripts.resource_pack_doctor_probe import LEAF_39
        folia, leaf, paper, purpur = included[-4:]
        self.assertEqual("c6c4db65d72cad13f3c6b3ebb994298c787db4b71e849ce44153876b349a086e", folia["sha256"])
        self.assertEqual(f"https://fill-data.papermc.io/v1/objects/{folia['sha256']}/folia-26.3-31.jar", folia["url"])
        self.assertEqual(55612091, folia["size"])
        self.assertEqual(LEAF_39, leaf["sha256"])
        self.assertEqual("https://dl-data.leafmc.one/leaf/26.3/39/leaf-26.3-39.jar", leaf["url"])
        self.assertEqual(27144915, leaf["size"])
        pin_path = "compatibility/paper-26.4-final-build64.json"
        pin = json.loads((ROOT / pin_path).read_text())
        for event in ("pull_request", "push"):
            paths = workflow.split(f"  {event}:\n", 1)[1].split("    paths:\n", 1)[1]
            patterns = []
            for line in paths.splitlines():
                if not line.startswith("      - "):
                    break
                patterns.append(line.strip()[2:].strip("'"))
            self.assertTrue(any(fnmatchcase(pin_path, pattern) for pattern in patterns), event)
        self.assertEqual((pin["sha256"], pin["url"], pin["launcher_bytes"]),
                         (paper["sha256"], paper["url"], paper["size"]))
        self.assertEqual("https://api.purpurmc.org/v2/purpur/26.4/2665/download", purpur["url"])
        self.assertEqual("73fc943a9bd8aaa5d9c5572310abccb06f4eef12a1e173d34be5d3bb4eeb1a77", purpur["sha256"])
        self.assertEqual(58579921, purpur["size"])
        self.assertEqual("2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364", included[2]["sha256"])
        self.assertEqual(f"https://fill-data.papermc.io/v1/objects/{included[2]['sha256']}/paper-26.3-273.jar",
                         included[2]["url"])

    def test_every_probe_keeps_stopped_receipts(self):
        workflow = (ROOT / ".github/workflows/resource-pack-doctor.yml").read_text().split("  numeric-refresh:")[1]
        for required in ("--numeric-refresh-only", "--fresh-model-defaults-only",
                         "verify_doctor_run numeric-refresh 4 10", "verify_doctor_run fresh-defaults 4 4",
                         ".server_sha256 == $server and .core_sha256 == $core", "if: always()",
                         'if $scenario == "numeric-refresh"', '(.configured_sync | keys)', "sync-*.pass",
                         '"sync-armed"', '"sync-reopened"', '"sync-verified"',
                         "/numeric-refresh/evidence.json", "/fresh-defaults/evidence.json",
                         '["upgrade-live","upgrade-off","upgrade-once","upgrade-restarted"]' ):
            self.assertIn(required, workflow)
