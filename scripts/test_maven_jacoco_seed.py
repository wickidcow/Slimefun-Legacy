"""Rejection controls for the JaCoCo seed proof; no Maven/network needed."""
from pathlib import Path
import tempfile
import unittest

from scripts.maven_jacoco_seed import verify_jacoco_run


class JaCoCoSeedProofTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        self.execution = self.work / "target/jacoco.exec"
        self.report = self.work / "target/site/jacoco/jacoco.xml"
        self.report.parent.mkdir(parents=True)
        self.execution.write_bytes(b"fixture data")
        self.xml = ('<report><package name=""><class name="Bootstrap">'
                    '<method name="value" desc="()I">'
                    '<counter type="INSTRUCTION" missed="0" covered="2"/>'
                    '</method></class></package></report>')
        self.report.write_text(self.xml, encoding="utf-8")

    def test_covered_fixture(self):
        verify_jacoco_run(self.work)

    def test_missing_or_empty_execution_data(self):
        self.execution.unlink()
        with self.assertRaisesRegex(RuntimeError, "execution data"):
            verify_jacoco_run(self.work)
        self.execution.write_bytes(b"")
        with self.assertRaisesRegex(RuntimeError, "execution data"):
            verify_jacoco_run(self.work)

    def test_missing_report(self):
        self.report.unlink()
        with self.assertRaisesRegex(RuntimeError, "XML report"):
            verify_jacoco_run(self.work)

    def test_invalid_report_content(self):
        for old, new in (("Bootstrap", "Other"), ("value", "other"),
                         ("()I", "()V"), ('missed="0"', 'missed="1"'),
                         ('covered="2"', 'covered="0"'),
                         ('covered="2"', 'covered="-1"'),
                         ('covered="2"', 'covered="garbage"'),
                         ("INSTRUCTION", "LINE")):
            with self.subTest(old=old, new=new):
                self.report.write_text(self.xml.replace(old, new), encoding="utf-8")
                with self.assertRaises(RuntimeError):
                    verify_jacoco_run(self.work)

    def test_duplicate_class_or_counter_rejected(self):
        for old, new in (("</class>", '</class><class name="Bootstrap"/>'),
                         ("</method>", '<counter type="INSTRUCTION" missed="0" covered="2"/></method>')):
            with self.subTest(old=old):
                self.report.write_text(self.xml.replace(old, new), encoding="utf-8")
                with self.assertRaises(RuntimeError):
                    verify_jacoco_run(self.work)


if __name__ == "__main__":
    unittest.main()
