"""Offline controls for a new RC2 replay; no native boot in these tests."""
import copy
import unittest

from scripts.paper_26_4_rc2_replay import identical_roster, select_rc2, digest
from scripts.paper_26_4_runtime_smoke import audit_log
from scripts.test_paper_26_4_runtime_smoke import console


def build(identifier, channel="ALPHA"):
    return {"id": identifier, "channel": channel, "downloads": {"server:default": {
        "checksums": {"sha256": "a" * 64}, "size": 100,
        "url": f"https://fill-data.papermc.io/v1/objects/{'a' * 64}/paper-26.4-rc-2-{identifier}.jar",
    }}}


class RC2ReplayTest(unittest.TestCase):
    def test_select_exact_latest_experimental(self):
        pin = select_rc2([build(37), build(39, "BETA"), build(38)])
        self.assertEqual(pin["build"], 39)
        self.assertEqual(pin["minecraft"], "26.4-rc-2")
        self.assertEqual(pin["launcher_bytes"], 100)

    def test_no_cross_version_or_older_fallback(self):
        wrong = build(40)
        wrong["downloads"]["server:default"]["url"] = wrong["downloads"]["server:default"]["url"].replace("rc-2", "rc-1")
        with self.assertRaises(RuntimeError):
            select_rc2([build(39), wrong])
        for payload in ([], {}, [build(39, "STABLE")], [build(39), build(39)]):
            with self.subTest(payload=payload), self.assertRaises(RuntimeError):
                select_rc2(payload)

    def test_missing_sha_or_oversize(self):
        for key, value in (("checksums", {}), ("size", 2**40), ("size", True),
                           ("url", "https://example.org/paper.jar")):
            row = build(40)
            row["downloads"]["server:default"][key] = value
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                select_rc2([build(39), row])

    def test_exact_44_binary_roster(self):
        selected = [{"repository": f"repo/{i}", "name": f"Plugin{i}", "version": "1",
                     "jar": f"plugin{i}.jar", "commit": "a"*40, "bytes": f"jar{i}".encode(),
                     "sha256": digest(f"jar{i}".encode())} for i in range(44)]
        old = {"selected": [{k: v for k, v in a.items() if k != "bytes"} for a in selected],
               "excluded": [{"name": "WorldEditSlimefun"}]}
        self.assertEqual(len(identical_roster(old, selected, old["excluded"])), 44)
        for field, val in (("bytes", b"changed"), ("version", "2"), ("sha256", "b"*64), ("jar", "wrong.jar")):
            modified = copy.deepcopy(selected)
            modified[0][field] = val
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                identical_roster(old, modified, old["excluded"])
        with self.assertRaises(RuntimeError):
            identical_roster(old, selected[:-1], old["excluded"])
        with self.assertRaises(RuntimeError):
            identical_roster(old, selected, [])

    def test_slash_delimited_error_levels_fail_even_without_known_exception(self):
        for fault in ("[Server thread/ERROR]: unexpected failure",
                      "[Paper Common Worker #0/ERROR]: unexpected failure",
                      "[Server thread/FATAL]: unknown fatal", "[worker/SEVERE]: unknown"):
            with self.subTest(fault=fault), self.assertRaises(RuntimeError):
                audit_log(console() + fault, "4.1.83", "first", 0, False)


if __name__ == "__main__":
    unittest.main()
