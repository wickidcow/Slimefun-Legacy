"""Controls for the version-only JEG candidate replay."""
import copy
import io
import unittest
import zipfile

from scripts.paper_26_4_jeg_versioned_replay import JEG, compare_jeg_jars, compare_roster, gate


class VersionedReplayTests(unittest.TestCase):
    def jar(self, version, code=b"unchanged", extra=False):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("plugin.yml", "name: JustEnoughGuide\nversion: " + version + "\n")
            archive.writestr("Example.class", code)
            if extra:
                archive.writestr("extra", b"extra")
        return buffer.getvalue()

    def test_version_only_byte_parity(self):
        self.assertEqual(compare_jeg_jars(self.jar("2.1.76"), self.jar("2.1.77")),
                         {"unchanged_classes": 1, "entries": 2,
                          "changed_entries": ["plugin.yml"]})

    def test_reject_other_archive_changes(self):
        for new in (self.jar("2.1.77", code=b"different"),
                    self.jar("2.1.77", extra=True), self.jar("2.1.78")):
            with self.subTest(new=new), self.assertRaises(RuntimeError):
                compare_jeg_jars(self.jar("2.1.76"), new)

    def test_exact_single_addon_change(self):
        rows = [{"repository": f"repo/{i}", "name": f"Plugin{i}", "version": "1.0",
                 "jar": f"Plugin{i}.jar", "sha256": str(i), "commit": "source"}
                for i in range(43)]
        rows.append({"repository": JEG, "name": "JustEnoughGuide", "version": "2.1.76",
                     "jar": "SF_JustEnoughGuide2.1.76.jar", "sha256": "old", "commit": "old"})
        before = {"selected": rows, "excluded": ["WorldEditSlimefun"]}
        after = copy.deepcopy(rows)
        after[-1].update(version="2.1.77", jar="SF_JustEnoughGuide2.1.77.jar",
                         sha256="new", commit="new")
        self.assertEqual(len(compare_roster(before, after, before["excluded"])), 43)
        after[0]["sha256"] = "changed"
        with self.assertRaises(RuntimeError):
            compare_roster(before, after, before["excluded"])

    def test_wrong_gate_run_rejected(self):
        expected = {"id": 123, "path": ".github/workflows/build.yml"}
        run = {"id": 123, "path": expected["path"], "head_sha": "source",
               "event": "pull_request", "run_attempt": 1,
               "repository": {"full_name": JEG}, "head_repository": {"full_name": JEG},
               "status": "completed", "conclusion": "success"}
        gate(run, expected, "source")
        for change in ({"id": 124}, {"head_sha": "other"}, {"run_attempt": 2},
                       {"conclusion": "failure"}, {"status": "in_progress"}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                gate({**run, **change}, expected, "source")


if __name__ == "__main__":
    unittest.main()
