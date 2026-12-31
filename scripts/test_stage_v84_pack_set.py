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
                                "asset_ids": {"java": 11, "models": 12, "geyser": 13, "hosted_alias": 14}},
        }
        for key, name in packs.NAMES.items():
            raw = name.encode()
            self.manifest["assets"][key].update(size=len(raw), sha256=packs.sha(raw))
        self.source = self.manifest["official_source"]
        self.release = {"id": 17, "tag_name": "v4.0.4", "draft": False, "prerelease": False,
                        "assets": [dict(pin, id=self.source["asset_ids"][key], state="uploaded",
                                        digest="sha256:" + pin["sha256"])
                                   for key, pin in self.manifest["assets"].items()]}
        self.release["assets"].append(dict(self.release["assets"][0], id=14, name="SlimefunLegacyRP.zip"))
        self.commit = {"sha": "a" * 40}

    @staticmethod
    def fake_download(source, name, directory):
        payload = packs.NAMES["java"] if name == "SlimefunLegacyRP.zip" else name
        (directory / name).write_bytes(payload.encode())

    def test_exact_source_and_assets(self):
        self.assertEqual(self.source, gate.approved_source(self.manifest))
        self.assertEqual({*packs.NAMES, "hosted_alias"}, set(gate.verify_remote(
            self.manifest, self.source, self.release, self.commit)))

    def test_reject_unreviewed_extra_file_even_when_all_four_assets_match(self):
        self.release["assets"].append(dict(self.release["assets"][0], id=99, name="extra.zip"))
        with self.assertRaisesRegex(ValueError, "additional official pack asset"):
            gate.verify_remote(self.manifest, self.source, self.release, self.commit)

    def test_separate_geyser_download_is_never_staged_or_used_as_a_replacement(self):
        source = dict(self.source, release_id=483447474, source_commit="fbd36540992e7ea725c8c9c2b6f5b67793e0a419")
        release = dict(self.release, id=source["release_id"])
        commit = {"sha": source["source_commit"]}
        expected = gate.verify_remote(self.manifest, source, release, commit)
        extra = dict(gate.EXCLUDED_GEYSER)
        assets = release["assets"]
        def verify(rows):
            return gate.verify_remote(self.manifest, source, dict(release, assets=rows), commit)
        self.assertEqual(expected, verify([extra, *assets]))
        self.assertEqual(set(gate.SOURCE_ASSETS), set(expected))
        for key in extra:
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify([*assets, dict(extra, **{key: "wrong"})])
        for key in ("id", "size"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify([*assets, dict(extra, **{key: float(extra[key])})])
        with self.assertRaises(ValueError):
            verify([*assets, extra, extra])
        with self.assertRaises(ValueError):
            verify([extra, *(a for a in assets if a["name"] != packs.NAMES["geyser"])])
        with self.assertRaises(ValueError):
            gate.verify_remote(self.manifest, self.source,
                               dict(self.release, assets=[*assets, extra]), self.commit)

    def test_refuse_malformed_official_asset_and_non_integer_metadata(self):
        for key in ("id", "size"):
            for index in range(len(self.release["assets"])):
                candidate = copy.deepcopy(self.release)
                row = candidate["assets"][index]
                row[key] = float(row[key])
                with self.subTest(key=key, index=index), self.assertRaises(ValueError):
                    gate.verify_remote(self.manifest, self.source, candidate, self.commit)
        for candidate in (dict(self.release, id=float(self.release["id"])),
                          dict(self.release, assets=[*self.release["assets"], None])):
            with self.assertRaises(ValueError):
                gate.verify_remote(self.manifest, self.source, candidate, self.commit)

    def test_hosted_alias_pin_must_exist_and_be_distinct(self):
        for value in (None, 0, True, 11):
            candidate = copy.deepcopy(self.manifest)
            ids = candidate["official_source"]["asset_ids"]
            if value is None:
                del ids["hosted_alias"]
            else:
                ids["hosted_alias"] = value
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, "official pack asset IDs"):
                gate.approved_source(candidate)

    def test_hosted_alias_metadata_must_match_the_pinned_java_pack(self):
        for changes in ({"name": "unrelated.zip"}, {"size": 1}, {"digest": "sha256:" + "1" * 64},
                        {"id": 15}, {"state": "new"}):
            release = copy.deepcopy(self.release)
            release["assets"][-1].update(changes)
            with self.subTest(changes=changes), self.assertRaisesRegex(ValueError, "SlimefunLegacyRP.zip"):
                gate.verify_remote(self.manifest, self.source, release, self.commit)
        release = copy.deepcopy(self.release)
        release["assets"].append(dict(release["assets"][-1], id=15))
        with self.assertRaisesRegex(ValueError, "duplicate official asset"):
            gate.verify_remote(self.manifest, self.source, release, self.commit)

    def test_default_latest_route_must_resolve_the_reviewed_official_release(self):
        repo = "repos/" + gate.REPOSITORY
        docs = {repo + "/releases/tags/v4.0.4": self.release,
                repo + "/commits/v4.0.4": self.commit, repo + "/releases/latest": self.release}
        with patch.object(gate, "api", side_effect=docs.__getitem__):
            gate.remote_receipt(self.manifest, self.source)
            for stale in (dict(self.release, id=18, tag_name="v4.0.5"),
                          dict(self.release, assets=self.release["assets"][:-1])):
                docs[repo + "/releases/latest"] = stale
                with self.subTest(id=stale["id"]), self.assertRaises(ValueError):
                    gate.remote_receipt(self.manifest, self.source)

    def test_stale_downloaded_alias_or_java_rejected_before_staging_any_pack(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            for name in (gate.CORE, gate.BUNDLE):
                (dist / name).write_bytes(b"synthetic release input")
            mapping = root / "src/main/resources/item-models.yml"
            mapping.parent.mkdir(parents=True)
            mapping.write_bytes(b"synthetic map")

            for stale in ("SlimefunLegacyRP.zip", packs.NAMES["java"]):
                def download(source, name, directory):
                    if name == stale:
                        (directory / name).write_bytes(b"stale prior Java pack")
                    else:
                        self.fake_download(source, name, directory)

                with self.subTest(name=stale), patch.object(
                        gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                        gate, "remote_receipt", return_value={}), patch.object(
                        gate, "download", side_effect=download), patch.object(
                        packs, "verify") as structural, patch.object(gate.textures, "verify"):
                    with self.assertRaisesRegex(ValueError, "SlimefunLegacyRP.zip"):
                        gate.stage(root, dist)
                    structural.assert_not_called()
                self.assertEqual({gate.CORE, gate.BUNDLE}, {p.name for p in dist.iterdir()})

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

    def test_missing_or_stale_member_review_refuses_before_builds_and_downloads(self):
        primary = "Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack"
        self.manifest["slimefun_mcpack"] = {"path": primary, "sha256": "a" * 64}
        review = {"schema": 1, "archive_sha256": self.manifest["assets"]["geyser"]["sha256"],
                  "primary": primary, "members": {
                      primary: {"sha256": "b" * 64, "size": 1, "role": "primary-pack",
                                "decision": "approved-for-general-distribution",
                                "evidence": "https://example.invalid/test"}}}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / gate.PIN_PATH
            path.parent.mkdir()
            for receipt, reason in ((None, "Missing or invalid Geyser member review"),
                                    (review, "primary pack digest differs")):
                self.manifest["geyser_member_review"] = receipt
                path.write_text(json.dumps(self.manifest))
                with self.subTest(reason=reason), patch.object(gate, "api") as api, patch.object(
                        gate, "download") as download, patch.object(gate.textures, "qualified_requirements") as texture:
                    with self.assertRaisesRegex(ValueError, reason):
                        gate.preflight(root)
                    api.assert_not_called()
                    download.assert_not_called()
                    texture.assert_not_called()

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
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt", side_effect=[{"state": "before"}, {"state": "changed"}]), patch.object(
                    gate, "download", side_effect=self.fake_download), patch.object(
                    packs, "verify", return_value={"synthetic": True}) as structural, patch.object(
                    gate.textures, "verify") as texture:
                with self.assertRaisesRegex(ValueError, "release changed"):
                    gate.stage(root, dist)
                structural.assert_called_once()
                texture.assert_called_once()
            self.assertEqual({gate.CORE, gate.BUNDLE}, {p.name for p in dist.iterdir()})

    def test_staging_links_only_the_exact_five_validated_files(self):
        for version in ("4.1.84", "4.1.85", "4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91"):
            with self.subTest(version=version):
                self.check_staged_files(version)

    def test_v85_rejects_v84_core_and_unreviewed_successor_before_download(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            for name in (gate.CORE, gate.BUNDLE):
                (dist / name).write_bytes(b"synthetic release input")
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt") as remote:
                with self.assertRaises(ValueError):
                    gate.stage(root, dist, core_version="4.1.85")
                with self.assertRaisesRegex(ValueError, "Unreviewed core version"):
                    gate.stage(root, dist, core_version="4.1.92")
                remote.assert_not_called()

    def test_v85_rejects_the_old_archive_with_the_correct_core(self):
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp)
            for name in (packs.core_name("4.1.85"), gate.BUNDLE):
                (dist / name).write_bytes(b"synthetic input")
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt") as remote:
                with self.assertRaisesRegex(ValueError, "exactly the two verified"):
                    gate.stage(dist, dist, core_version="4.1.85")
                remote.assert_not_called()

    def check_staged_files(self, version):
        bundle = "SFLAddons_1.21.11-26.4.1.zip" if version in ("4.1.85", "4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91") else gate.BUNDLE
        core = f"Slimefun-Legacy{version}.jar"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            for name in (core, bundle):
                (dist / name).write_bytes(b"synthetic release input")
            mapping = root / "src/main/resources/item-models.yml"
            mapping.parent.mkdir(parents=True)
            mapping.write_bytes(b"synthetic map")
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt", return_value={"state": "same"}), patch.object(
                    gate, "download", side_effect=self.fake_download), patch.object(
                    packs, "verify", return_value={"synthetic": True}), patch.object(gate.textures, "verify"):
                receipt = gate.stage(root, dist, core_version=version)
            self.assertEqual({"synthetic": True}, receipt["verification"])
            self.assertEqual({p.name: gate.promotion.fingerprint(p) for p in dist.iterdir()},
                             receipt["file_sha256"])
            receipt_path = root / "receipt.json"
            receipt_path.write_text(json.dumps(receipt))
            with patch.object(gate, "preflight", return_value=(self.manifest, self.source, {})), patch.object(
                    gate, "remote_receipt", return_value={"state": "same"}):
                gate.verify_staged_receipt(root, dist, receipt_path, core_version=version)
                (dist / core).write_bytes(b"changed core")
                with self.assertRaisesRegex(ValueError, "bytes changed before publication"):
                    gate.verify_staged_receipt(root, dist, receipt_path, core_version=version)
            self.assertEqual({core, bundle, *packs.NAMES.values()}, {p.name for p in dist.iterdir()})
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
