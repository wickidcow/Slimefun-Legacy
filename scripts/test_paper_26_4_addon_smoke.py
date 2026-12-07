import io
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts.paper_26_4_addon_smoke import descriptor, unpack, digest
from scripts.paper_26_4_runtime_smoke import audit_addon_log, check_installed_addons


class ExperimentalAddonCohortTest(unittest.TestCase):
    def test_descriptor_identity(self):
        jar = io.BytesIO()
        with zipfile.ZipFile(jar, "w") as out:
            out.writestr("plugin.yml", "name: TestAddon\nversion: '1.0.1'\n")
        self.assertEqual(descriptor(jar.getvalue()), ("TestAddon", "1.0.1"))

    def test_bad_artifact_hash_and_extra_members(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            archive = root / "archive.zip"
            with zipfile.ZipFile(archive, "w") as out:
                out.writestr("core.jar", b"core")
                out.writestr("extra", b"extra")
            pin = {"outer_sha256": "0" * 64, "filename": "core.jar", "sha256": digest(b"core")}
            with self.assertRaisesRegex(RuntimeError, "Outer artifact SHA256"):
                unpack(archive, pin, root / "out")
            pin["outer_sha256"] = digest(archive.read_bytes())
            with self.assertRaisesRegex(RuntimeError, "Unexpected artifact contents"):
                unpack(archive, pin, root / "out")
            self.assertFalse((root / "out").exists())

    def test_enable_and_disable_receipts(self):
        addon = [{"name": "Example", "version": "1.0"}]
        log = "Enabling Example v1.0\nDone (1.0s)!\nStopping server\nDisabling Example v1.0\n"
        self.assertEqual(audit_addon_log(log, addon), {"Example": "1.0"})
        for bad in (log.replace("v1.0", "v1.01"), log.replace("Enabling Example v1.0\n", ""),
                    "Enabling Example v1.0\n" + log, log.replace("Stopping server\n", ""),
                    log.replace("Done (1.0s)!", "Disabling Example v1.0\nDone (1.0s)!"),
                    log.replace("Disabling Example v1.0\n", "")):
            with self.subTest(log=bad), self.assertRaises(RuntimeError):
                audit_addon_log(bad, addon)

    def test_exact_installed_inventory(self):
        with tempfile.TemporaryDirectory() as raw:
            plugins = Path(raw)
            (plugins / "Slimefun.jar").write_bytes(b"core")
            (plugins / "Example.jar").write_bytes(b"addon")
            addons = [{"jar": "Example.jar", "sha256": digest(b"addon")}]
            check_installed_addons(plugins, addons)
            (plugins / "Extra.jar").write_bytes(b"extra")
            with self.assertRaisesRegex(RuntimeError, "inventory changed"):
                check_installed_addons(plugins, addons)
            (plugins / "Extra.jar").unlink()
            (plugins / "Example.jar").write_bytes(b"wrong")
            with self.assertRaisesRegex(RuntimeError, "Installed addon changed"):
                check_installed_addons(plugins, addons)


if __name__ == "__main__":
    unittest.main()
