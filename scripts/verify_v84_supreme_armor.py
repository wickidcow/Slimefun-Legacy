#!/usr/bin/env python3
"""Read-only checks for confirmed canonical v84 armor inventory icons.

This checks the model/texture chain, not worn armor, trim rendering, animation
or real-client acceptance. Geyser legacy CMD entries are minimum thresholds.
"""
from __future__ import annotations

import hashlib
import json
import struct
import zlib


def require(value, message):
    if not value:
        raise ValueError(message)


def digest(value):
    return hashlib.sha256(value).hexdigest()


SLOTS = (('helmet', 2201937), ('chestplate', 2201946),
         ('leggings', 2201955), ('boots', 2201964))
TIERS = ('titanium', 'aurum', 'adamantium', 'thornium', 'magic',
         'rare', 'epic', 'legendary', 'supreme')
MAPPING = 'Geyser-Spigot/custom_mappings/SlimefunLegacy-v84-Armor-Icons.json'
REGISTRATION_ROSTER_SHA256 = '1386bb5e4183664a09476ead4ec49432355326a5cbb202e55214acf34ca493fd'
PROTECTION = {
    'leather': {'helmet': 1, 'chestplate': 3, 'leggings': 2, 'boots': 1},
    'iron': {'helmet': 2, 'chestplate': 6, 'leggings': 5, 'boots': 2},
    'golden': {'helmet': 2, 'chestplate': 5, 'leggings': 3, 'boots': 1},
    'diamond': {'helmet': 3, 'chestplate': 8, 'leggings': 6, 'boots': 3},
    'netherite': {'helmet': 3, 'chestplate': 8, 'leggings': 6, 'boots': 3},
}
# Exact registrations, intersected with canonical Java art. These are not
# inferred from the many cross-carrier Java aliases. See the audit receipt.
ADDITIONAL_ROUTES = (
    ('RANDOM_HELMET', 2201401, 'minecraft:diamond_helmet', 'bump:item/armors/random_helmet', 'assets/bump/textures/item/armors/random_helmet.png'),
    ('GN_CHEFS_HAT', 2203016, 'minecraft:leather_helmet', 'gastronomicon:item/tools/gn_chefs_hat', 'assets/gastronomicon/textures/item/tools/gn_chefs_hat.png'),
    ('ARMOUR_BOOTS_DUMMY', 2301148, 'minecraft:leather_boots', 'slimetinker:item/armour_building_guide/armour_boots_dummy', 'assets/slimetinker/textures/item/armour_building_guide/armour_boots_dummy.png'),
    ('ARMOUR_CHESTPLATE_DUMMY', 2301146, 'minecraft:leather_chestplate', 'slimetinker:item/armour_building_guide/armour_chestplate_dummy', 'assets/slimetinker/textures/item/armour_building_guide/armour_chestplate_dummy.png'),
    ('ARMOUR_HELMET_DUMMY', 2301145, 'minecraft:leather_helmet', 'slimetinker:item/armour_building_guide/armour_helmet_dummy', 'assets/slimetinker/textures/item/armour_building_guide/armour_helmet_dummy.png'),
    ('ARMOUR_LEGGINGS_DUMMY', 2301147, 'minecraft:leather_leggings', 'slimetinker:item/armour_building_guide/armour_leggings_dummy', 'assets/slimetinker/textures/item/armour_building_guide/armour_leggings_dummy.png'),
    ('ALUMINUM_BOOTS', 2201201, 'minecraft:iron_boots', 'extra_gear:item/armor/aluminum/aluminum_boots', 'assets/extra_gear/textures/item/armor/aluminum/aluminum_boots.png'),
    ('ALUMINUM_CHESTPLATE', 2201202, 'minecraft:iron_chestplate', 'extra_gear:item/armor/aluminum/aluminum_chestplate', 'assets/extra_gear/textures/item/armor/aluminum/aluminum_chestplate.png'),
    ('ALUMINUM_HELMET', 2201203, 'minecraft:iron_helmet', 'extra_gear:item/armor/aluminum/aluminum_helmet', 'assets/extra_gear/textures/item/armor/aluminum/aluminum_helmet.png'),
    ('ALUMINUM_LEGGINGS', 2201204, 'minecraft:iron_leggings', 'extra_gear:item/armor/aluminum/aluminum_leggings', 'assets/extra_gear/textures/item/armor/aluminum/aluminum_leggings.png'),
    ('ARMORED_JETBOOTS', 2200269, 'minecraft:iron_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/armored_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/armored_jetboots.png'),
    ('ARMORED_JETPACK', 2200561, 'minecraft:iron_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/armored_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/armored_jetpack.png'),
    ('BEE_BOOTS', 2200554, 'minecraft:golden_boots', 'slimefun:item/slimefun/magical_armor/bee_armor/bee_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/bee_armor/bee_boots.png'),
    ('BEE_HELMET', 2200551, 'minecraft:golden_helmet', 'slimefun:item/slimefun/magical_armor/bee_armor/bee_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/bee_armor/bee_helmet.png'),
    ('BEE_LEGGINGS', 2200553, 'minecraft:golden_leggings', 'slimefun:item/slimefun/magical_armor/bee_armor/bee_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/bee_armor/bee_leggings.png'),
    ('BILLON_JETBOOTS', 2200264, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/billon_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/billon_jetboots.png'),
    ('BILLON_JETPACK', 2200122, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/billon_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/billon_jetpack.png'),
    ('BOOTS_OF_THE_STOMPER', 2200246, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/stomper_armor/stomper_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/stomper_armor/stomper_boots.png'),
    ('CARBONADO_JETBOOTS', 2200268, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/carbonado_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/carbonado_jetboots.png'),
    ('CARBONADO_JETPACK', 2200126, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/carbonado_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/carbonado_jetpack.png'),
    ('COBALT_BOOTS', 2201205, 'minecraft:iron_boots', 'extra_gear:item/armor/cobalt/cobalt_boots', 'assets/extra_gear/textures/item/armor/cobalt/cobalt_boots.png'),
    ('COBALT_CHESTPLATE', 2201206, 'minecraft:iron_chestplate', 'extra_gear:item/armor/cobalt/cobalt_chestplate', 'assets/extra_gear/textures/item/armor/cobalt/cobalt_chestplate.png'),
    ('COBALT_HELMET', 2201207, 'minecraft:iron_helmet', 'extra_gear:item/armor/cobalt/cobalt_helmet', 'assets/extra_gear/textures/item/armor/cobalt/cobalt_helmet.png'),
    ('COBALT_LEGGINGS', 2201208, 'minecraft:iron_leggings', 'extra_gear:item/armor/cobalt/cobalt_leggings', 'assets/extra_gear/textures/item/armor/cobalt/cobalt_leggings.png'),
    ('COPPER_BOOTS', 2201209, 'minecraft:leather_boots', 'extra_gear:item/armor/copper/copper_boots', 'assets/extra_gear/textures/item/armor/copper/copper_boots.png'),
    ('COPPER_CHESTPLATE', 2201210, 'minecraft:leather_chestplate', 'extra_gear:item/armor/copper/copper_chestplate', 'assets/extra_gear/textures/item/armor/copper/copper_chestplate.png'),
    ('COPPER_HELMET', 2201211, 'minecraft:leather_helmet', 'extra_gear:item/armor/copper/copper_helmet', 'assets/extra_gear/textures/item/armor/copper/copper_helmet.png'),
    ('COPPER_LEGGINGS', 2201212, 'minecraft:leather_leggings', 'extra_gear:item/armor/copper/copper_leggings', 'assets/extra_gear/textures/item/armor/copper/copper_leggings.png'),
    ('DAMASCUS_STEEL_JETBOOTS', 2200266, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/damascus_steel_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/damascus_steel_jetboots.png'),
    ('DAMASCUS_STEEL_JETPACK', 2200124, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/damascus_steel_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/damascus_steel_jetpack.png'),
    ('DURALUMIN_JETBOOTS', 2200262, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/duralumin_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/duralumin_jetboots.png'),
    ('DURALUMIN_JETPACK', 2200120, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/duralumin_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/duralumin_jetpack.png'),
    ('ELYTRA_CAP', 2200555, 'minecraft:leather_helmet', 'slimefun:item/slimefun/magical_armor/elytra_cap/elytra_cap', 'assets/slimefun/textures/item/slimefun/magical_armor/elytra_cap/elytra_cap.png'),
    ('ENDER_BOOTS', 2200040, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/ender_armor/ender_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/ender_armor/ender_boots.png'),
    ('ENDER_CHESTPLATE', 2200038, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/magical_armor/ender_armor/ender_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/ender_armor/ender_chestplate.png'),
    ('ENDER_HELMET', 2200037, 'minecraft:leather_helmet', 'slimefun:item/slimefun/magical_armor/ender_armor/ender_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/ender_armor/ender_helmet.png'),
    ('ENDER_LEGGINGS', 2200039, 'minecraft:leather_leggings', 'slimefun:item/slimefun/magical_armor/ender_armor/ender_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/ender_armor/ender_leggings.png'),
    ('FARMER_SHOES', 2200240, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/farmer_armor/farmer_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/farmer_armor/farmer_boots.png'),
    ('GLOWSTONE_BOOTS', 2200064, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/glowstone_armor/glowstone_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/glowstone_armor/glowstone_boots.png'),
    ('GLOWSTONE_CHESTPLATE', 2200062, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/magical_armor/glowstone_armor/glowstone_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/glowstone_armor/glowstone_chestplate.png'),
    ('GLOWSTONE_HELMET', 2200061, 'minecraft:leather_helmet', 'slimefun:item/slimefun/magical_armor/glowstone_armor/glowstone_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/glowstone_armor/glowstone_helmet.png'),
    ('GLOWSTONE_LEGGINGS', 2200063, 'minecraft:leather_leggings', 'slimefun:item/slimefun/magical_armor/glowstone_armor/glowstone_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/glowstone_armor/glowstone_leggings.png'),
    ('LEAD_BOOTS', 2201213, 'minecraft:iron_boots', 'extra_gear:item/armor/lead/lead_boots', 'assets/extra_gear/textures/item/armor/lead/lead_boots.png'),
    ('LEAD_CHESTPLATE', 2201214, 'minecraft:iron_chestplate', 'extra_gear:item/armor/lead/lead_chestplate', 'assets/extra_gear/textures/item/armor/lead/lead_chestplate.png'),
    ('LEAD_HELMET', 2201215, 'minecraft:iron_helmet', 'extra_gear:item/armor/lead/lead_helmet', 'assets/extra_gear/textures/item/armor/lead/lead_helmet.png'),
    ('LEAD_LEGGINGS', 2201216, 'minecraft:iron_leggings', 'extra_gear:item/armor/lead/lead_leggings', 'assets/extra_gear/textures/item/armor/lead/lead_leggings.png'),
    ('MAGNESIUM_BOOTS', 2201217, 'minecraft:iron_boots', 'extra_gear:item/armor/magnesium/magnesium_boots', 'assets/extra_gear/textures/item/armor/magnesium/magnesium_boots.png'),
    ('MAGNESIUM_CHESTPLATE', 2201218, 'minecraft:iron_chestplate', 'extra_gear:item/armor/magnesium/magnesium_chestplate', 'assets/extra_gear/textures/item/armor/magnesium/magnesium_chestplate.png'),
    ('MAGNESIUM_HELMET', 2201219, 'minecraft:iron_helmet', 'extra_gear:item/armor/magnesium/magnesium_helmet', 'assets/extra_gear/textures/item/armor/magnesium/magnesium_helmet.png'),
    ('MAGNESIUM_LEGGINGS', 2201220, 'minecraft:iron_leggings', 'extra_gear:item/armor/magnesium/magnesium_leggings', 'assets/extra_gear/textures/item/armor/magnesium/magnesium_leggings.png'),
    ('NIGHT_VISION_GOGGLES', 2200229, 'minecraft:leather_helmet', 'slimefun:item/slimefun/technical_gadgets/night_vision_goggles', 'assets/slimefun/textures/item/slimefun/technical_gadgets/night_vision_goggles.png'),
    ('PARACHUTE', 2200127, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/parachute', 'assets/slimefun/textures/item/slimefun/technical_gadgets/parachute.png'),
    ('RAINBOW_BOOTS', 2200559, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/rainbow_armor/rainbow_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/rainbow_armor/rainbow_boots.png'),
    ('RAINBOW_CHESTPLATE', 2200557, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/magical_armor/rainbow_armor/rainbow_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/rainbow_armor/rainbow_chestplate.png'),
    ('RAINBOW_HELMET', 2200556, 'minecraft:leather_helmet', 'slimefun:item/slimefun/magical_armor/rainbow_armor/rainbow_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/rainbow_armor/rainbow_helmet.png'),
    ('RAINBOW_LEGGINGS', 2200558, 'minecraft:leather_leggings', 'slimefun:item/slimefun/magical_armor/rainbow_armor/rainbow_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/rainbow_armor/rainbow_leggings.png'),
    ('REINFORCED_ALLOY_JETBOOTS', 2200267, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/reinforced_alloy_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/reinforced_alloy_jetboots.png'),
    ('REINFORCED_ALLOY_JETPACK', 2200125, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/reinforced_alloy_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/reinforced_alloy_jetpack.png'),
    ('SILVER_BOOTS', 2201221, 'minecraft:iron_boots', 'extra_gear:item/armor/silver/silver_boots', 'assets/extra_gear/textures/item/armor/silver/silver_boots.png'),
    ('SILVER_CHESTPLATE', 2201222, 'minecraft:iron_chestplate', 'extra_gear:item/armor/silver/silver_chestplate', 'assets/extra_gear/textures/item/armor/silver/silver_chestplate.png'),
    ('SILVER_HELMET', 2201223, 'minecraft:iron_helmet', 'extra_gear:item/armor/silver/silver_helmet', 'assets/extra_gear/textures/item/armor/silver/silver_helmet.png'),
    ('SILVER_LEGGINGS', 2201224, 'minecraft:iron_leggings', 'extra_gear:item/armor/silver/silver_leggings', 'assets/extra_gear/textures/item/armor/silver/silver_leggings.png'),
    ('SLIME_BOOTS', 2200047, 'minecraft:leather_boots', 'slimefun:item/slimefun/magical_armor/slime_armor/slime_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor/slime_boots.png'),
    ('SLIME_CHESTPLATE', 2200045, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/magical_armor/slime_armor/slime_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor/slime_chestplate.png'),
    ('SLIME_HELMET', 2200044, 'minecraft:leather_helmet', 'slimefun:item/slimefun/magical_armor/slime_armor/slime_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor/slime_helmet.png'),
    ('SLIME_LEGGINGS', 2200046, 'minecraft:leather_leggings', 'slimefun:item/slimefun/magical_armor/slime_armor/slime_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor/slime_leggings.png'),
    ('SLIME_STEEL_BOOTS', 2200236, 'minecraft:iron_boots', 'slimefun:item/slimefun/magical_armor/slime_armor_steel/slime_steel_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor_steel/slime_steel_boots.png'),
    ('SLIME_STEEL_CHESTPLATE', 2200234, 'minecraft:iron_chestplate', 'slimefun:item/slimefun/magical_armor/slime_armor_steel/slime_steel_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor_steel/slime_steel_chestplate.png'),
    ('SLIME_STEEL_HELMET', 2200233, 'minecraft:iron_helmet', 'slimefun:item/slimefun/magical_armor/slime_armor_steel/slime_steel_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor_steel/slime_steel_helmet.png'),
    ('SLIME_STEEL_LEGGINGS', 2200235, 'minecraft:iron_leggings', 'slimefun:item/slimefun/magical_armor/slime_armor_steel/slime_steel_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/slime_armor_steel/slime_steel_leggings.png'),
    ('SOLAR_HELMET', 2200158, 'minecraft:iron_helmet', 'slimefun:item/slimefun/technical_gadgets/solar_helmet', 'assets/slimefun/textures/item/slimefun/technical_gadgets/solar_helmet.png'),
    ('SOLDER_JETBOOTS', 2200263, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/solder_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/solder_jetboots.png'),
    ('SOLDER_JETPACK', 2200121, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/solder_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/solder_jetpack.png'),
    ('SOULBOUND_BOOTS', 2200282, 'minecraft:diamond_boots', 'slimefun:item/slimefun/magical_armor/soulbound_armor/soulbound_boots', 'assets/slimefun/textures/item/slimefun/magical_armor/soulbound_armor/soulbound_boots.png'),
    ('SOULBOUND_CHESTPLATE', 2200280, 'minecraft:diamond_chestplate', 'slimefun:item/slimefun/magical_armor/soulbound_armor/soulbound_chestplate', 'assets/slimefun/textures/item/slimefun/magical_armor/soulbound_armor/soulbound_chestplate.png'),
    ('SOULBOUND_HELMET', 2200279, 'minecraft:diamond_helmet', 'slimefun:item/slimefun/magical_armor/soulbound_armor/soulbound_helmet', 'assets/slimefun/textures/item/slimefun/magical_armor/soulbound_armor/soulbound_helmet.png'),
    ('SOULBOUND_LEGGINGS', 2200281, 'minecraft:diamond_leggings', 'slimefun:item/slimefun/magical_armor/soulbound_armor/soulbound_leggings', 'assets/slimefun/textures/item/slimefun/magical_armor/soulbound_armor/soulbound_leggings.png'),
    ('STEEL_BOOTS', 2201225, 'minecraft:iron_boots', 'extra_gear:item/armor/steel/steel_boots', 'assets/extra_gear/textures/item/armor/steel/steel_boots.png'),
    ('STEEL_CHESTPLATE', 2201226, 'minecraft:iron_chestplate', 'extra_gear:item/armor/steel/steel_chestplate', 'assets/extra_gear/textures/item/armor/steel/steel_chestplate.png'),
    ('STEEL_HELMET', 2201227, 'minecraft:iron_helmet', 'extra_gear:item/armor/steel/steel_helmet', 'assets/extra_gear/textures/item/armor/steel/steel_helmet.png'),
    ('STEEL_JETBOOTS', 2200265, 'minecraft:leather_boots', 'slimefun:item/slimefun/technical_gadgets/jetboots/steel_jetboots', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetboots/steel_jetboots.png'),
    ('STEEL_JETPACK', 2200123, 'minecraft:leather_chestplate', 'slimefun:item/slimefun/technical_gadgets/jetpack/steel_jetpack', 'assets/slimefun/textures/item/slimefun/technical_gadgets/jetpack/steel_jetpack.png'),
    ('STEEL_LEGGINGS', 2201228, 'minecraft:iron_leggings', 'extra_gear:item/armor/steel/steel_leggings', 'assets/extra_gear/textures/item/armor/steel/steel_leggings.png'),
    ('TIN_BOOTS', 2201229, 'minecraft:iron_boots', 'extra_gear:item/armor/tin/tin_boots', 'assets/extra_gear/textures/item/armor/tin/tin_boots.png'),
    ('TIN_CHESTPLATE', 2201230, 'minecraft:iron_chestplate', 'extra_gear:item/armor/tin/tin_chestplate', 'assets/extra_gear/textures/item/armor/tin/tin_chestplate.png'),
    ('TIN_HELMET', 2201231, 'minecraft:iron_helmet', 'extra_gear:item/armor/tin/tin_helmet', 'assets/extra_gear/textures/item/armor/tin/tin_helmet.png'),
    ('TIN_LEGGINGS', 2201232, 'minecraft:iron_leggings', 'extra_gear:item/armor/tin/tin_leggings', 'assets/extra_gear/textures/item/armor/tin/tin_leggings.png'),
    ('ZINC_BOOTS', 2201233, 'minecraft:iron_boots', 'extra_gear:item/armor/zinc/zinc_boots', 'assets/extra_gear/textures/item/armor/zinc/zinc_boots.png'),
    ('ZINC_CHESTPLATE', 2201234, 'minecraft:iron_chestplate', 'extra_gear:item/armor/zinc/zinc_chestplate', 'assets/extra_gear/textures/item/armor/zinc/zinc_chestplate.png'),
    ('ZINC_HELMET', 2201235, 'minecraft:iron_helmet', 'extra_gear:item/armor/zinc/zinc_helmet', 'assets/extra_gear/textures/item/armor/zinc/zinc_helmet.png'),
    ('ZINC_LEGGINGS', 2201236, 'minecraft:iron_leggings', 'extra_gear:item/armor/zinc/zinc_leggings', 'assets/extra_gear/textures/item/armor/zinc/zinc_leggings.png'),
)


def roster():
    result = []
    for slot, start in SLOTS:
        for offset, tier in enumerate(TIERS):
            name = ('supreme_' + tier + '_' + slot if offset < 3
                    else 'supreme_' + slot + '_' + tier)
            carrier = ('diamond_' if offset < 3 else 'netherite_') + slot
            number = start + offset
            result.append({'slimefun_id': name.upper(), 'custom_model_data': number,
                           'carrier': 'minecraft:' + carrier,
                           'model': 'supreme:item/armor/' + slot + '/' + name,
                           'source_texture': 'assets/supreme/textures/item/armor/' + slot + '/' + name + '.png',
                           'bedrock_identifier': 'sfl_legacy:' + carrier + '_' + str(number),
                           'icon': 'sfl_legacy.' + carrier + '_' + str(number),
                           'texture': 'textures/items/sfl_legacy/' + carrier + '_' + str(number) + '.png'})
    for item_id, number, carrier, model, texture in ADDITIONAL_ROUTES:
        key = carrier.removeprefix('minecraft:') + '_' + str(number)
        result.append({'slimefun_id': item_id, 'custom_model_data': number,
                       'carrier': carrier, 'model': model, 'source_texture': texture,
                       'bedrock_identifier': 'sfl_legacy:' + key, 'icon': 'sfl_legacy.' + key,
                       'texture': 'textures/items/sfl_legacy/' + key + '.png'})
    return result


def png_chunks(raw):
    require(raw.startswith(b'\x89PNG\r\n\x1a\n'), 'Expected PNG')
    chunks, cursor = [], 8
    while cursor < len(raw):
        require(cursor + 12 <= len(raw), 'Truncated PNG')
        size = struct.unpack('>I', raw[cursor:cursor + 4])[0]
        kind = raw[cursor + 4:cursor + 8]
        payload = raw[cursor + 8:cursor + 8 + size]
        require(cursor + size + 12 <= len(raw), 'Truncated PNG chunk')
        crc = struct.unpack('>I', raw[cursor + 8 + size:cursor + 12 + size])[0]
        require(zlib.crc32(kind + payload) & 0xffffffff == crc, 'PNG CRC mismatch')
        chunks.append((kind, payload))
        cursor += size + 12
    require(chunks[0][0] == b'IHDR' and chunks[-1] == (b'IEND', b''), 'Invalid PNG layout')
    return chunks


def png_chunk(kind, payload):
    return (struct.pack('>I', len(payload)) + kind + payload
            + struct.pack('>I', zlib.crc32(kind + payload) & 0xffffffff))


def icon_bytes(raw):
    """Keep static PNGs verbatim; retain exactly frame zero of a pinned strip.

    Palette, transparency and scanlines remain unchanged. Cropping the first
    frame preserves every PNG row filter's dependencies within that frame.
    No resampling, recoloring or unsupported item flipbook is introduced.
    """
    chunks = png_chunks(raw)
    header = chunks[0][1]
    width, height, depth, color, compression, filtering, interlace = struct.unpack('>IIBBBBB', header)
    require(width == 16 and height in (16, 576), 'Unexpected Supreme PNG dimensions')
    if height == 16:
        return raw
    require((depth, color, compression, filtering, interlace) == (8, 3, 0, 0, 0),
            'Unreviewed animated PNG encoding')
    require([kind for kind, _ in chunks] == [b'IHDR', b'PLTE', b'tRNS', b'IDAT', b'IEND'],
            'Unreviewed animated PNG chunks')
    encoded = zlib.decompress(chunks[3][1])
    require(len(encoded) == 17 * 576, 'Invalid indexed PNG scanline length')
    result = b'\x89PNG\r\n\x1a\n'
    for kind, payload in chunks:
        if kind == b'IHDR':
            payload = struct.pack('>II', 16, 16) + header[8:]
        elif kind == b'IDAT':
            payload = zlib.compress(encoded[:17 * 16], level=9)
        result += png_chunk(kind, payload)
    return result


def cmd_entries(node):
    if isinstance(node, dict):
        if (node.get('type', '').split(':')[-1] == 'range_dispatch'
                and node.get('property', '').split(':')[-1] == 'custom_model_data'):
            yield from node.get('entries', [])
        for value in node.values():
            yield from cmd_entries(value)
    elif isinstance(node, list):
        for value in node:
            yield from cmd_entries(value)


def untrimmed(node):
    while node.get('type', '').split(':')[-1] == 'select':
        require(node.get('property', '').split(':')[-1] == 'trim_material',
                'Unexpected Supreme selector')
        node = node['fallback']
    require(node.get('type', '').split(':')[-1] == 'model', 'Missing Supreme leaf model')
    return node['model']


def sources(java, models):
    """Resolve each exact CMD, including inherited active overlay definitions."""
    names = set(java.namelist())
    overlays = json.loads(java.read('pack.mcmeta')).get('overlays', {}).get('entries', [])
    prefixes = [''] + [entry['directory'] + '/' for entry in overlays]
    result = []
    for row in roster():
        item_id, number = row['slimefun_id'], row['custom_model_data']
        require(models.get(item_id) == number, 'Supreme canonical CMD changed: ' + item_id)
        carrier = row['carrier'].removeprefix('minecraft:')
        path = 'assets/minecraft/items/' + carrier + '.json'
        checked_paths = []
        for prefix in prefixes:
            candidate = prefix + path
            if candidate not in names:
                continue
            entries = [entry for entry in cmd_entries(json.loads(java.read(candidate)))
                       if entry.get('threshold') == number]
            require(len(entries) == 1 and untrimmed(entries[0]['model']) == row['model'],
                    'Supreme Java route differs: ' + item_id + ' in ' + candidate)
            checked_paths.append(candidate)
        require(path in checked_paths, 'Missing Supreme base item definition: ' + item_id)
        namespace, model_name = row['model'].split(':', 1)
        model_path = 'assets/' + namespace + '/models/' + model_name + '.json'
        model = json.loads(java.read(model_path))
        texture_namespace = row['source_texture'].split('/')[1]
        texture = texture_namespace + ':' + row['source_texture'].split('/textures/', 1)[1].removesuffix('.png')
        require(model.get('textures', {}).get('layer0') == texture
                and set(model['textures'].values()) == {texture},
                'Supreme source texture differs: ' + item_id)
        raw = java.read(row['source_texture'])
        icon = icon_bytes(raw)
        animated = item_id.startswith('SUPREME_') and item_id.endswith('_SUPREME')
        require((raw != icon) == animated, 'Unexpected Supreme animation source: ' + item_id)
        if animated:
            require(json.loads(java.read(row['source_texture'] + '.mcmeta')) == {'animation': {'frametime': 2}},
                    'Supreme animation schedule changed: ' + item_id)
        else:
            require(row['source_texture'] + '.mcmeta' not in names,
                    'Unreviewed animation schedule: ' + item_id)
        result.append((dict(row, source_texture_sha256=digest(raw), icon_sha256=digest(icon),
                            source_frame=0 if animated else None,
                            icon_policy='FIRST_JAVA_FRAME_STATIC' if animated else 'BYTE_IDENTICAL',
                            java_routes=checked_paths), icon))
    return result


def legacy_rows(outer):
    rows = []
    for name in outer.namelist():
        if '/custom_mappings/' not in name or not name.endswith('.json'):
            continue
        data = json.loads(outer.read(name))
        for carrier, entries in data.get('items', {}).items():
            for entry in entries:
                if entry.get('type') == 'legacy':
                    rows.append((carrier, entry))
    return rows


def select_legacy(rows, carrier, number):
    """Source-backed narrow oracle for plain legacy entries in these fixtures.

    Geyser 418025ba, LegacyDefinitionReader -> range >= threshold;
    ItemRegistryPopulator sorts comparable thresholds descending, and
    CustomItemTranslator selects the first matching definition.
    """
    if number is None:
        return None
    relevant = [row for item, row in rows if item == carrier]
    require(all('predicate' not in row and not row.get('priority', 0) for row in relevant),
            'Selection oracle does not support additional predicates/priorities')
    matches = [row for row in relevant if row['custom_model_data'] <= number]
    return max(matches, key=lambda row: row['custom_model_data']) if matches else None


def verify_bindings(expected_sources, rows, atlas, bedrock):
    checked = []
    for expected, icon in expected_sources:
        carrier, cmd = expected['carrier'], expected['custom_model_data']
        exact = [entry for item, entry in rows if item == carrier and entry['custom_model_data'] == cmd]
        require(len(exact) == 1, 'Missing/duplicate Supreme Bedrock route: ' + expected['slimefun_id'])
        row = exact[0]
        require(row.get('bedrock_identifier') == expected['bedrock_identifier']
                and row.get('bedrock_options', {}).get('icon') == expected['icon'],
                'Wrong Supreme Bedrock identity/icon: ' + expected['slimefun_id'])
        metal, slot = carrier.removeprefix('minecraft:').split('_', 1)
        require(row['bedrock_options'].get('protection_value') == PROTECTION[metal][slot],
                'Wrong carrier armor protection: ' + expected['slimefun_id'])
        require('dyeable' not in row['bedrock_options'] and 'icons' not in row['bedrock_options'],
                'Unreviewed whole-icon dye conversion: ' + expected['slimefun_id'])
        require(select_legacy(rows, carrier, cmd) == row, 'Supreme threshold selects another row')
        require(atlas.get(expected['icon']) == {'textures': expected['texture'].removesuffix('.png')},
                'Wrong Supreme atlas path: ' + expected['slimefun_id'])
        require(bedrock.read(expected['texture']) == icon,
                'Wrong Supreme icon pixels: ' + expected['slimefun_id'])
        checked.append(expected)
    return checked


def verify(java, models, outer, bedrock):
    rows = legacy_rows(outer)
    atlas = json.loads(bedrock.read('textures/item_texture.json'))['texture_data']
    return verify_bindings(sources(java, models), rows, atlas, bedrock)
