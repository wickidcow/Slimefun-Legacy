"""Offline controls for the v84-specific texture publication gate."""
import copy
import json
import os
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
                         review_evidence=dict.fromkeys(gate.REQUIREMENTS, "synthetic control only"))
        self.mapping = dict(self.lock["initial_ie2_mappings"])
        for i, name in enumerate(self.lock["ie2_reference"]["modern_datacard_ids"]):
            self.mapping[name] = 2303000 + i
        self.jar = self.root / "candidate.jar"
        self.pack = self.root / "candidate.zip"
        self.source = self.root / "src/main/resources/item-models.yml"
        self.source.parent.mkdir(parents=True)
        self.aliases = self.source.with_name(gate.ALIASES)
        self.aliases.write_text("".join(f"{name}={old},{new}\n" for name, (old, new) in gate.HEADS.items()))
        self.write_map()
        self.lock["verified_routes"] = [
            {"id": name, "model_data": value, "carrier": "player_head",
             "base_model": "test:item/" + name.lower(), "overlay_model": "test:item/" + name.lower()}
            for name, value in self.mapping.items()]
        for row in self.lock["verified_routes"]:
            name = row["id"]
            if name in gate.HEADS:
                model = "infinityexpansion2:item/sf_expansion/" + name[3:].lower()
                row.update(base_model=model, overlay_model=model, texture_sha256=gate.sha(name.encode()))
        self.write_pack()

    def write_map(self):
        raw = "".join(f"{name}: {value}\n" for name, value in self.mapping.items()).encode()
        self.source.write_bytes(raw)
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("item-models.yml", raw)
            archive.writestr(gate.ALIASES, self.aliases.read_bytes())
        self.lock["approved_model_map_sha256"] = gate.sha(raw)

    def write_pack(self, omit_overlay=False, *, missing_reset=False, changed_texture=False, swap=False):
        with zipfile.ZipFile(self.pack, "w") as archive:
            for row in self.lock["verified_routes"]:
                if row["id"] in gate.HEADS:
                    slug = row["base_model"].split(":")[1]
                    folder = "assets/infinityexpansion2/"
                    archive.writestr(folder + "models/" + slug + ".json", json.dumps({
                        "parent": "item/generated", "textures": {"layer0": row["base_model"]}}))
                    texture = folder + "textures/" + slug + ".png"
                    archive.writestr(texture, row["id"].encode())
                    if row["id"] == "IE_VOID_CAPACITOR":
                        archive.writestr(texture + ".mcmeta", '{"animation":{"frametime":3}}')
                        if changed_texture:
                            archive.writestr("sfl_26_2_plus/" + texture, b"substitution")
                else:
                    archive.writestr("assets/test/models/item/" + row["id"].lower() + ".json", "{}")
            entries = [{"threshold": row["model_data"], "model": {
                "type": "minecraft:model", "model": row["base_model"]}}
                for row in self.lock["verified_routes"]]
            fallback = {"type": "minecraft:special", "base": "minecraft:item/template_skull",
                        "model": {"type": "minecraft:player_head"}}
            entries.extend({"threshold": new + 1, "model": fallback} for _, new in gate.HEADS.values())
            carrier = {"model": {"type": "minecraft:range_dispatch",
                                 "property": "minecraft:custom_model_data",
                                 "fallback": fallback, "entries": entries}}
            archive.writestr("assets/minecraft/items/player_head.json", json.dumps(carrier))
            if omit_overlay:
                entries.pop(0)
            if missing_reset:
                entries.pop()
            if swap:
                values = [entry for entry in entries if entry["threshold"] in (2302006, 2302008)]
                values[0]["model"], values[1]["model"] = values[1]["model"], values[0]["model"]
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

    def test_reject_four_unrelated_head_ids(self):
        self.lock["missing_head_ids"] = ["A", "B", "C", "D"]
        with self.assertRaisesRegex(ValueError, "four missing heads"):
            self.verify()

    def test_reject_swapped_machines_even_when_both_numbers_exist(self):
        self.write_pack(swap=True)
        with self.assertRaisesRegex(ValueError, "Missing exact CMD route"):
            self.verify()

    def test_reject_missing_head_reset(self):
        self.write_pack(missing_reset=True)
        with self.assertRaisesRegex(ValueError, "route or reset"):
            self.verify()

    def test_reject_newer_overlay_texture_swap(self):
        self.write_pack(changed_texture=True)
        with self.assertRaisesRegex(ValueError, "texture changed"):
            self.verify()

    def test_reject_missing_and_stale_migration_aliases(self):
        self.aliases.write_text(self.aliases.read_text().replace("2305114,", "2305117,"))
        with self.assertRaisesRegex(ValueError, "Bundled Doctor aliases"):
            self.verify()
        self.write_map()
        with self.assertRaisesRegex(ValueError, "Incorrect Doctor alias"):
            self.verify()

    def test_committed_roster_covers_default_routes_and_migration(self):
        root = Path(__file__).resolve().parents[1]
        lock = json.loads((root / "compatibility/v84-texture-bundle.json").read_text())
        original, cards, heads = gate.roster(lock)
        rows = {row["id"]: row for row in lock["verified_routes"]}
        self.assertEqual(len(rows), len(lock["verified_routes"]))
        self.assertEqual(set(original) | set(cards) | set(heads), set(rows))
        actual = gate.read_models((root / "src/main/resources/item-models.yml").read_bytes())
        for name, row in rows.items():
            self.assertEqual(actual[name], row["model_data"])
        # Group defaults from the two IE2 config files and MobDataCardGuideGroups at 870ee0e2.
        # Selecting another valid chestplate would otherwise be invisible in a four-way selector.
        defaults = {name: row["carrier"] for name, row in rows.items() if name.startswith("IE_MOB_DATA_CARD_")}
        self.assertEqual(89, len(defaults))
        self.assertEqual("5203b2735649f6a3d3afb60f8324e3e4c879130cb40d63181b5d3ec08d91fa36",
                         gate.sha(json.dumps(defaults, sort_keys=True, separators=(",", ":")).encode()))
        aliases = (root / "src/main/resources" / gate.ALIASES).read_text().splitlines()
        for name, (old, current) in gate.HEADS.items():
            self.assertIn(f"{name}={old},{current}", aliases)
            self.assertEqual("player_head", rows[name]["carrier"])
            self.assertEqual(current, rows[name]["model_data"])

    @unittest.skipUnless(os.environ.get("SFL_V84_CORE_JAR") and os.environ.get("SFL_V84_JAVA_ZIP"),
                         "Optional exact JAR and pack check")
    def test_real_staged_routes_without_granting_approval(self):
        root = Path(__file__).resolve().parents[1]
        lock = json.loads((root / "compatibility/v84-texture-bundle.json").read_text())
        before = copy.deepcopy(lock)
        count = gate.verify_routes(root, lock, Path(os.environ["SFL_V84_CORE_JAR"]),
                                   Path(os.environ["SFL_V84_JAVA_ZIP"]))
        self.assertEqual(173, count)
        self.assertEqual(before, lock)

    def test_reject_missing_overlay_route(self):
        self.write_pack(omit_overlay=True)
        with self.assertRaisesRegex(ValueError, "Missing exact CMD route"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
