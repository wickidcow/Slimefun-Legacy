"""Offline controls for exact corrected-addon admission."""
import copy
import io
import json
from pathlib import Path
import unittest
import zipfile

from scripts.paper_26_4_repaired_addon_smoke import (
    digest, replace_exact_three, validate_lock, verify_artifact_list,
    verify_candidate, verify_source_run,
)

ROOT = Path(__file__).resolve().parents[1]


class RepairedReplayTests(unittest.TestCase):
    def setUp(self):
        self.lock = json.loads((ROOT / "compatibility/paper-26.4-repaired-addon-cohort.json").read_text())
        self.original = json.loads((ROOT / "compatibility/paper-26.4-experimental-addon-cohort.json").read_text())
        self.rows = validate_lock(self.lock, self.original)

    def source_run(self, row):
        return {"id": row["run_id"], "head_sha": row["source"], "run_attempt": row["attempt"],
                "repository": {"full_name": row["repository"]},
                "head_repository": {"full_name": row["repository"]},
                "path": ".github/workflows/build.yml", "event": "pull_request",
                "status": "completed", "conclusion": "success"}

    def artifact_list(self, row):
        return {"total_count": 1, "artifacts": [
            {"id": row["artifact_id"] or 123, "name": row["jar"], "expired": False,
             "digest": "sha256:" + (row["sha256"] or "a" * 64),
             "size_in_bytes": row["size"] or 100,
             "workflow_run": {"id": row["run_id"], "head_sha": row["source"]}}
        ]}

    def test_original_and_replacement_rosters(self):
        self.assertEqual(len(self.rows), 3)
        for change in ("roster", "core", "negative"):
            modified = copy.deepcopy(self.lock)
            if change == "roster":
                modified["replacements"].pop()
            elif change == "core":
                modified["source_bundle"]["core_sha256"] = "0" * 64
            else:
                modified["original_negative"]["artifact_id"] = 0
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                validate_lock(modified, self.original)

    def test_pending_failed_and_wrong_source(self):
        row = self.rows[0]
        run = self.source_run(row)
        self.assertTrue(verify_source_run(run, row))
        self.assertFalse(verify_source_run({**run, "status": "in_progress", "conclusion": None}, row))
        for delta in ({"conclusion": "failure"}, {"head_sha": "0" * 40}, {"run_attempt": 2},
                      {"event": "push"}, {"head_repository": {"full_name": "another/repo"}}):
            with self.subTest(delta=delta), self.assertRaises(RuntimeError):
                verify_source_run({**run, **delta}, row)

    def test_exact_raw_artifact_lease(self):
        row = self.rows[1]
        base = self.artifact_list(row)
        self.assertEqual(verify_artifact_list(base, row)["sha256"], row["sha256"])
        for delta in ({"id": 0}, {"digest": "sha256:" + "0" * 64}, {"expired": True},
                      {"size_in_bytes": row["size"] + 1},
                      {"workflow_run": {"id": 99, "head_sha": row["source"]}}):
            bad = copy.deepcopy(base)
            bad["artifacts"][0].update(delta)
            with self.subTest(delta=delta), self.assertRaises(RuntimeError):
                verify_artifact_list(bad, row)
        bad = copy.deepcopy(base)
        bad["artifacts"].append(bad["artifacts"][0])
        bad["total_count"] = 2
        with self.assertRaises(RuntimeError):
            verify_artifact_list(bad, row)

    def test_pending_fluffy_artifact_can_only_resolve_exact_run(self):
        row = self.rows[0]
        receipt = verify_artifact_list(self.artifact_list(row), row)
        self.assertEqual(receipt["artifact_id"], 123)
        bad = self.artifact_list(row)
        bad["artifacts"][0]["workflow_run"]["head_sha"] = "0" * 40
        with self.assertRaises(RuntimeError):
            verify_artifact_list(bad, row)

    def test_raw_jar_must_match_descriptor_and_corrected_class(self):
        row = self.rows[1]
        def make(name=row["plugin"], parser=True):
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as jar:
                jar.writestr("plugin.yml", f"name: {name}\nversion: {row['version']}\n")
                if parser:
                    jar.writestr(row["parser_class"], b"\xca\xfe\xba\xbe\x00\x00\x00\x41")
            return buf.getvalue()
        raw = make()
        def receipt(raw):
            return {"artifact_id": 1, "size": len(raw), "sha256": digest(raw)}
        self.assertEqual(verify_candidate(raw, row, receipt(raw))["name"], row["plugin"])
        for bad in (make(name="OtherPlugin"), make(parser=False)):
            with self.assertRaises(RuntimeError):
                verify_candidate(bad, row, receipt(bad))
        with self.assertRaises(RuntimeError):
            verify_candidate(raw, row, {**receipt(raw), "sha256": "0" * 64})

    def test_replace_exactly_three_and_keep_41_untouched(self):
        rows = copy.deepcopy(self.rows)
        old, new = [], []
        for i, row in enumerate(rows):
            before, after = f"old-{i}".encode(), f"new-{i}".encode()
            row["old_sha256"] = digest(before)
            old.append({"repository": row["repository"], "name": row["plugin"],
                        "version": row["old_version"], "jar": row["old_jar"],
                        "sha256": digest(before), "bytes": before})
            new.append({"repository": row["repository"], "name": row["plugin"],
                        "version": row["version"], "jar": row["jar"],
                        "commit": row["source"], "sha256": digest(after), "bytes": after})
        old.extend({"repository": f"other/repo{i}", "name": f"Other{i}", "jar": f"Other{i}.jar",
                    "bytes": b"unchanged", "sha256": digest(b"unchanged")} for i in range(41))
        selected, unchanged = replace_exact_three(old, rows, new)
        self.assertEqual(len(unchanged), 41)
        self.assertTrue(all(a is b for a, b in zip(old[3:], selected[3:])))
        with self.assertRaises(RuntimeError):
            replace_exact_three(old, rows, new[:-1])
        wrong = copy.deepcopy(new)
        wrong[0]["bytes"] = b"tampered"
        with self.assertRaises(RuntimeError):
            replace_exact_three(old, rows, wrong)
        wrong = copy.deepcopy(old)
        wrong[0]["version"] = "wrong"
        with self.assertRaises(RuntimeError):
            replace_exact_three(wrong, rows, new)


if __name__ == "__main__":
    unittest.main()
