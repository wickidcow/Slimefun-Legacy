"""Maintain explicit compile-lane dependency bootstrap coverage."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/paper-26.3-addon-compile.yml"


class MaintainedMavenWiringTest(unittest.TestCase):
    def test_both_source_triggers_include_bootstrap_dependencies(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        push, rest = workflow.split("  pull_request:\n", 1)
        pr, _ = rest.split("  workflow_dispatch:\n", 1)
        for scope in (push, pr):
            for path in (
                "scripts/install_maven_3_10.sh",
                "scripts/test_install_maven_3_10.py",
                "scripts/prime_maven_install_plugin.py",
                "scripts/test_prime_maven_install_plugin.py",
                "scripts/maven_jacoco_seed.py",
                "scripts/test_maven_jacoco_seed.py",
                "scripts/test_maintained_maven_wiring.py",
            ):
                with self.subTest(path=path):
                    self.assertEqual(1, scope.count(f"      - '{path}'\n"))

    def test_bootstrap_regression_execution_in_self_test(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        self_test = workflow.split("  self-test:\n", 1)[1].split("  detect-paper-api:\n", 1)[0]
        for prefix in ("python3 -m unittest ", "python3 -O -m unittest "):
            commands = [line.strip().removeprefix(prefix).split()
                        for line in self_test.splitlines()
                        if line.strip().startswith(prefix)]
            self.assertEqual(1, len(commands))
            for module in ("scripts.test_maven_jacoco_seed",
                           "scripts.test_install_maven_3_10",
                           "scripts.test_maintained_maven_wiring"):
                self.assertIn(module, commands[0])
        self.assertIn("needs: [self-test, detect-paper-api]", workflow)


if __name__ == "__main__":
    unittest.main()
