"""Offline controls for the v84-specific texture publication gate."""
import copy
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from scripts import verify_v84_texture_bundle as gate


class TextureBundleGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.lock = json.loads((Path(__file__).resolve().parents[1] /
                               "compatibility/v84-texture-bundle.json").read_text())
        self.lock.update(status="VERIFIED", requirements=dict.fromkeys(gate.REQUIREMENTS, "VERIFIED"),
                         review_evidence=dict.fromkeys(gate.REQUIREMENTS, "synthetic control only"),
                         missing_head_ids=["TEST_HEAD_A", "TEST_HEAD_B", "TEST_HEAD_C", "TEST_HEAD_D"])
        self.mapping = dict(self.lock["initial_ie2_mappings"])
        for i, name in enumerate(self.lock["ie2_reference"]["modern_datacard_ids"]):
            self.mapping[name] = 2303000 + i
        for i, name in enumerate(self.lock["missing_head_ids"]):
            self.mapping[name] = 2304000 + i
        self.jar = self.root / "candidate.jar"
        self.pack = self.root / "candidate.zip"
        self.source = self.root / "src/main/resources/item-models.yml"
        self.source.parent.mkdir(parents=True)
        self.write_map()
        self.lock["verified_routes"] = [
            {"id": name, "model_data": value, "carrier": "player_head",
             "base_model": "test:item/" + name.lower(), "overlay_model": "test:item/" + name.lower()}
            for name, value in self.mapping.items()]
        self.write_pack()

    def write_map(self):
        raw = "".join(f"{name}: {value}\n" for name, value in self.mapping.items()).encode()
        self.source.write_bytes(raw)
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("item-models.yml", raw)
        self.lock["approved_model_map_sha256"] = gate.sha(raw)

    def write_pack(self, omit_overlay=False):
        with zipfile.ZipFile(self.pack, "w") as archive:
            for row in self.lock["verified_routes"]:
                archive.writestr("assets/test/models/item/" + row["id"].lower() + ".json", "{}")
            entries = [{"threshold": row["model_data"], "model": {
                "type": "minecraft:model", "model": row["base_model"]}}
                for row in self.lock["verified_routes"]]
            carrier = {"model": {"type": "minecraft:range_dispatch",
                                 "property": "minecraft:custom_model_data",
                                 "entries": entries}}
            archive.writestr("assets/minecraft/items/player_head.json", json.dumps(carrier))
            if omit_overlay:
                entries.pop()
            archive.writestr("sfl_26_1_plus/assets/minecraft/items/player_head.json", json.dumps(carrier))
        raw = self.pack.read_bytes()
        self.lock["approved_pack_sha256"] = gate.sha(raw)
        self.pin = {"release_tag": "v4.0.4", "stability": "stable",
                    "sha256": gate.sha(raw), "size": len(raw)}

    def verify(self):
        gate.verify(self.root, self.lock, self.pin, self.jar, self.pack)

    def test_pending_never_qualifies(self):
        # Release CI runs these tests immediately before requiring a verified
        # lock. Create each negative control from the complete synthetic one.
        pending = dict(self.lock, status="PENDING")
        with self.assertRaisesRegex(ValueError, "incomplete"):
            gate.qualified_requirements(pending)
        for requirement in sorted(gate.REQUIREMENTS):
            pending = copy.deepcopy(self.lock)
            pending["requirements"][requirement] = "PENDING"
            with self.subTest(requirement=requirement), self.assertRaisesRegex(ValueError, "incomplete"):
                gate.qualified_requirements(pending)

    def test_complete_synthetic_control(self):
        self.verify()

    def test_reject_previous_pack(self):
        self.pin["release_tag"] = "v4.0.3"
        with self.assertRaisesRegex(ValueError, "prior v4.0.3"):
            self.verify()

    def test_reject_mapping_drift(self):
        self.source.write_bytes(self.source.read_bytes() + b"# unexpected\n")
        with self.assertRaisesRegex(ValueError, "embedded"):
            self.verify()

    def test_reject_missing_datacard(self):
        del self.mapping[self.lock["ie2_reference"]["modern_datacard_ids"][0]]
        self.write_map()
        with self.assertRaisesRegex(ValueError, "Missing nonzero mapping"):
            self.verify()

    def test_reject_incomplete_missing_head_roster(self):
        self.lock["missing_head_ids"].pop()
        with self.assertRaisesRegex(ValueError, "four missing heads"):
            self.verify()

    def test_reject_missing_overlay_route(self):
        self.write_pack(omit_overlay=True)
        with self.assertRaisesRegex(ValueError, "Missing exact CMD route"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
