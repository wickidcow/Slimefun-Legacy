"""Synthetic approval and source identity controls, never release evidence."""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import stage_v84_pack_set as gate
from scripts import verify_v84_pack_set as packs


class StagePackSetTests(unittest.TestCase):
    def setUp(self):
        self.manifest = {
            "schema": 1, "release": "4.1.84", "status": "VERIFIED",
            "review_evidence": dict.fromkeys(packs.REVIEW, "synthetic test only"),
            "assets": {key: {"name": name, "size": 10 + index, "sha256": str(index + 1) * 64}
                       for index, (key, name) in enumerate(packs.NAMES.items())},
            "official_source": {"repository": gate.REPOSITORY, "release_tag": "v4.0.4",
                                "release_id": 17, "source_commit": "a" * 40,
                                "asset_ids": {"java": 11, "models": 12, "geyser": 13}},
        }
        self.source = self.manifest["official_source"]
        self.release = {"id": 17, "tag_name": "v4.0.4", "draft": False, "prerelease": False,
                        "assets": [dict(pin, id=self.source["asset_ids"][key], state="uploaded",
                                        digest="sha256:" + pin["sha256"])
                                   for key, pin in self.manifest["assets"].items()]}
        self.commit = {"sha": "a" * 40}

    def test_exact_source_and_assets(self):
        self.assertEqual(self.source, gate.approved_source(self.manifest))
        self.assertEqual(set(packs.NAMES), set(gate.verify_remote(
            self.manifest, self.source, self.release, self.commit)))

    def test_pending_review_refuses_before_any_download(self):
        self.manifest["status"] = "STAGING"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / gate.PIN_PATH
            path.parent.mkdir()
            path.write_text(json.dumps(self.manifest))
            with patch.object(gate, "api") as api, patch.object(gate, "download") as download:
                with self.assertRaisesRegex(ValueError, "not qualified"):
                    gate.stage(root, root / "dist")
                api.assert_not_called()
                download.assert_not_called()

    def test_unapproved_source_and_historical_geyser_refused(self):
        for field, value in (("repository", "other/repo"), ("release_tag", "v4.0.3"),
                             ("release_tag", "v4.0.4-rc1"), ("release_id", True),
                             ("source_commit", "master")):
            candidate = copy.deepcopy(self.manifest)
            candidate["official_source"][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                gate.approved_source(candidate)
        self.manifest["assets"]["geyser"]["sha256"] = packs.LEGACY_GEYSER
        with self.assertRaisesRegex(ValueError, "Historical Geyser"):
            gate.approved_source(self.manifest)

    def test_wrong_or_duplicate_asset_ids_and_missing_reviews(self):
        candidate = copy.deepcopy(self.manifest)
        candidate["official_source"]["asset_ids"]["models"] = 11
        with self.assertRaisesRegex(ValueError, "duplicate"):
            gate.approved_source(candidate)
        self.manifest["review_evidence"].pop("distribution_rights")
        with self.assertRaisesRegex(ValueError, "review evidence"):
            gate.approved_source(self.manifest)

    def test_staging_refuses_changed_remote_before_linking_any_pack(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            for name in (gate.CORE, gate.BUNDLE):
                (dist / name).write_bytes(b"synthetic release input")
            mapping = root / "src/main/resources/item-models.yml"
            mapping.parent.mkdir(parents=True)
            mapping.write_bytes(b"synthetic map")
            def fake_download(source, name, directory):
                (directory / name).write_bytes(name.encode())
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt", side_effect=[{"state": "before"}, {"state": "changed"}]), patch.object(
                    gate, "download", side_effect=fake_download), patch.object(
                    packs, "verify", return_value={"synthetic": True}) as structural, patch.object(
                    gate.textures, "verify") as texture:
                with self.assertRaisesRegex(ValueError, "release changed"):
                    gate.stage(root, dist)
                structural.assert_called_once()
                texture.assert_called_once()
            self.assertEqual({gate.CORE, gate.BUNDLE}, {p.name for p in dist.iterdir()})

    def test_staging_links_only_the_exact_five_validated_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            for name in (gate.CORE, gate.BUNDLE):
                (dist / name).write_bytes(b"synthetic release input")
            mapping = root / "src/main/resources/item-models.yml"
            mapping.parent.mkdir(parents=True)
            mapping.write_bytes(b"synthetic map")
            def fake_download(source, name, directory):
                (directory / name).write_bytes(name.encode())
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt", return_value={"state": "same"}), patch.object(
                    gate, "download", side_effect=fake_download), patch.object(
                    packs, "verify", return_value={"synthetic": True}), patch.object(gate.textures, "verify"):
                receipt = gate.stage(root, dist)
            self.assertEqual({"synthetic": True}, receipt["verification"])
            self.assertEqual({gate.CORE, gate.BUNDLE, *packs.NAMES.values()}, {p.name for p in dist.iterdir()})
            for name in packs.NAMES.values():
                self.assertEqual(name.encode(), (dist / name).read_bytes())

    def test_remote_release_source_and_asset_drift(self):
        for field, value in (("id", 18), ("tag_name", "v4.0.5"), ("draft", True),
                             ("prerelease", True)):
            release = dict(self.release, **{field: value})
            with self.subTest(field=field), self.assertRaises(ValueError):
                gate.verify_remote(self.manifest, self.source, release, self.commit)
        with self.assertRaisesRegex(ValueError, "tag source"):
            gate.verify_remote(self.manifest, self.source, self.release, {"sha": "b" * 40})
        for field, value in (("digest", "sha256:" + "0" * 64), ("id", 99),
                             ("state", "new"), ("size", 1)):
            release = copy.deepcopy(self.release)
            release["assets"][0][field] = value
            with self.subTest(asset_field=field), self.assertRaises(ValueError):
                gate.verify_remote(self.manifest, self.source, release, self.commit)
        release = copy.deepcopy(self.release)
        release["assets"].append(dict(release["assets"][0]))
        with self.assertRaisesRegex(ValueError, "duplicate official asset"):
            gate.verify_remote(self.manifest, self.source, release, self.commit)


if __name__ == "__main__":
    unittest.main()
