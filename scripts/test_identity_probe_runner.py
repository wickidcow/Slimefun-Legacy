"""Compile and execute the real fixture scheduler using a deterministic pure-JDK harness."""

import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts" / "resource-pack-fixture"
HARNESS = ROOT / "scripts" / "identity-probe-tests" / "IdentityProbeRunnerTest.java"
CASES = (
    "unit_cap", "elapsed_budget", "stage_boundary", "initial_rejection",
    "continuation_rejection", "finalization_rejection", "rejection_after_acceptance",
    "reentrant_callback", "assertion_failure", "entry_owner_failure", "exit_owner_failure",
    "final_owner_failure", "cancel_before_callback", "cancel_during_unit", "disable_during_unit",
    "disabled_admission", "admission_disable_race", "cancel_handle_failure", "duplicate_callback",
    "duplicate_invocation", "stale_generation", "evidence_write_failure", "disable_during_prepare",
    "disable_after_commit", "occupied_during_publication", "move_failure_after_commit",
    "log_failure_after_move", "finalization_diagnostic_failure", "slice_diagnostic_failure",
)


class IdentityProbeRunnerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.javac = shutil.which("javac")
        cls.java = shutil.which("java")
        if cls.javac is None or cls.java is None:
            raise RuntimeError("Identity scheduler controls require javac and java on PATH; install JDK 21 or newer")
        cls.temporary = tempfile.TemporaryDirectory(prefix="identity-probe-runner-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.classes = Path(cls.temporary.name) / "classes"
        cls.classes.mkdir()
        sources = [FIXTURE / name for name in (
            "IdentityProbeWork.java", "IdentityProbeTiming.java", "IdentityProbeRunner.java",
        )]
        result = subprocess.run(
            [cls.javac, "--release", "21", "-d", str(cls.classes), *map(str, sources), str(HARNESS)],
            capture_output=True, text=True, check=False, timeout=60,
        )
        if result.returncode:
            raise RuntimeError(f"Identity scheduler harness compilation failed:\n{result.stdout}\n{result.stderr}")

    def run_case(self, case, *arguments):
        result = subprocess.run(
            [self.java, "-ea", "-cp", str(self.classes),
             "io.github.wickidcow.validation.IdentityProbeRunnerTest", case, *map(str, arguments)],
            capture_output=True, text=True, check=False, timeout=30,
        )
        self.assertEqual(0, result.returncode, f"{case}\n{result.stdout}\n{result.stderr}")
        self.assertEqual([f"IDENTITY_RUNNER_TEST_PASS {case}"], result.stdout.splitlines())
        self.assertEqual("", result.stderr)

    def test_native_phase_publication(self):
        harness = HARNESS.with_name("NativePhaseProofTest.java")
        subprocess.run([self.javac, "--release", "21", "-d", str(self.classes),
                        str(FIXTURE / "NativePhaseProof.java"), str(harness)], check=True, timeout=60)
        with tempfile.TemporaryDirectory() as folder:
            subprocess.run([self.java, "-cp", str(self.classes),
                            "io.github.wickidcow.validation.NativePhaseProofTest", folder], check=True, timeout=30)

    def test_timing_artifact(self):
        target = Path(self.temporary.name) / "identity-timings.json"
        self.run_case("timing_artifact", target)
        evidence = json.loads(target.read_text(encoding="utf-8"))
        self.assertEqual(1, evidence["schema"])
        self.assertEqual("identity", evidence["action"])
        self.assertEqual("harness-run", evidence["run_id"])
        self.assertEqual("COMPLETE", evidence["status"])
        self.assertIn("atomic PASS marker", evidence["scope"])
        for kind, expected in (("slice", 3), ("unit", 5), ("operation", 5)):
            rows = evidence[kind + "s"]
            self.assertEqual(expected, len(rows))
            self.assertEqual(len(rows), evidence[kind + "_count"])
            self.assertEqual(max(row["elapsed_nanos"] for row in rows), evidence["max_" + kind + "_nanos"])
            for index, row in enumerate(rows):
                self.assertEqual(index, row["sequence"])
                self.assertGreaterEqual(row["end_nanos"], row["start_nanos"])
                self.assertEqual(row["end_nanos"] - row["start_nanos"], row["elapsed_nanos"])
                self.assertIs(type(row["successful"]), bool)
                if kind != "operation":
                    self.assertTrue(row["successful"])
        for row in evidence["slices"]:
            self.assertLessEqual(row["units"], 2)
            self.assertEqual(row["end_unit"] - row["start_unit"], row["units"])
            self.assertEqual(row["start_nanos"] - row["enqueued_nanos"], row["queue_delay_nanos"])
            self.assertGreaterEqual(row["queue_delay_nanos"], 0)
        for row in evidence["units"]:
            self.assertEqual('quoted"\\\tstage_line', row["stage"])
            self.assertEqual(f'ITEM_{row["sequence"]}', row["item_id"])
            self.assertGreaterEqual(row["elapsed_nanos"], 5)
        self.assertEqual([True, False, True, True, True],
                         [row["successful"] for row in evidence["operations"]])
        for row in evidence["operations"]:
            self.assertEqual(3, row["elapsed_nanos"])
            self.assertEqual(2, row["logging_nanos"])
            unit = evidence["units"][row["unit"]]
            self.assertEqual(unit["slice"], row["slice"])
            self.assertGreaterEqual(row["start_nanos"], unit["start_nanos"])
            self.assertLessEqual(row["end_nanos"], unit["end_nanos"])


def _control(case):
    def test(self):
        self.run_case(case)
    test.__name__ = "test_" + case
    return test


for _case in CASES:
    setattr(IdentityProbeRunnerTest, "test_" + _case, _control(_case))


if __name__ == "__main__":
    unittest.main()
