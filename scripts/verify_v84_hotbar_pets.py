"""Static release checks for the four reviewed v84 HotbarPets model routes."""
import json

PETS = {
    "HOTBAR_PET_BED": ("red_bed", 2310100),
    "HOTBAR_PET_COPPER_GOLEM": ("copper_golem_spawn_egg", 2310162),
    "HOTBAR_PET_BREEZE": ("breeze_spawn_egg", 2310164),
    "HOTBAR_PET_NAUTILUS": ("nautilus_spawn_egg", 2310166),
}
LAYERS = ("", "sfl_26_1_plus/", "sfl_26_2_plus/")
PNG = b"\x89PNG\r\n\x1a\n"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read_json(archive, name):
    require(name in archive.namelist(), "Missing HotbarPets asset: " + name)
    return json.loads(archive.read(name))


def walk(value):
    if isinstance(value, dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk(child)


def verify_java(models, archive):
    names = set(archive.namelist())
    meta = read_json(archive, "pack.mcmeta")
    overlays = meta.get("overlays", {}).get("entries", [])
    for directory, minimum in (("sfl_26_1_plus", 84), ("sfl_26_2_plus", 88)):
        matches = [row for row in overlays if row.get("directory") == directory]
        require(len(matches) == 1 and matches[0].get("min_format") == minimum
                and type(matches[0].get("max_format")) is int and matches[0]["max_format"] >= 88,
                "Missing or wrong HotbarPets version overlay: " + directory)
    require(overlays.index(next(row for row in overlays if row.get("directory") == "sfl_26_2_plus"))
            > overlays.index(next(row for row in overlays if row.get("directory") == "sfl_26_1_plus")),
            "Modern bed overlay must override the 26.1 overlay")
    for item_id, (carrier, number) in PETS.items():
        require(models.get(item_id) == number and sum(v == number for v in models.values()) == 1,
                "Wrong or duplicate HotbarPets mapping: " + item_id)
        resource = "item/legacy_additions/" + item_id.lower()
        model = "hotbarpets:" + resource
        for index, layer in enumerate(LAYERS):
            # Later overlays may inherit unchanged egg selectors. Red bed must
            # have an explicit selector in all three supported renderer layers.
            selector = "assets/minecraft/items/" + carrier + ".json"
            if index == 2 and carrier != "red_bed" and layer + selector not in names:
                layer = LAYERS[1]
            node = read_json(archive, layer + selector)["model"]
            require(node.get("type") == "minecraft:range_dispatch"
                    and node.get("property") == "minecraft:custom_model_data"
                    and node.get("index", 0) == 0 and node.get("scale", 1) == 1,
                    "Wrong HotbarPets selector: " + layer + carrier)
            entries = node.get("entries", [])
            routes = [row.get("model") for row in entries if row.get("threshold") == number]
            guards = [row.get("model") for row in entries if row.get("threshold") == number + 1]
            fallback = node.get("fallback")
            require(routes == [{"type": "minecraft:model", "model": model}]
                    and isinstance(fallback, dict) and guards == [fallback],
                    "Missing pet route or vanilla fallback guard: " + layer + carrier)
            if carrier == "red_bed":
                if index == 0:
                    require(fallback.get("type") == "minecraft:special"
                            and fallback.get("model", {}).get("type") == "minecraft:bed",
                            "Legacy bed fallback differs")
                elif index == 1:
                    parts = [row.get("part") for row in walk(fallback) if row.get("type") == "minecraft:bed"]
                    require(fallback.get("type") == "minecraft:composite"
                            and len(parts) == 2 and "foot" in parts and "head" in parts,
                            "26.1 bed fallback differs")
                else:
                    parts = fallback.get("models", [])
                    require(fallback.get("type") == "minecraft:composite"
                            and not any(row.get("type") == "minecraft:bed" for row in walk(node))
                            and len(parts) == 2
                            and all(row.get("type") == "minecraft:model" for row in parts)
                            and sorted(str(row.get("model")) for row in parts)
                            == ["minecraft:block/red_bed_foot", "minecraft:block/red_bed_head"],
                            "26.2+ bed selector uses the removed renderer or wrong composite")
            model_path = "assets/hotbarpets/models/" + resource + ".json"
            texture_path = "assets/hotbarpets/textures/" + resource + ".png"
            resolved_model = next((prefix + model_path for prefix in reversed(LAYERS[:index + 1])
                                   if prefix + model_path in names), model_path)
            resolved_texture = next((prefix + texture_path for prefix in reversed(LAYERS[:index + 1])
                                     if prefix + texture_path in names), texture_path)
            definition = read_json(archive, resolved_model)
            require(definition.get("parent") == "minecraft:item/generated"
                    and definition.get("textures", {}).get("layer0") == model
                    and resolved_texture in names and archive.read(resolved_texture).startswith(PNG),
                    "Missing or wrong pet artwork: " + item_id)


def verify_bedrock(pairs, atlas, archive):
    names = set(archive.namelist())
    icons = set()
    for item_id, (carrier, number) in PETS.items():
        icon = pairs.get(("minecraft:" + carrier, number))
        require(isinstance(icon, str) and icon not in icons and icon in atlas,
                "Missing or duplicate Bedrock pet icon: " + item_id)
        icons.add(icon)
        target = atlas[icon].get("textures")
        require(isinstance(target, str) and target.startswith("textures/items/")
                and ".." not in target.split("/") and "\\" not in target,
                "Invalid Bedrock pet texture: " + item_id)
        path = target if target.endswith(".png") else target + ".png"
        require(path in names and archive.read(path).startswith(PNG),
                "Missing Bedrock pet artwork: " + item_id)
