#!/usr/bin/env python3
"""Require the exact coordinated v84 model-map and pack, not an earlier partial pack."""
from __future__ import annotations

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

if __package__:
    from .verify_v84_ie2_targets import unique_json
else:
    from verify_v84_ie2_targets import unique_json

TARGET = "4.1.84"
ALIASES = "item-model-refresh-aliases.properties"
HEADS = {
    "IE_ADVANCED_GEO_MINER": (2305114, 2302006),
    "IE_ADVANCED_NETHER_STAR_REACTOR": (2305117, 2302008),
    "IE_INFINITY_CAPACITOR": (2305107, 2302046),
    "IE_VOID_CAPACITOR": (2305106, 2302198),
}
REQUIREMENTS = {"head_rendering", "ie2_models", "missing_datacards",
                "four_missing_heads", "client_rendering"}
BASELINE = "794f4d325ad09f2a6984e2cb3830edeba4994022e582992e4d1de1014aaa79b7"
LAYERS = ("", "sfl_26_1_plus/", "sfl_26_2_plus/")
ID = re.compile(r"[A-Z0-9_]+")
RESOURCE = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def read_models(raw):
    result = {}
    for line in raw.decode("utf-8").splitlines():
        match = re.fullmatch(r"([A-Z0-9_]+):\s*(\d+)\s*(?:#.*)?", line)
        if match:
            name, value = match.groups()
            require(name not in result, "Duplicate numeric mapping: " + name)
            result[name] = int(value)
    return result


def qualified_requirements(lock):
    require(lock.get("schema") == 1 and lock.get("release") == TARGET,
            "Wrong v84 texture acceptance schema")
    require(lock.get("status") == "VERIFIED" and lock.get("requirements") ==
            dict.fromkeys(REQUIREMENTS, "VERIFIED"),
            "v84 texture bundle incomplete: head fixes, IE2, all missing datacards, four heads and client review are mandatory")
    evidence = lock.get("review_evidence")
    require(isinstance(evidence, dict) and set(evidence) == REQUIREMENTS
            and all(isinstance(x, str) and x.strip() for x in evidence.values()),
            "Missing explicit review evidence for a texture workstream")
    for key in ("approved_pack_sha256", "approved_model_map_sha256"):
        require(re.fullmatch(r"[0-9a-f]{64}", str(lock.get(key))) is not None,
                "Missing approved exact digest: " + key)
    return roster(lock)


def roster(lock):
    original = lock["initial_ie2_mappings"]
    require(len(original) == 106 and set(original.values()) == set(range(2302000, 2302211, 2)),
            "Initial IE2 mapping roster changed without a new reviewed contract")
    require(all(ID.fullmatch(k) and k.startswith("IE_") for k in original),
            "Invalid initial IE2 identity")
    cards = lock["ie2_reference"]["modern_datacard_ids"]
    require(len(cards) >= 67 and len(set(cards)) == len(cards)
            and all(ID.fullmatch(k) and k.startswith("IE_MOB_DATA_CARD_") for k in cards),
            "Missing modern mob datacard roster")
    heads = lock["missing_head_ids"]
    require(len(heads) == 4 and set(heads) == HEADS.keys(), "Identify all four missing heads explicitly")
    machines = lock["four_machine_head_ids"]
    require(len(machines) == 4 and set(machines) == set(heads)
            and all(original.get(k) == v[1] for k, v in HEADS.items()), "Missing machine-head correction")
    return original, cards, heads


def effective_path(names, layer, path):
    for prefix in reversed(LAYERS[:LAYERS.index(layer) + 1]):
        if prefix + path in names:
            return prefix + path
    raise ValueError("Missing pack resource: " + path)


def resolve_resource(names, layer, resource):
    require(RESOURCE.fullmatch(resource) and ".." not in resource.split(":")[1].split("/"),
            "Invalid expected model resource: " + resource)
    namespace, name = resource.split(":", 1)
    path = f"assets/{namespace}/models/{name}.json"
    return effective_path(names, layer, path)


def model_routes(node, model_data):
    """Inspect exact numeric CMD entries, not a nearest-threshold match."""
    if isinstance(node, list):
        for child in node:
            yield from model_routes(child, model_data)
    elif isinstance(node, dict):
        if (str(node.get("type", "")).removeprefix("minecraft:") == "range_dispatch"
                and str(node.get("property", "")).removeprefix("minecraft:") == "custom_model_data"
                and node.get("index", 0) == 0 and node.get("scale", 1) == 1):
            for entry in node.get("entries", []):
                if entry.get("threshold") == model_data:
                    yield entry.get("model")
        for value in node.values():
            yield from model_routes(value, model_data)


def model_refs(node):
    if isinstance(node, list):
        for value in node:
            yield from model_refs(value)
    elif isinstance(node, dict):
        for key, value in node.items():
            if key in ("model", "base") and isinstance(value, str) and RESOURCE.fullmatch(value):
                yield value
            elif isinstance(value, (dict, list)):
                yield from model_refs(value)


def verify_heads(archive, names, rows, aliases):
    """Check the four historical gaps, their exact replacements and the next-value resets."""
    effective = {}
    for layer in LAYERS:
        for path in names:
            if path.startswith(layer + "assets/"):
                effective[path[len(layer):]] = path
        selector = unique_json(archive.read(effective["assets/minecraft/items/player_head.json"]))["model"]
        fallback = selector.get("fallback", {})
        require(selector.get("type", "").removeprefix("minecraft:") == "range_dispatch"
                and selector.get("property", "").removeprefix("minecraft:") == "custom_model_data"
                and selector.get("index", 0) == 0 and selector.get("scale", 1) == 1
                and fallback.get("base") == "minecraft:item/template_skull"
                and fallback.get("type") == "minecraft:special"
                and fallback.get("model") == {"type": "minecraft:player_head"}, "Invalid player-head selector")
        entries = {}
        for entry in selector["entries"]:
            entries.setdefault(entry["threshold"], []).append(entry["model"])
        for name, (old, current) in HEADS.items():
            declaration = f"{name}={old},{current}"
            require([line for line in aliases if line.partition("=")[0].strip() == name] == [declaration],
                    "Incorrect Doctor alias for " + name)
            row = rows[name]
            slug = "item/sf_expansion/" + name.removeprefix("IE_").lower()
            target = "infinityexpansion2:" + slug
            require(row["carrier"] == "player_head" and row["base_model"] == row["overlay_model"] == target,
                    "Wrong machine-head binding for " + name)
            require(entries.get(current) == [{"type": "minecraft:model", "model": target}]
                    and entries.get(current + 1) == [fallback], "Wrong machine-head route or reset for " + name)
            model = "assets/infinityexpansion2/models/" + slug + ".json"
            texture = "assets/infinityexpansion2/textures/" + slug + ".png"
            require(model in effective and texture in effective, "Missing machine artwork for " + name)
            definition = unique_json(archive.read(effective[model]))
            require(definition.get("parent") in ("item/generated", "minecraft:item/generated")
                    and definition.get("textures", {}).get("layer0") == target
                    and sha(archive.read(effective[texture])) == row.get("texture_sha256"),
                    "Machine-head texture changed for " + name)
            if name == "IE_VOID_CAPACITOR":
                metadata = texture + ".mcmeta"
                require(metadata in effective and unique_json(archive.read(effective[metadata])) ==
                        {"animation": {"frametime": 3}}, "Missing Void Capacitor animation")


def verify(root, lock, pin, jar, pack):
    qualified_requirements(lock)
    require(pin.get("release_tag") != "v4.0.3" and pin.get("stability") == "stable"
            and pin.get("sha256") != BASELINE,
            "The prior v4.0.3 head-only pack cannot satisfy v84")
    raw = pack.read_bytes()
    require(len(raw) == pin["size"] and sha(raw) == pin["sha256"] == lock["approved_pack_sha256"],
            "Final staged pack differs from approved exact official pack")
    verify_routes(root, lock, jar, io.BytesIO(raw))
    print("v84 coordinated texture bundle verified: exact embedded map, official pack and required numeric routes")


def verify_routes(root, lock, jar, pack):
    """Static checks usable in staging. No source, rights or client approval is inferred."""
    original, cards, heads = roster(lock)
    source = (root / "src/main/resources/item-models.yml").read_bytes()
    aliases = (root / "src/main/resources" / ALIASES).read_bytes()
    with zipfile.ZipFile(jar) as archive:
        require(archive.namelist().count("item-models.yml") == 1,
                "Missing or duplicate bundled item-models.yml")
        embedded = archive.read("item-models.yml")
        require(archive.namelist().count(ALIASES) == 1 and archive.read(ALIASES) == aliases,
                "Bundled Doctor aliases differ from reviewed source bytes")
    require(embedded == source and (lock.get("approved_model_map_sha256") is None
                                    or sha(embedded) == lock["approved_model_map_sha256"]),
            "Core-embedded item-models.yml differs from reviewed source bytes")
    mappings = read_models(embedded)
    for name, value in original.items():
        require(mappings.get(name) == value, "Missing or changed IE2 mapping: " + name)
    for name in cards + heads:
        require(mappings.get(name, 0) > 0, "Missing nonzero mapping: " + name)
    require(len({mappings[name] for name in cards}) == len(cards), "Datacard model IDs must be distinct")
    required = set(original) | set(cards) | set(heads)
    rows = lock["verified_routes"]
    indexed = {row["id"]: row for row in rows}
    require(len(indexed) == len(rows) and required <= set(indexed),
            "Incomplete per-item pack route inventory")
    with zipfile.ZipFile(pack) as archive:
        names = set(archive.namelist())
        require(len(names) == len(archive.namelist()) and archive.testzip() is None,
                "Invalid pack archive")
        require("sfl_26_1_plus/assets/minecraft/items/player_head.json" in names
                and "assets/minecraft/items/player_head.json" in names,
                "Both head compatibility layers are mandatory")
        parsed = {}
        for name in sorted(required):
            row = indexed[name]
            carrier = row["carrier"]
            require(re.fullmatch(r"[a-z0-9_]+", carrier) is not None, "Invalid item carrier")
            require(row["model_data"] == mappings[name], "Pack/model map identity differs: " + name)
            for layer in LAYERS:
                field = "overlay_model" if layer else "base_model"
                path = f"assets/minecraft/items/{carrier}.json"
                chosen = effective_path(names, layer, path)
                if chosen not in parsed:
                    parsed[chosen] = unique_json(archive.read(chosen))
                refs = set()
                for route in model_routes(parsed[chosen], mappings[name]):
                    refs.update(model_refs(route))
                expected = row[field]
                require(expected in refs, "Missing exact CMD route: " + name + " " + chosen)
                model = resolve_resource(names, layer, expected)
                unique_json(archive.read(model))
        verify_heads(archive, names, indexed, aliases.decode("utf-8").splitlines())
    return len(required)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    for name in ("root", "lock", "pin", "jar", "pack"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    if args.version != TARGET:
        print("v84-specific texture gate not applicable")
        return
    verify(args.root, json.loads(args.lock.read_text()), json.loads(args.pin.read_text()),
           args.jar, args.pack)


if __name__ == "__main__":
    main()
