"""Static v84 checks for the reviewed eight InfernalExpansion item textures."""
import json

ROUTES = {
    "PIGLIN_TALISMAN": ("emerald", 2310500),
    "ENDER_PIGLIN_TALISMAN": ("emerald", 2310502),
    "ANCIENT_RUNE_THERMAL_WALK": ("firework_star", 2310504),
    "ANCIENT_RUNE_BED": ("firework_star", 2310506),
    "PORTABLE_NETHER_TELEPORTER": ("nether_star", 2310508),
    "PYROMANIAC_BLAZE_ROD": ("blaze_rod", 2310510),
    "FIREBALL_LAUNCHER": ("fire_charge", 2310512),
    "PIGLIN_ATTRACTOR": ("respawn_anchor", 2310514),
}
LAYERS = ("", "sfl_26_1_plus/", "sfl_26_2_plus/")
PNG = b"\x89PNG\r\n\x1a\n"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def kind(node, name):
    return isinstance(node, dict) and str(node.get("type", "")).removeprefix("minecraft:") == name


def effective_member(archive, names, path, layers):
    for layer in reversed(layers):
        if layer + path in names:
            return archive.read(layer + path)
    raise ValueError("Missing InfernalExpansion asset: " + path)


def verify_java(models, archive):
    names = set(archive.namelist())
    for item, (carrier, number) in ROUTES.items():
        require(models.get(item) == number and sum(v == number for v in models.values()) == 1,
                "Wrong or duplicate InfernalExpansion ID: " + item)
        resource = "item/legacy_additions/" + item.lower()
        target = "infernalexpansion:" + resource
        for index in range(len(LAYERS)):
            layers = LAYERS[:index + 1]
            selector = "assets/minecraft/items/" + carrier + ".json"
            node = json.loads(effective_member(archive, names, selector, layers))["model"]
            # A string-CMD select may preserve unrelated Pylon items. The
            # ordinary numeric path must be its fallback, not a string case.
            if kind(node, "select"):
                require(str(node.get("property", "")).removeprefix("minecraft:") == "custom_model_data"
                        and node.get("index", 0) == 0, "Wrong InfernalExpansion string selector")
                node = node.get("fallback")
            require(kind(node, "range_dispatch")
                    and str(node.get("property", "")).removeprefix("minecraft:") == "custom_model_data"
                    and node.get("index", 0) == 0 and node.get("scale", 1) == 1,
                    "Wrong InfernalExpansion numeric selector: " + item)
            entries = node.get("entries", [])
            routes = [row.get("model") for row in entries if row.get("threshold") == number]
            guards = [row.get("model") for row in entries if row.get("threshold") == number + 1]
            require(routes == [{"type": "minecraft:model", "model": target}]
                    and isinstance(node.get("fallback"), dict) and guards == [node["fallback"]],
                    "Missing InfernalExpansion model route or guard: " + item)
            definition = json.loads(effective_member(archive, names,
                "assets/infernalexpansion/models/" + resource + ".json", layers))
            texture = effective_member(archive, names,
                "assets/infernalexpansion/textures/" + resource + ".png", layers)
            require(definition.get("parent") == "minecraft:item/generated"
                    and definition.get("textures", {}).get("layer0") == target
                    and texture.startswith(PNG), "Wrong InfernalExpansion artwork: " + item)


def verify_bedrock(pairs, atlas, archive):
    names = set(archive.namelist())
    for item, (carrier, number) in ROUTES.items():
        icon = "sfl_legacy." + carrier + "_" + str(number)
        require(pairs.get(("minecraft:" + carrier, number)) == icon and icon in atlas,
                "Wrong InfernalExpansion Bedrock icon: " + item)
        texture = "textures/items/sfl_legacy/" + carrier + "_" + str(number)
        require(atlas[icon].get("textures") == texture and texture + ".png" in names
                and archive.read(texture + ".png").startswith(PNG),
                "Missing InfernalExpansion Bedrock artwork: " + item)
