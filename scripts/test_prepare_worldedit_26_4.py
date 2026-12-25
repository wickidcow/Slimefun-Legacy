"""Offline tests for the isolated EngineHub 26.4 snapshot verifier."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import call, patch

import prepare_worldedit_26_4 as we
from prepare_worldedit_runtime import MAIN_CLASS
from test_prepare_worldedit_runtime import jar_bytes


def fixture(version=we.VERSION, adapter=we.ADAPTER):
    return jar_bytes(descriptor=f"name: WorldEdit\nmain: {MAIN_CLASS}\nversion: '{version}'\n",
                     extras=[(adapter.replace(".", "/") + ".class", b"\xca\xfe\xba\xbe\0\0\0E")])


def pin(data):
    return patch.multiple(we, SIZE=len(data), SHA256=hashlib.sha256(data).hexdigest(),
                          SHA512=hashlib.sha512(data).hexdigest())


GOOD_LOG = f"""[00:00:01 INFO]: [bootstrap] Loading Paper 26.4-64-main@fa1a15d (date) for Minecraft 26.4
[00:00:02 INFO]: [WorldEdit] Enabling WorldEdit v{we.VERSION}
[00:00:03 INFO]: Using {we.ADAPTER} as the Bukkit adapter
[00:00:04 INFO]: [WorldEditSlimefun] Enabling WorldEditSlimefun v1.0.7
[00:00:05 INFO]: [WorldEditSlimefun] WorldEditSlimefun enabled with WorldEdit/FAWE selection support.
[00:00:06 INFO]: Done (58.622s)! For help, type "help"
[00:00:07 INFO]: Stopping server
[00:00:08 INFO]: [WorldEdit] Disabling WorldEdit v{we.VERSION}
"""


class CandidateTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.payload = fixture()
        self.build = {
            "id": 30836, "buildTypeId": "bt10", "number": "7748-1eb4453", "status": "SUCCESS",
            "state": "finished", "branchName": "version/7.4.x", "buildType": {"projectId": "WorldEdit"},
            "revisions": {"revision": [{"version": we.COMMIT, "vcsBranchName": "refs/heads/version/7.4.x"}]},
        }
        self.artifact = {"name": we.FILENAME, "size": len(self.payload),
                         "content": {"href": f"/guestAuth/app/rest/builds/id:30836/artifacts/content/{we.FILENAME}"}}
        self.addCleanup(patch.stopall)
        pin(self.payload).start()
        self.network = patch.object(we, "build_opener", side_effect=AssertionError("network")).start()

    def stage(self, **build_overrides):
        data = [json.dumps(dict(self.build, **build_overrides)).encode(),
                json.dumps(self.artifact).encode(), self.payload]
        with patch.object(we, "fetch", side_effect=data) as get:
            report = we.stage(self.root)
            self.assertEqual(get.call_args_list, [call(we.BUILD), call(we.ARTIFACT), call(we.URL)])
            return report

    def test_exclusive_stage_and_offline_readback(self):
        report = self.stage()
        self.assertEqual(report, we.verify_staged(self.root))
        self.assertEqual(report["digest_source"], "locally calculated")
        with self.assertRaises(ValueError):
            we.stage(self.root)

    def test_no_redirect_or_alternate_source(self):
        with self.assertRaises(ValueError):
            we.NoRedirect().redirect_request(None, None, 302, "", {}, "https://other.example/")
        with self.assertRaises(ValueError):
            we.fetch(we.URL.replace("30836:id", "lastSuccessful"))

    def test_other_build_or_source(self):
        for overrides in (dict(id=30835), dict(buildTypeId="bt11"), dict(status="FAILURE"),
                          dict(state="running"), dict(branchName="feature/26.4"), dict(number="7747"),
                          dict(revisions={"revision": [{"version": "0" * 40}]})):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                self.stage(**overrides)
        self.assertEqual(list(self.root.iterdir()), [])

    def test_other_artifact(self):
        for key, value in (("name", "fabric.jar"), ("size", 7), ("content", {"href": "foreign"})):
            with patch.dict(self.artifact, {key: value}), self.assertRaises(ValueError):
                self.stage()

    def test_both_digests_and_size(self):
        for key, wrong in (("SHA256", "0" * 64), ("SHA512", "0" * 128), ("SIZE", 7)):
            with patch.object(we, key, wrong), self.assertRaises(ValueError):
                we.inspect(self.payload)

    def test_older_adapter_or_wrong_plugin_version(self):
        for data in (fixture(adapter=we.ADAPTER.replace("v26_4", "v26_3")), fixture(version="7.4.6")):
            with pin(data), self.assertRaises(ValueError):
                we.inspect(data)

    def test_readback_refuses_mutated_jar_and_symlink(self):
        self.stage()
        jar = self.root / we.JAR
        jar.write_bytes(b"!" + self.payload[1:])
        with self.assertRaises(ValueError):
            we.verify_staged(self.root)
        jar.unlink()
        target = self.root / "other"
        target.write_bytes(self.payload)
        jar.symlink_to(target)
        with self.assertRaises(ValueError):
            we.verify_staged(self.root)

    def test_changed_provenance(self):
        report = self.stage()
        for key, value in (("commit", "x"), ("minecraft", "26.3"), ("channel", "release"), ("sha256", "")):
            (self.root / we.PROOF).write_text(json.dumps(dict(report, **{key: value})))
            with self.assertRaises(ValueError):
                we.verify_staged(self.root)

    def test_provider_adapter_and_addon_must_activate_each_boot(self):
        report = self.stage()
        log = self.root / "boot.log"
        log.write_text(GOOD_LOG.replace("26.4-64", "26.4.1-73").replace("Minecraft 26.4", "Minecraft 26.4.1"))
        self.assertEqual(we.verify_boot_log(self.root, log, "26.4.1"), report)
        with self.assertRaises(ValueError):
            we.verify_boot_log(self.root, log)
        for software in ("Paper", "Purpur"):
            log.write_text(GOOD_LOG.replace("Paper ", software + " "))
            self.assertEqual(we.verify_boot_log(self.root, log, software=software.lower()), report)
        log.write_text(GOOD_LOG.replace("Paper 26.4-64", "Purpur 26.4.1-2668")
                       .replace("Minecraft 26.4", "Minecraft 26.4.1"))
        self.assertEqual(we.verify_boot_log(self.root, log, "26.4.1", "purpur"), report)
        with self.assertRaises(ValueError):
            we.verify_boot_log(self.root, log, "26.4.1", "paper")
        for text in (GOOD_LOG.replace(we.VERSION, we.VERSION + "x"), GOOD_LOG.replace("26.4-", "26.3-"),
                     GOOD_LOG.replace("v26_4", "v26_3"), GOOD_LOG.replace("Enabling WorldEditSlimefun", "Loading"),
                     GOOD_LOG.replace("enabled with", "inactive with"), GOOD_LOG.replace("Done", "Disabling WorldEdit"),
                     GOOD_LOG.replace("Done", "NoSuchMethodError\nDone"), GOOD_LOG + GOOD_LOG):
            with self.subTest(text=text), self.assertRaises(ValueError):
                log.write_text(text)
                we.verify_boot_log(self.root, log)


if __name__ == "__main__":
    unittest.main()
