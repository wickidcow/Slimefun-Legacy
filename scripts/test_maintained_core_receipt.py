import json
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path

from scripts import maintained_core_receipt as receipt

SOURCE = "a" * 40
API = "26.3.build.273-stable"


class MaintainedCoreReceiptTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.jar = self.directory / "Slimefun-4.1.83.jar"
        self.properties = f"git.source.commit={SOURCE}\ngit.commit.id={SOURCE}\n"
        self.write_jar()

    def write_jar(self, properties=None):
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("git.properties", self.properties if properties is None else properties)
            archive.writestr("plugin.yml", "name: Slimefun\n")

    def test_valid_same_run_and_stale_source_api(self):
        self.assertEqual(receipt.stage(self.directory, SOURCE, API), self.jar)
        self.assertEqual(receipt.verify(self.directory, SOURCE, API), self.jar)
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, "b" * 40, API)
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, SOURCE, "26.2")
        with self.assertRaises(FileExistsError):
            receipt.stage(self.directory, SOURCE, API)

    def test_wrong_bytes_and_manifest_controls(self):
        receipt.stage(self.directory, SOURCE, API)
        path = self.directory / receipt.RECEIPT
        original = path.read_text()
        for change in ({"schema": True}, {"size": 1}, {"sha256": "0" * 64},
                       {"jar": "../foreign.jar"}, {"extra": True}):
            with self.subTest(change=change):
                path.write_text(json.dumps(dict(json.loads(original), **change)))
                with self.assertRaises(ValueError):
                    receipt.verify(self.directory, SOURCE, API)
        path.write_text(original.replace('"schema": 1', '"schema": 1, "schema": 1'))
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, SOURCE, API)
        path.write_text(original)
        with zipfile.ZipFile(self.jar, "a") as archive:
            archive.writestr("extra.txt", "changed")
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, SOURCE, API)

    def test_ambiguous_and_unexpected_artifacts(self):
        extra = self.directory / "Slimefun-foreign.jar"
        extra.write_bytes(self.jar.read_bytes())
        with self.assertRaises(ValueError):
            receipt.stage(self.directory, SOURCE, API)
        extra.unlink()
        sources = self.directory / "Slimefun-4.1.83-sources.jar"
        sources.write_bytes(b"source archive")
        receipt.stage(self.directory, SOURCE, API)
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, SOURCE, API)
        sources.unlink()
        self.assertEqual(receipt.verify(self.directory, SOURCE, API), self.jar)
        self.jar.rename(extra)
        self.jar.symlink_to(extra)
        extra.rename(self.directory / "foreign.jar")
        with self.assertRaises(ValueError):
            receipt.verify(self.directory, SOURCE, API)

    def test_embedded_source_controls(self):
        for properties in ("", self.properties.replace(SOURCE, "b" * 40),
                           self.properties + f"git.source.commit={SOURCE}\n",
                           f"git.source.commit={SOURCE}\n"):
            with self.subTest(properties=properties):
                self.write_jar(properties)
                with self.assertRaises(ValueError):
                    receipt.stage(self.directory, SOURCE, API)
        self.write_jar()
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.jar, "a") as archive:
                archive.writestr("git.properties", self.properties)
        with self.assertRaises(ValueError):
            receipt.stage(self.directory, SOURCE, API)


if __name__ == "__main__":
    unittest.main()
