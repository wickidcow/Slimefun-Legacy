"""Synthetic rejection controls; these fixtures are never release evidence."""
import copy
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

try:
    from . import verify_v84_pack_set as gate
except ImportError:
    import verify_v84_pack_set as gate


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, "w") as output:
        for name, value in entries.items():
            output.writestr(name, value)
    return raw.getvalue()


class PackSetTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.mapping = b"IE_INFINITY_SWORD: 2302210\nSUPREME_SWORD_SUPREME: 2201900\nMOLTEN_[TEST]: 2200001\n"
        carrier = {"model": {"type": "minecraft:range_dispatch", "property": "minecraft:custom_model_data",
                             "entries": [{"threshold": value, "model": {"type": "minecraft:model", "model": name}}
                                         for value, name in ((2302210, "test:infinity"),
                                                             (2305143, "test:infinity"),
                                                             (2201900, "test:supreme"))]}}
        self.java = archive({"pack.mcmeta": "{}", "pack.png": b"synthetic",
                             "assets/minecraft/items/player_head.json": "{}",
                             "sfl_26_1_plus/assets/minecraft/items/player_head.json": "{}",
                             "assets/minecraft/items/netherite_sword.json": json.dumps(carrier)})
        self.models = archive({gate.MAP_NAME: self.mapping, "README.txt": "synthetic",
                               "SHA256SUMS.txt": gate.sha(self.mapping) + "  " + gate.MAP_NAME + "\n"
                               + gate.sha(self.java) + "  " + gate.NAMES["java"] + "\n"})
        mcpack = archive({
            "textures/item_texture.json": json.dumps({"texture_data": {
                "inf": {"textures": "textures/items/inf"},
                "sup": {"textures": ["textures/items/sup", "textures/items/sup_alt.tga"]},
            }}),
            "textures/items/inf.png": b"synthetic",
            "textures/items/sup.png": b"synthetic",
            "textures/items/sup_alt.tga": b"synthetic",
        })
        self.mcpack_path = "Geyser-Spigot/packs/fixture.mcpack"
        self.geyser_entries = {
            "AUDIT/provenance.json": json.dumps({"input_java_sha256": gate.sha(self.java),
                                                  "input_models_yaml_sha256": gate.sha(self.mapping),
                                                  "input_models_zip_sha256": gate.sha(self.models)}),
            "Geyser-Spigot/custom_mappings/fixture.json": json.dumps({"items": {"minecraft:netherite_sword": [
                {"custom_model_data": value, "bedrock_identifier": "test:" + str(value),
                 "bedrock_options": {"icon": icon}}
                for value, icon in ((2302210, "inf"), (2305143, "inf"), (2201900, "sup"))]}}),
            self.mcpack_path: mcpack,
        }
        self.paths = {key: self.root / name for key, name in gate.NAMES.items()}
        self.manifest = {"schema": 1, "release": "4.1.84", "status": "STAGING", "assets": {},
                         "model_map_sha256": gate.sha(self.mapping), "mapping_count": 3,
                         "geyser_mapping_count": 3, "review_evidence": {},
                         "slimefun_mcpack": {"path": self.mcpack_path, "sha256": gate.sha(mcpack)}}
        self.stage("java", self.java)
        self.stage("models", self.models)
        self.stage("geyser", archive(self.geyser_entries))

    def stage(self, key, raw):
        self.paths[key].write_bytes(raw)
        self.manifest["assets"][key] = {"name": gate.NAMES[key], "size": len(raw), "sha256": gate.sha(raw)}

    def verify(self, release_dir=None):
        return gate.verify(self.manifest, self.mapping, self.paths, release_dir)

    def test_structural_pass_is_not_publication_approval(self):
        self.assertEqual(3, self.verify()["model_ids"])
        with self.assertRaisesRegex(ValueError, "not qualified"):
            self.verify(self.root)

    def test_historical_geyser_rejected(self):
        self.manifest["assets"]["geyser"]["sha256"] = gate.LEGACY_GEYSER
        with self.assertRaisesRegex(ValueError, "Historical Geyser"):
            self.verify()

    def test_wrong_digest_rejected(self):
        self.paths["java"].write_bytes(self.java + b"drift")
        with self.assertRaisesRegex(ValueError, "Exact asset mismatch"):
            self.verify()

    def test_map_drift_rejected(self):
        self.mapping += b"# drift\n"
        with self.assertRaisesRegex(ValueError, "Core/model ZIP mismatch"):
            self.verify()

    def test_geyser_provenance_drift_rejected(self):
        self.geyser_entries["AUDIT/provenance.json"] = "{}"
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Geyser provenance mismatch"):
            self.verify()

    def test_duplicate_mapping_rejected(self):
        name = "Geyser-Spigot/custom_mappings/fixture.json"
        self.geyser_entries["Geyser-Spigot/custom_mappings/duplicate.json"] = self.geyser_entries[name]
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Duplicate Slimefun mapping"):
            self.verify()

    def test_missing_atlas_icon_rejected(self):
        raw = archive({"textures/item_texture.json": '{"texture_data":{"inf":{}}}'})
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing Bedrock atlas icon"):
            self.verify()

    def test_atlas_key_without_texture_file_rejected_even_with_matching_asset_hashes(self):
        with zipfile.ZipFile(io.BytesIO(self.geyser_entries[self.mcpack_path])) as nested:
            entries = {name: nested.read(name) for name in nested.namelist()
                       if name != "textures/items/sup_alt.tga"}
        raw = archive(entries)
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing Bedrock texture file"):
            self.verify()

    def test_malformed_texture_target_rejected(self):
        for value in ([], None, {}, "../icon", "textures/../icon", [123]):
            with self.subTest(value=value), self.assertRaises(ValueError):
                gate.verify_atlas_files({"icon": {"textures": value}}, set())

    def test_texture_path_cannot_be_satisfied_by_unrelated_file(self):
        with self.assertRaisesRegex(ValueError, "Missing Bedrock texture file"):
            gate.verify_atlas_files({"icon": {"textures": "textures/items/icon"}},
                                    {"textures/items/icon.png.bak"})

    def test_qualified_synthetic_layout_requires_exact_five_files_and_embedded_map(self):
        self.manifest["status"] = "VERIFIED"
        self.manifest["review_evidence"] = dict.fromkeys(gate.REVIEW, "synthetic control only")
        core = self.root / "Slimefun-Legacy4.1.84.jar"
        bundle = self.root / "SF_Addons_1.21.11-26.3.zip"
        core.write_bytes(archive({gate.MAP_NAME: self.mapping}))
        bundle.write_bytes(archive({"fixture.jar": b"synthetic"}))
        self.verify(self.root)
        core.write_bytes(archive({gate.MAP_NAME: b"wrong"}))
        with self.assertRaisesRegex(ValueError, "Final JAR embedded map mismatch"):
            self.verify(self.root)
        core.write_bytes(archive({gate.MAP_NAME: self.mapping}))
        (self.root / "extra.zip").write_bytes(b"unapproved")
        with self.assertRaisesRegex(ValueError, "five-asset release layout"):
            self.verify(self.root)


if __name__ == "__main__":
    unittest.main()
