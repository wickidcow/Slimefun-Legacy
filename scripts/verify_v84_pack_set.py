#!/usr/bin/env python3
"""Read-only exact-byte validation of the separate v84 resource-pack candidates.

A staging PASS is structural evidence only. It cannot approve publication,
client rendering, distribution rights or Geyser admission.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import zipfile

if __package__:
    from . import verify_v84_hotbar_pets as hotbar
    from . import verify_v84_infernal_expansion as infernal
    from . import verify_v84_geyser_pack_identity as identity
    from . import verify_v84_ie2_routes as ie2_routes
    from . import verify_v84_ie2_art as ie2_art
    from .verify_v84_archive_paths import verify_archive_paths
    from .verify_v84_mapping_collisions import verify_mapping_collisions
    from . import verify_v84_companion_metadata as metadata
    from . import verify_v84_geyser_coverage as coverage_gate
    from . import verify_v84_geyser_member_review as member_review
    from . import verify_v84_supreme_armor as armor
    from .verify_v84_operator_guide import operator_guide_problems
    from .verify_v84_model_gui_light import verify_model_gui_light
else:
    import verify_v84_hotbar_pets as hotbar
    import verify_v84_infernal_expansion as infernal
    import verify_v84_geyser_pack_identity as identity
    import verify_v84_ie2_routes as ie2_routes
    import verify_v84_ie2_art as ie2_art
    from verify_v84_archive_paths import verify_archive_paths
    from verify_v84_mapping_collisions import verify_mapping_collisions
    import verify_v84_companion_metadata as metadata
    import verify_v84_geyser_coverage as coverage_gate
    import verify_v84_geyser_member_review as member_review
    import verify_v84_supreme_armor as armor
    from verify_v84_operator_guide import operator_guide_problems
    from verify_v84_model_gui_light import verify_model_gui_light

NAMES = {"java": "SlimefunLegacyRPv2.zip", "models": "SlimefunRP-item-models-yml.zip",
         "geyser": "SlimefunLegacyRP_Geyser.zip"}
LEGACY_GEYSER = "e11e5f8e6ede75a17421039e50178e83e11e9cf7f020e99596cfc078801b8c58"
MAP_NAME = "item-models.yml"
SWORDS = {"IE_INFINITY_SWORD": 2302210, "SUPREME_SWORD_SUPREME": 2201900}
HISTORICAL = 2305143
REVIEW = {"java_client", "geyser_runtime", "bedrock_client", "distribution_rights", "official_source"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            require(key not in result, "Duplicate JSON key: " + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def read_archive(archive, *, portable=True):
    if portable:
        verify_archive_paths(archive)
    names = archive.namelist()
    require(len(names) == len(set(names)), "Duplicate ZIP member")
    for name in names:
        path = PurePosixPath(name)
        require(name and not path.is_absolute() and ".." not in path.parts
                and "\\" not in name, "Unsafe ZIP member: " + name)
    require(archive.testzip() is None, "ZIP CRC failure")
    return set(names)


def check_file(path, pin):
    require(path.is_file() and not path.is_symlink(), "Missing ordinary archive: " + str(path))
    raw = path.read_bytes()
    require(type(pin["size"]) is int and len(raw) == pin["size"]
            and sha(raw) == pin["sha256"], "Exact asset mismatch: " + path.name)
    return raw


def parse_map(raw):
    result = {}
    for line in raw.decode("utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        row = re.fullmatch(r"([^:#]+):\s*(\d+)\s*", line)
        require(row is not None, "Unrecognized numeric model row: " + line)
        name, value = row.groups()
        require(name not in result and int(value) > 0, "Invalid or duplicate model: " + name)
        result[name] = int(value)
    return result


def model_routes(value, target):
    if isinstance(value, dict):
        if (str(value.get("type", "")).removeprefix("minecraft:") == "range_dispatch"
                and str(value.get("property", "")).removeprefix("minecraft:") == "custom_model_data"
                and value.get("index", 0) == 0 and value.get("scale", 1) == 1):
            for entry in value.get("entries", []):
                if entry.get("threshold") == target:
                    yield entry.get("model")
        for child in value.values():
            yield from model_routes(child, target)
    elif isinstance(value, list):
        for child in value:
            yield from model_routes(child, target)


def verify_sword_layers(archive, names):
    carrier = "assets/minecraft/items/netherite_sword.json"
    chosen = carrier
    for layer in hotbar.LAYERS:
        # Later overlays inherit the most recent applicable selector, not
        # necessarily the root selector. Validate each effective version.
        if layer + carrier in names:
            chosen = layer + carrier
        require(chosen in names, "Missing sword selector: " + chosen)
        node = unique_json(archive.read(chosen))
        routes = {number: list(model_routes(node, number)) for number in (*SWORDS.values(), HISTORICAL)}
        require(all(len(rows) == 1 and isinstance(rows[0], dict) for rows in routes.values()),
                "Missing or ambiguous sword model route: " + chosen)
        require(routes[2302210] == routes[HISTORICAL] and routes[2302210] != routes[2201900],
                "Java sword routes are not correctly separated: " + chosen)


def verify_atlas_files(atlas, names):
    """Validate actual texture targets, not merely the existence of icon keys."""
    require(isinstance(atlas, dict), "Invalid Bedrock item atlas")
    for icon, entry in atlas.items():
        require(isinstance(entry, dict), "Invalid Bedrock atlas entry: " + icon)
        textures = entry.get("textures")
        targets = [textures] if isinstance(textures, str) else textures
        require(isinstance(targets, list) and bool(targets), "Missing Bedrock texture target: " + icon)
        for target in targets:
            require(isinstance(target, str) and target.startswith("textures/")
                    and "\\" not in target and ".." not in PurePosixPath(target).parts,
                    "Invalid Bedrock texture target: " + icon)
            extensions = (".png", ".tga", ".jpg", ".jpeg")
            candidates = (target,) if target.endswith(extensions) else tuple(target + ext for ext in extensions)
            require(any(candidate in names for candidate in candidates),
                    "Missing Bedrock texture file: " + target)


# The pack generation and its immutable provenance remain v84. Only reviewed
# core versions with the same exact embedded map can use these assets.
REVIEWED_CORE_VERSIONS = ("4.1.84", "4.1.85", "4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91")


def core_name(version):
    require(version in REVIEWED_CORE_VERSIONS, "Unreviewed core version for the v84 pack set")
    return f"Slimefun-Legacy{version}.jar"


def bundle_name(version):
    require(version in REVIEWED_CORE_VERSIONS, "Unreviewed core version for the addon bundle")
    if version in ("4.1.85", "4.1.86", "4.1.87", "4.1.88", "4.1.89", "4.1.90", "4.1.91"):
        return "SFLAddons_1.21.11-26.4.1.zip"
    return "SF_Addons_1.21.11-26.3.zip"


def verify(manifest, source, paths, release_dir=None, *, core_version="4.1.84"):
    require(manifest.get("schema") == 1 and manifest.get("release") == "4.1.84",
            "Wrong pack-set schema or release")
    pins = manifest["assets"]
    require(set(pins) == set(NAMES) and all(pins[k]["name"] == v for k, v in NAMES.items()),
            "Unexpected pack-set filenames")
    require(pins["geyser"]["sha256"] != LEGACY_GEYSER, "Historical Geyser carry is not a v84 pack")
    raws = {key: check_file(paths[key], pins[key]) for key in NAMES}
    with zipfile.ZipFile(io.BytesIO(raws["models"])) as archive:
        require(read_archive(archive) == {MAP_NAME, "README.txt", "SHA256SUMS.txt"}, "Unexpected model ZIP layout")
        guide_issues = operator_guide_problems(archive.read("README.txt"))
        mapping = archive.read(MAP_NAME)
        require(mapping == source and sha(mapping) == manifest["model_map_sha256"], "Core/model ZIP mismatch")
        checks = archive.read("SHA256SUMS.txt").decode().splitlines()
        require(len(checks) == 2 and set(checks) == {
            sha(mapping) + "  " + MAP_NAME, sha(raws["java"]) + "  " + NAMES["java"]},
            "Model ZIP checksum manifest mismatch")
    models = parse_map(mapping)
    require(len(models) == manifest["mapping_count"] and all(models.get(k) == v for k, v in SWORDS.items()),
            "Numeric roster or sword mapping differs")
    with zipfile.ZipFile(io.BytesIO(raws["java"])) as archive:
        names = read_archive(archive)
        require({"pack.mcmeta", "pack.png"} <= names, "Incomplete Java pack")
        for layer in ("", "sfl_26_1_plus/"):
            require(layer + "assets/minecraft/items/player_head.json" in names, "Missing head compatibility layer")
        gui_light_models = verify_model_gui_light(archive)
        verify_sword_layers(archive, names)
        hotbar.verify_java(models, archive)
        infernal.verify_java(models, archive)
    ie2_art_review = None
    primary_raw = None
    # Validate the final review against actual staging files before stable
    # release IDs exist. This never authorizes the publication path below.
    evidence = manifest.get("review_evidence")
    check_review = (release_dir is not None or pins["geyser"]["sha256"] == metadata.FINAL_GEYSER
                    or (isinstance(evidence, dict) and metadata.BEDROCK_DEFERRAL in evidence.values()))
    with zipfile.ZipFile(io.BytesIO(raws["geyser"])) as archive:
        names = read_archive(archive)
        provenance = unique_json(archive.read("AUDIT/provenance.json"))
        if check_review:
            armor_path = "AUDIT/ARMOR-ICON-VERIFICATION.json"
            receipt_path = "AUDIT/FINALIZATION-EVIDENCE.json"
            armor_audit = unique_json(archive.read(armor_path)) if armor_path in names else {}
            receipt = unique_json(archive.read(receipt_path)) if receipt_path in names else {}
        for field, expected in (("input_java_sha256", sha(raws["java"])),
                                ("input_models_yaml_sha256", sha(mapping)),
                                ("input_models_zip_sha256", sha(raws["models"]))):
            require(provenance.get(field) == expected, "Geyser provenance mismatch: " + field)
        pairs, identifiers = {}, set()
        for name in sorted(names):
            if (not name.startswith("Geyser-Spigot/custom_mappings/") or not name.endswith(".json")
                    or name.endswith("/albion_valhallammo_mappings.json")):
                continue
            for carrier, rows in unique_json(archive.read(name)).get("items", {}).items():
                for row in rows:
                    key = (carrier, row["custom_model_data"])
                    identifier = row["bedrock_identifier"]
                    require(key not in pairs and identifier not in identifiers, "Duplicate Slimefun mapping or identifier")
                    pairs[key] = row["bedrock_options"]["icon"]
                    identifiers.add(identifier)
        require(len(pairs) == manifest["geyser_mapping_count"], "Unexpected Slimefun Bedrock mapping count")
        mapping_identities = verify_mapping_collisions(archive)
        require(mapping_identities["legacy_pairs"] == len(pairs), "Legacy mapping census differs")
        carrier = "minecraft:netherite_sword"
        require(pairs[(carrier, 2302210)] == pairs[(carrier, HISTORICAL)]
                and pairs[(carrier, 2302210)] != pairs[(carrier, 2201900)], "Bedrock sword icon mismatch")
        mcpack = manifest["slimefun_mcpack"]
        for name in sorted(n for n in names if n.lower().endswith(".mcpack")
                           or (n.startswith(identity.PACK_DIR) and n.lower().endswith(".zip"))):
            raw = archive.read(name)
            with zipfile.ZipFile(io.BytesIO(raw)) as nested:
                nested_names = read_archive(nested)
                if name == mcpack["path"]:
                    require(sha(raw) == mcpack["sha256"], "Slimefun mcpack digest mismatch")
                    primary_raw = raw
                    atlas = unique_json(nested.read("textures/item_texture.json"))["texture_data"]
                    require(set(pairs.values()) <= set(atlas), "Missing Bedrock atlas icon")
                    hotbar.verify_bedrock(pairs, atlas, nested)
                    infernal.verify_bedrock(pairs, atlas, nested)
                    verify_atlas_files(atlas, nested_names)
        require(primary_raw is not None, "Missing Slimefun mcpack")
        pack_identities = identity.verify_pack_identities(archive, mcpack["path"])
    companion_issues = metadata.companion_problems(mapping, sha(raws["java"]), provenance,
                                                   mcpack["sha256"], pack_identities[mcpack["path"]]["version"])
    coverage = coverage_gate.measure(models, pairs, len(atlas))
    if release_dir is not None or len(models) == 2596:
        companion_issues.extend(coverage_gate.problems(provenance, coverage))
    ie2_pair_count = None
    armor_routes_checked = None
    reviewed_geyser_members = None
    bedrock_client_review = None
    if release_dir is not None:
        metadata.approved_source(manifest, NAMES, REVIEW, LEGACY_GEYSER)
    elif check_review:
        metadata.reviewed_pins(manifest, NAMES, REVIEW, LEGACY_GEYSER)
    if check_review:
        require(not companion_issues, "Unresolved companion metadata: " + "; ".join(companion_issues))
        require(not guide_issues, "Unresolved operator directions: " + "; ".join(guide_issues))
        inventory = member_review.inventory(raws["geyser"], mcpack["path"])
        reviewed_geyser_members = member_review.verify_review(inventory, manifest.get("geyser_member_review"))
        bedrock_client_review = metadata.bedrock_review(
            manifest, inventory["members"], provenance, armor_audit, receipt)
    if release_dir is not None:
        core = core_name(core_version)
        bundle = bundle_name(core_version)
        expected = set(NAMES.values()) | {core, bundle}
        require({p.name for p in release_dir.iterdir()} == expected, "Unexpected five-asset release layout")
        for key, name in NAMES.items():
            require(check_file(release_dir / name, pins[key]) == raws[key], "Release pack differs from validated bytes")
        for name in (core, bundle):
            path = release_dir / name
            require(path.is_file() and not path.is_symlink(), "Missing ordinary release archive")
            with zipfile.ZipFile(path) as archive:
                read_archive(archive, portable=False)
                if name == core:
                    require(archive.read(MAP_NAME) == mapping, "Final JAR embedded map mismatch")
    # Full staging candidates must qualify every exact IE2 carrier before
    # client testing, not only after final publication inputs are assembled.
    # Small synthetic fixtures remain explicitly unqualified (None).
    if release_dir is not None or len(models) == 2596:
        with zipfile.ZipFile(io.BytesIO(raws["java"])) as archive:
            ie2_pair_count = ie2_routes.verify_current_pairs(archive, models, pairs)
        # Keep the inventory-art pin downstream of the route, metadata and
        # release-layout checks. Both checks are required for real candidates;
        # this uses the exact nested bytes already verified above.
        with zipfile.ZipFile(io.BytesIO(primary_raw)) as nested:
            ie2_art_review = ie2_art.verify(ie2_routes.canonical_ids(models), pairs, atlas, nested)
        # Armor definitions may sit behind Java trim selectors. Require the
        # source-confirmed carrier routes and their exact inventory artwork,
        # including the Supreme and core chestpieces missing from 1.0.10.
        with zipfile.ZipFile(io.BytesIO(raws["java"])) as java_archive, \
                zipfile.ZipFile(io.BytesIO(raws["geyser"])) as geyser_archive, \
                zipfile.ZipFile(io.BytesIO(primary_raw)) as nested:
            armor_routes_checked = len(armor.verify(java_archive, models, geyser_archive, nested))
    return {"model_ids": len(models), "slimefun_geyser_mappings": len(pairs),
            "gui_light_models_checked": gui_light_models,
            "bedrock_pack_identities": pack_identities,
            "bedrock_mapping_identities": mapping_identities,
            "ie2_exact_pairs_per_layer": ie2_pair_count,
            "ie2_inventory_art_review": ie2_art_review,
            "armor_inventory_routes_checked": armor_routes_checked,
            "bedrock_numeric_coverage": coverage,
            "reviewed_geyser_members": reviewed_geyser_members,
            "bedrock_client_review": bedrock_client_review,
            "unresolved_companion_metadata": companion_issues,
            "unresolved_operator_directions": guide_issues,
            "asset_sha256": {key: sha(raw) for key, raw in raws.items()},
            "scope": "static pack synchronization only; not client qualification"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("manifest", "source-map", "java", "models", "geyser"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--release-dir", type=Path)
    parser.add_argument("--core-version", choices=REVIEWED_CORE_VERSIONS, default="4.1.84")
    args = parser.parse_args()
    result = verify(unique_json(args.manifest.read_bytes()), args.source_map.read_bytes(),
                    {key: getattr(args, key) for key in NAMES}, args.release_dir, core_version=args.core_version)
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
