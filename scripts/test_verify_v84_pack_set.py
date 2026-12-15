"""Synthetic rejection controls and an opt-in check of the official staging files."""
import copy
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
import zipfile

try:
    from . import verify_v84_pack_set as gate
except ImportError:
    import verify_v84_pack_set as gate


@unittest.skipUnless(os.getenv("SFL_V84_FINAL_PACK_DIR"), "Final official staging archives not supplied")
class FinalPackReview(unittest.TestCase):
    def test_staging_receipt_and_exact_deferral(self):
        root = Path(__file__).resolve().parents[1]
        manifest = gate.unique_json((root / "compatibility/v84-pack-set.json").read_bytes())
        paths = {k: Path(os.environ["SFL_V84_FINAL_PACK_DIR"]) / v for k, v in gate.NAMES.items()}
        source = (root / "src/main/resources/item-models.yml").read_bytes()
        report = gate.verify(manifest, source, paths)
        self.assertEqual(32, report["reviewed_geyser_members"])
        self.assertEqual("OWNER_DEFERRED", report["bedrock_client_review"])
        self.assertEqual(458, report["ie2_exact_pairs_per_layer"])
        self.assertEqual(127, report["armor_inventory_routes_checked"])
        self.assertEqual([], report["unresolved_operator_directions"])
        self.assertEqual([], report["unresolved_companion_metadata"])
        if manifest["status"] == "STAGING":
            self.assertIsNone(manifest["official_source"])
            with self.assertRaisesRegex(ValueError, "not qualified"):
                gate.metadata.approved_source(manifest, gate.NAMES, gate.REVIEW, gate.LEGACY_GEYSER)

        false_claim = copy.deepcopy(manifest)
        false_claim["review_evidence"]["bedrock_client"] = "VERIFIED"
        with self.assertRaisesRegex(ValueError, "Missing exact owner evidence"):
            gate.verify(false_claim, source, paths)


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, "w") as output:
        for name, value in entries.items():
            output.writestr(name, value)
    return raw.getvalue()


def hotbar_fixture():
    java = {"pack.mcmeta": json.dumps({"overlays": {"entries": [
        {"directory": "sfl_26_1_plus", "min_format": 84, "max_format": 9999},
        {"directory": "sfl_26_2_plus", "min_format": 88, "max_format": 9999},
    ]}})}
    items, atlas, textures = {}, {}, {}
    for item_id, (carrier, number) in gate.hotbar.PETS.items():
        resource = "item/legacy_additions/" + item_id.lower()
        model = "hotbarpets:" + resource
        java["assets/hotbarpets/models/" + resource + ".json"] = json.dumps({
            "parent": "minecraft:item/generated", "textures": {"layer0": model}})
        java["assets/hotbarpets/textures/" + resource + ".png"] = gate.hotbar.PNG + b"synthetic"
        for index, layer in enumerate(gate.hotbar.LAYERS):
            fallback = {"type": "minecraft:model", "model": "minecraft:item/" + carrier}
            if carrier == "red_bed":
                if index == 0:
                    fallback = {"type": "minecraft:special", "model": {"type": "minecraft:bed"}}
                elif index == 1:
                    fallback = {"type": "minecraft:composite", "models": [
                        {"type": "minecraft:special", "model": {"type": "minecraft:bed", "part": part}}
                        for part in ("head", "foot")]}
                else:
                    fallback = {"type": "minecraft:composite", "models": [
                        {"type": "minecraft:model", "model": "minecraft:block/red_bed_" + part}
                        for part in ("head", "foot")]}
            java[layer + "assets/minecraft/items/" + carrier + ".json"] = json.dumps({"model": {
                "type": "minecraft:range_dispatch", "property": "minecraft:custom_model_data",
                "fallback": fallback, "entries": [
                    {"threshold": number, "model": {"type": "minecraft:model", "model": model}},
                    {"threshold": number + 1, "model": fallback},
                ]}})
        icon = item_id.lower()
        target = "textures/items/" + icon
        items["minecraft:" + carrier] = [{"custom_model_data": number,
                                          "bedrock_identifier": "test:" + str(number),
                                          "bedrock_options": {"icon": icon}}]
        atlas[icon] = {"textures": target}
        textures[target + ".png"] = gate.hotbar.PNG + b"synthetic"
    return java, items, atlas, textures


def infernal_fixture():
    java, items, atlas, textures, dispatches = {}, {}, {}, {}, {}
    for item, (carrier, number) in gate.infernal.ROUTES.items():
        resource = "item/legacy_additions/" + item.lower()
        target = "infernalexpansion:" + resource
        java["assets/infernalexpansion/models/" + resource + ".json"] = json.dumps({
            "parent": "minecraft:item/generated", "textures": {"layer0": target}})
        java["assets/infernalexpansion/textures/" + resource + ".png"] = gate.infernal.PNG + b"synthetic"
        fallback = {"type": "model", "model": "item/" + carrier}
        node = dispatches.setdefault(carrier, {"type": "range_dispatch", "property": "custom_model_data",
                                               "fallback": fallback, "entries": []})
        node["entries"].extend([{"threshold": number, "model": {"type": "minecraft:model", "model": target}},
                                {"threshold": number + 1, "model": fallback}])
        icon = "sfl_legacy." + carrier + "_" + str(number)
        texture = "textures/items/sfl_legacy/" + carrier + "_" + str(number)
        items.setdefault("minecraft:" + carrier, []).append({
            "custom_model_data": number, "bedrock_identifier": "test:" + str(number),
            "bedrock_options": {"icon": icon}})
        atlas[icon] = {"textures": texture}
        textures[texture + ".png"] = gate.infernal.PNG + b"synthetic"
    for carrier, node in dispatches.items():
        if carrier in ("firework_star", "nether_star"):
            node = {"type": "minecraft:select", "property": "custom_model_data", "index": 0,
                    "cases": [], "fallback": node}
        java["assets/minecraft/items/" + carrier + ".json"] = json.dumps({"model": node})
    return java, items, atlas, textures


class PackSetTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.mapping = b"IE_INFINITY_SWORD: 2302210\nSUPREME_SWORD_SUPREME: 2201900\nMOLTEN_[TEST]: 2200001\n"
        self.mapping += "".join(f"{key}: {number}\n" for key, (_, number) in gate.hotbar.PETS.items()).encode()
        self.mapping += "".join(f"{key}: {number}\n" for key, (_, number) in gate.infernal.ROUTES.items()).encode()
        pet_java, pet_items, pet_atlas, pet_textures = hotbar_fixture()
        inf_java, inf_items, inf_atlas, inf_textures = infernal_fixture()
        carrier = {"model": {"type": "minecraft:range_dispatch", "property": "minecraft:custom_model_data",
                             "entries": [{"threshold": value, "model": {"type": "minecraft:model", "model": name}}
                                         for value, name in ((2302210, "test:infinity"),
                                                             (2305143, "test:infinity"),
                                                             (2201900, "test:supreme"))]}}
        self.java_entries = {"pack.png": b"synthetic",
                             "assets/minecraft/items/player_head.json": "{}",
                             "sfl_26_1_plus/assets/minecraft/items/player_head.json": "{}",
                             "assets/minecraft/items/netherite_sword.json": json.dumps(carrier), **pet_java, **inf_java}
        self.java = archive(self.java_entries)
        self.models = archive({gate.MAP_NAME: self.mapping, "README.txt": "synthetic",
                               "SHA256SUMS.txt": gate.sha(self.mapping) + "  " + gate.MAP_NAME + "\n"
                               + gate.sha(self.java) + "  " + gate.NAMES["java"] + "\n"})
        self.atlas = {"inf": {"textures": "textures/items/inf"},
                      "sup": {"textures": "textures/items/sup"}, **pet_atlas, **inf_atlas}
        self.mcpack_entries = {"textures/items/inf.png": b"synthetic", "textures/items/sup.png": b"synthetic",
                              **pet_textures, **inf_textures,
                              "textures/item_texture.json": json.dumps({"texture_data": self.atlas})}
        self.mcpack_entries["manifest.json"] = json.dumps({
            "format_version": 2,
            "header": {"uuid": "00000000-0000-0000-0000-000000000001", "version": [1, 0, 9]},
            "modules": [{"uuid": "00000000-0000-0000-0000-000000000002",
                         "type": "resources", "version": [1, 0, 9]}],
        })
        mcpack = archive(self.mcpack_entries)
        self.mcpack_path = "Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack"
        self.geyser_entries = {
            "AUDIT/provenance.json": json.dumps({"input_java_sha256": gate.sha(self.java),
                                                  "input_models_yaml_sha256": gate.sha(self.mapping),
                                                  "input_models_zip_sha256": gate.sha(self.models)}),
            "Geyser-Spigot/custom_mappings/fixture.json": json.dumps({"items": {**pet_items, **inf_items, "minecraft:netherite_sword": [
                {"custom_model_data": value, "bedrock_identifier": "test:" + str(value),
                 "bedrock_options": {"icon": icon}}
                for value, icon in ((2302210, "inf"), (2305143, "inf"), (2201900, "sup"))]}}),
            self.mcpack_path: mcpack,
        }
        fixture_path = "Geyser-Spigot/custom_mappings/fixture.json"
        mapping = json.loads(self.geyser_entries[fixture_path])
        mapping["format_version"] = 2
        for rows in mapping["items"].values():
            for row in rows:
                row["type"] = "legacy"
        self.geyser_entries[fixture_path] = json.dumps(mapping)
        self.paths = {key: self.root / name for key, name in gate.NAMES.items()}
        self.manifest = {"schema": 1, "release": "4.1.84", "status": "STAGING", "assets": {},
                         "model_map_sha256": gate.sha(self.mapping), "mapping_count": 15,
                         "geyser_mapping_count": 15, "review_evidence": {},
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
        receipt = self.verify()
        self.assertEqual(15, receipt["model_ids"])
        self.assertIsNone(receipt["armor_inventory_routes_checked"])
        self.assertEqual(3, len(receipt["unresolved_companion_metadata"]))
        self.assertTrue(receipt["unresolved_operator_directions"])
        with self.assertRaisesRegex(ValueError, "not qualified"):
            self.verify(self.root)

    def test_full_staging_cannot_skip_ie2_carrier_validation(self):
        from unittest.mock import patch

        missing = 2596 - self.manifest["mapping_count"]
        self.mapping += "".join(f"FIXTURE_{i}: {3000000 + i}\n" for i in range(missing)).encode()
        self.manifest["mapping_count"] = 2596
        self.manifest["model_map_sha256"] = gate.sha(self.mapping)
        self.restage_java(self.java_entries)
        with self.assertRaisesRegex(ValueError, "IE2 canonical ID roster changed"):
            self.verify()
        artwork = {"count": 458, "sha256": "a" * 64}
        with patch.object(gate.ie2_routes, "verify_current_pairs", return_value=458) as routes, patch.object(
                gate.ie2_routes, "canonical_ids", return_value={2302210: "IE_INFINITY_SWORD"}) as ids, patch.object(
                gate.ie2_art, "verify", return_value=artwork) as art, patch.object(
                gate.armor, "verify", return_value=[{}] * 127) as armor:
            receipt = self.verify()
            self.assertEqual(458, receipt["ie2_exact_pairs_per_layer"])
            self.assertEqual(artwork, receipt["ie2_inventory_art_review"])
            self.assertEqual(127, receipt["armor_inventory_routes_checked"])
            self.assertEqual(2596, receipt["bedrock_numeric_coverage"]["assigned_slimefun_ids"])
            self.assertIn("Geyser provenance coverage counts missing",
                          receipt["unresolved_companion_metadata"])
            routes.assert_called_once()
            ids.assert_called_once()
            art.assert_called_once()
            armor.assert_called_once()
            art.side_effect = ValueError("IE2 inventory artwork differs")
            with self.assertRaisesRegex(ValueError, "IE2 inventory artwork differs"):
                self.verify()
            art.side_effect = None
            armor.side_effect = ValueError("Armor inventory artwork differs")
            with self.assertRaisesRegex(ValueError, "Armor inventory artwork differs"):
                self.verify()

    def test_small_synthetic_fixture_is_not_full_ie2_evidence(self):
        receipt = self.verify()
        self.assertIsNone(receipt["ie2_exact_pairs_per_layer"])
        self.assertIsNone(receipt["ie2_inventory_art_review"])

    def test_duplicate_bedrock_uuid_refused_even_with_updated_pins(self):
        self.geyser_entries["Geyser-Spigot/packs/duplicate.mcpack"] = archive(self.mcpack_entries)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Duplicate Bedrock UUID"):
            self.verify()

    def test_portable_archive_collision_rejected_even_with_updated_pins(self):
        entries = dict(self.geyser_entries)
        entries["AUDIT/Collision.txt"] = "first"
        entries["AUDIT/collision.txt"] = "second"
        self.stage("geyser", archive(entries))
        with self.assertRaisesRegex(ValueError, "Ambiguous portable ZIP path"):
            self.verify()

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

    def test_external_exact_selector_rejected_even_with_updated_pins(self):
        from_path = "Geyser-Spigot/custom_mappings/albion_valhallammo_mappings.json"
        self.geyser_entries[from_path] = json.dumps({"format_version": 2, "items": {
            "minecraft:netherite_sword": [{"type": "definition", "bedrock_identifier": "other:collision",
                "predicate": [{"type": "range_dispatch", "property": "custom_model_data",
                               "index": 0, "scale": 1.0, "threshold": 2302210.0}]}]}})
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "External definition competes"):
            self.verify()

    def test_missing_atlas_icon_rejected(self):
        raw = archive({"textures/item_texture.json": '{"texture_data":{"inf":{}}}'})
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing Bedrock atlas icon"):
            self.verify()


    def restage_java(self, entries):
        self.java = archive(entries)
        self.stage("java", self.java)
        self.models = archive({gate.MAP_NAME: self.mapping, "README.txt": "synthetic",
                               "SHA256SUMS.txt": gate.sha(self.mapping) + "  " + gate.MAP_NAME + "\n"
                               + gate.sha(self.java) + "  " + gate.NAMES["java"] + "\n"})
        self.stage("models", self.models)
        self.geyser_entries["AUDIT/provenance.json"] = json.dumps({
            "input_java_sha256": gate.sha(self.java),
            "input_models_yaml_sha256": gate.sha(self.mapping),
            "input_models_zip_sha256": gate.sha(self.models)})
        self.stage("geyser", archive(self.geyser_entries))

    def test_sword_inherits_most_recent_overlay(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/netherite_sword.json"
        node = json.loads(entries[path])
        for row in node["model"]["entries"]:
            row["model"]["model"] += "_overlay"
        entries["sfl_26_1_plus/" + path] = json.dumps(node)
        self.restage_java(entries)
        with zipfile.ZipFile(io.BytesIO(self.java)) as zipped:
            # Verify the effective inherited selector is actually inspected
            # for the third layer, not the root a second time.
            from unittest.mock import patch
            with patch.object(gate, "model_routes", wraps=gate.model_routes) as routes:
                gate.verify_sword_layers(zipped, set(zipped.namelist()))
                root_nodes = [call.args[0] for call in routes.call_args_list
                              if isinstance(call.args[0], dict) and "model" in call.args[0]
                              and isinstance(call.args[0]["model"], dict)
                              and call.args[0]["model"].get("type") == "minecraft:range_dispatch"]
                self.assertEqual(3, root_nodes.count(json.loads(entries[path])))
                self.assertEqual(6, root_nodes.count(node))
        self.verify()

    def test_sword_modern_overlay_collision_rejected(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/netherite_sword.json"
        node = json.loads(entries[path])
        for row in node["model"]["entries"]:
            if row["threshold"] == 2201900:
                row["model"]["model"] = "test:infinity"
        entries["sfl_26_2_plus/" + path] = json.dumps(node)
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "not correctly separated: sfl_26_2_plus/"):
            self.verify()

    def test_sword_modern_overlay_alias_missing_rejected(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/netherite_sword.json"
        node = json.loads(entries[path])
        node["model"]["entries"] = [row for row in node["model"]["entries"]
                                    if row["threshold"] != 2305143]
        entries["sfl_26_2_plus/" + path] = json.dumps(node)
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "Missing or ambiguous sword model route: sfl_26_2_plus/"):
            self.verify()

    def test_sword_modern_overlay_valid(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/netherite_sword.json"
        entries["sfl_26_2_plus/" + path] = entries[path]
        self.restage_java(entries)
        self.verify()

    def test_bed_renderer_regression_refused_even_with_updated_pins(self):
        entries = dict(self.java_entries)
        entries["sfl_26_2_plus/assets/minecraft/items/red_bed.json"] = entries[
            "sfl_26_1_plus/assets/minecraft/items/red_bed.json"]
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "removed renderer"):
            self.verify()

    def test_missing_bed_overlay_refused_even_with_updated_pins(self):
        entries = dict(self.java_entries)
        del entries["sfl_26_2_plus/assets/minecraft/items/red_bed.json"]
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "Missing HotbarPets asset"):
            self.verify()

    def test_pet_guard_refused_even_with_updated_pins(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/breeze_spawn_egg.json"
        node = json.loads(entries[path])
        node["model"]["entries"].pop()
        entries[path] = json.dumps(node)
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "vanilla fallback guard"):
            self.verify()

    def test_missing_pet_texture_refused_even_with_updated_pins(self):
        entries = dict(self.java_entries)
        del entries["assets/hotbarpets/textures/item/legacy_additions/hotbar_pet_nautilus.png"]
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "pet artwork"):
            self.verify()

    def test_missing_bedrock_pet_texture_refused_even_with_updated_pins(self):
        entries = dict(self.mcpack_entries)
        del entries["textures/items/hotbar_pet_bed.png"]
        raw = archive(entries)
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing Bedrock pet artwork"):
            self.verify()

    def test_infernal_guard_rejected_even_with_updated_pins(self):
        entries = dict(self.java_entries)
        path = "assets/minecraft/items/firework_star.json"
        node = json.loads(entries[path])
        node["model"]["fallback"]["entries"] = [
            row for row in node["model"]["fallback"]["entries"] if row["threshold"] != 2310505]
        entries[path] = json.dumps(node)
        self.restage_java(entries)
        with self.assertRaisesRegex(ValueError, "InfernalExpansion model route or guard"):
            self.verify()

    def test_infernal_bedrock_missing_artwork_rejected(self):
        entries = dict(self.mcpack_entries)
        del entries["textures/items/sfl_legacy/emerald_2310502.png"]
        raw = archive(entries)
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing InfernalExpansion Bedrock artwork"):
            self.verify()

    def test_atlas_key_without_texture_file_rejected_even_with_updated_pins(self):
        entries = dict(self.mcpack_entries)
        del entries["textures/items/sup.png"]
        raw = archive(entries)
        self.geyser_entries[self.mcpack_path] = raw
        self.manifest["slimefun_mcpack"]["sha256"] = gate.sha(raw)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Missing Bedrock texture file"):
            self.verify()

    def test_qualified_synthetic_layout_requires_exact_five_files_and_embedded_map(self):
        self.manifest["status"] = "VERIFIED"
        self.manifest["review_evidence"] = dict.fromkeys(gate.REVIEW, "synthetic control only")
        self.manifest["official_source"] = {"repository": gate.metadata.REPOSITORY,
                                            "release_tag": "v4.0.4", "release_id": 17,
                                            "source_commit": "a" * 40,
                                            "asset_ids": {"java": 11, "models": 12, "geyser": 13, "hosted_alias": 14}}
        with self.assertRaisesRegex(ValueError, "Unresolved companion metadata"):
            self.verify(self.root)
        self.mapping = ("# Java pack SHA-256: " + gate.sha(self.java) + "\n").encode() + self.mapping
        self.models = archive({gate.MAP_NAME: self.mapping, "README.txt": "synthetic",
                               "SHA256SUMS.txt": gate.sha(self.mapping) + "  " + gate.MAP_NAME + "\n"
                               + gate.sha(self.java) + "  " + gate.NAMES["java"] + "\n"})
        self.stage("models", self.models)
        self.manifest["model_map_sha256"] = gate.sha(self.mapping)
        provenance = json.loads(self.geyser_entries["AUDIT/provenance.json"])
        provenance.update(input_models_yaml_sha256=gate.sha(self.mapping),
                          input_models_zip_sha256=gate.sha(self.models),
                          slimefun_mcpack_sha256=self.manifest["slimefun_mcpack"]["sha256"],
                          legacy_pack_version=[1, 0, 9])
        self.geyser_entries["AUDIT/provenance.json"] = json.dumps(provenance)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "Geyser provenance coverage counts missing"):
            self.verify(self.root)
        provenance["counts"] = {"assigned_slimefun_ids": 15, "assigned_slimefun_ids_with_mapped_number": 13,
                                "total_slimefun_mappings": 15, "atlas_entries": 14}
        self.geyser_entries["AUDIT/provenance.json"] = json.dumps(provenance)
        self.stage("geyser", archive(self.geyser_entries))
        with self.assertRaisesRegex(ValueError, "coverage differs: assigned_slimefun_ids_with_mapped_number"):
            self.verify(self.root)
        provenance["counts"]["assigned_slimefun_ids_with_mapped_number"] = 14
        self.geyser_entries["AUDIT/provenance.json"] = json.dumps(provenance)
        self.stage("geyser", archive(self.geyser_entries))
        self.assertEqual([], self.verify()["unresolved_companion_metadata"])
        with self.assertRaisesRegex(ValueError, "Unresolved operator directions"):
            self.verify(self.root)
        if __package__:
            from .test_verify_v84_operator_guide import GUIDE
        else:
            from test_verify_v84_operator_guide import GUIDE
        with zipfile.ZipFile(io.BytesIO(self.models)) as current:
            entries = {name: current.read(name) for name in current.namelist()}
        entries["README.txt"] = GUIDE
        self.models = archive(entries)
        self.stage("models", self.models)
        provenance["input_models_zip_sha256"] = gate.sha(self.models)
        self.geyser_entries["AUDIT/provenance.json"] = json.dumps(provenance)
        self.stage("geyser", archive(self.geyser_entries))
        self.assertEqual([], self.verify()["unresolved_operator_directions"])
        self.assertIsNone(self.verify()["reviewed_geyser_members"])
        with self.assertRaisesRegex(ValueError, "Missing or invalid Geyser member review"):
            self.verify(self.root)
        review = gate.member_review.inventory(self.paths["geyser"].read_bytes(), self.mcpack_path)
        for row in review["members"].values():
            row.update(decision="approved-for-general-distribution", evidence="https://example.invalid/test")
        self.manifest["geyser_member_review"] = review
        core = self.root / "Slimefun-Legacy4.1.84.jar"
        bundle = self.root / "SF_Addons_1.21.11-26.3.zip"
        core.write_bytes(archive({gate.MAP_NAME: self.mapping}))
        bundle.write_bytes(archive({"fixture.jar": b"synthetic"}))
        # This intentionally tiny synthetic map cannot pass the actual IE2 roster gate.
        with self.assertRaisesRegex(ValueError, "IE2 canonical ID roster changed"):
            self.verify(self.root)
        from unittest.mock import patch
        artwork = {"count": 458, "sha256": "a" * 64}
        with patch.object(gate.ie2_routes, "verify_current_pairs", return_value=458) as ie2, patch.object(
                gate.ie2_routes, "canonical_ids", return_value={2302210: "IE_INFINITY_SWORD"}), patch.object(
                gate.ie2_art, "verify", return_value=artwork) as art, patch.object(
                gate.armor, "verify", return_value=[{}] * 127) as armor:
            result = self.verify(self.root)
            self.assertEqual(458, result["ie2_exact_pairs_per_layer"])
            self.assertEqual(artwork, result["ie2_inventory_art_review"])
            self.assertEqual(127, result["armor_inventory_routes_checked"])
            self.assertEqual(3, result["reviewed_geyser_members"])
            ie2.assert_called_once()
            art.assert_called_once()
            armor.assert_called_once()
            art.side_effect = ValueError("IE2 inventory artwork differs")
            with self.assertRaisesRegex(ValueError, "IE2 inventory artwork differs"):
                self.verify(self.root)
            art.side_effect = None
            armor.side_effect = ValueError("Armor inventory artwork differs")
            with self.assertRaisesRegex(ValueError, "Armor inventory artwork differs"):
                self.verify(self.root)
        source = self.manifest.pop("official_source")
        with self.assertRaisesRegex(ValueError, "Missing exact official"):
            self.verify(self.root)
        self.manifest["official_source"] = source
        core.write_bytes(archive({gate.MAP_NAME: b"wrong"}))
        with self.assertRaisesRegex(ValueError, "Final JAR embedded map mismatch"):
            self.verify(self.root)
        core.write_bytes(archive({gate.MAP_NAME: self.mapping}))
        (self.root / "extra.zip").write_bytes(b"unapproved")
        with self.assertRaisesRegex(ValueError, "five-asset release layout"):
            self.verify(self.root)


if __name__ == "__main__":
    unittest.main()
