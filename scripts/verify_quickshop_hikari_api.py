#!/usr/bin/env python3
"""Verify the pinned official QuickShop-Hikari binary exposes Doctor's public API.

Strict static ABI gate. This does not install a plugin or claim a real shop,
database, transaction, server restart or authenticated historical item test.
"""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile


# Official GitHub release digests. Renaming a different build must not qualify it.
RELEASE_SHA256 = {
    "6.3.0.3": "eb65b63d803b2c61be6827f803572ba71f56bbad9f1cd5959b9b746df0669c3a",
    "6.3.0.4": "ce1e36d4bd6081b1258a9943ed28416b3e26c3bf0bbca6ec69cf0a397e320b5d",
    "6.3.0.5": "71426669cb38edd7dda09c2a969ae8288fc29790e859d972b4cb79b7f61e4294",
}


# The Doctor uses getMethod on Shop for inherited public API methods.
# Verify both the Shop parent interfaces and their binary method descriptors.
CONTRACT = {
    "com.ghostchu.quickshop.api.QuickShopAPI": (
        ("getInstance", "()Lcom/ghostchu/quickshop/api/QuickShopAPI;"),
        ("getShopManager", "()Lcom/ghostchu/quickshop/api/shop/ShopManager;"),
        ("getItemMatcher", "()Lcom/ghostchu/quickshop/api/shop/ItemMatcher;"),
    ),
    "com.ghostchu.quickshop.api.shop.ItemMatcher": (
        ("matches", "(Lorg/bukkit/inventory/ItemStack;Lorg/bukkit/inventory/ItemStack;)Z"),
    ),
    "com.ghostchu.quickshop.api.shop.ShopManager": (
        ("getShop", "(Lorg/bukkit/Location;)Lcom/ghostchu/quickshop/api/shop/Shop;"),
        ("getShop", "(Lorg/bukkit/Location;Z)Lcom/ghostchu/quickshop/api/shop/Shop;"),
    ),
    "com.ghostchu.quickshop.api.shop.Shop": (
        ("saveToInfoStorage", "()Lcom/ghostchu/quickshop/api/shop/ShopInfoStorage;"),
    ),
    "com.ghostchu.quickshop.api.shop.ShopInfoStorage": (
        ("getItem", "()Ljava/lang/String;"),
        ("getOwner", "()Ljava/lang/String;"),
        ("getPrice", "()D"),
    ),
    "com.ghostchu.quickshop.api.shop.meta.ShopMeta": (
        ("getItem", "()Lorg/bukkit/inventory/ItemStack;"),
        ("itemSerializeString", "()Ljava/lang/String;"),
        ("getPrice", "()D"),
        ("getOwner", "()Lcom/ghostchu/quickshop/api/obj/QUser;"),
    ),
    "com.ghostchu.quickshop.api.shop.inventory.ShopInventory": (
        ("matches", "(Lorg/bukkit/inventory/ItemStack;)Z"),
    ),
    "com.ghostchu.quickshop.api.shop.Locatable": (
        ("bukkitLocation", "()Lorg/bukkit/Location;"),
    ),
    "com.ghostchu.quickshop.api.obj.QUser": (
        ("serialize", "()Ljava/lang/String;"),
    ),
}
INHERITED = (
    "com.ghostchu.quickshop.api.shop.inventory.ShopInventory",
    "com.ghostchu.quickshop.api.shop.meta.ShopMeta",
    "com.ghostchu.quickshop.api.shop.Locatable",
)


def check_binary(jar: Path, javap: Path | str = "javap") -> None:
    if not jar.is_file():
        raise ValueError("QuickShop-Hikari binary is missing")
    with ZipFile(jar) as archive:
        manifest = archive.read("plugin.yml").decode("utf-8")
        if not re.search(r"(?m)^name:\s*QuickShop-Hikari\s*$", manifest):
            raise ValueError("Binary is not named QuickShop-Hikari in plugin.yml")
        for api in CONTRACT:
            filename = api.replace(".", "/") + ".class"
            if filename not in archive.namelist():
                raise ValueError("Missing public API class: " + api)

    for klass, required in CONTRACT.items():
        command = [str(javap), "-s", "-public", "-classpath", str(jar), klass]
        result = subprocess.run(command, check=True, capture_output=True, text=True, timeout=30)
        output = result.stdout
        if klass.endswith(".Shop"):
            # The inspection calls methods inherited from these interfaces.
            if any(parent not in output for parent in INHERITED):
                raise ValueError("QuickShop Shop public inheritance contract changed")
        for method, descriptor in required:
            # Check the public method declaration followed by its *own*
            # descriptor, not an unrelated overload on the same API.
            pattern = (r"(?m)^\s*public\s+[^\n;]+\b" + re.escape(method)
                       + r"\s*\([^\n]*\)\s*;\s*\n\s*descriptor:\s*" + re.escape(descriptor) + r"\s*$")
            if not re.search(pattern, output):
                raise ValueError(f"QuickShop API signature mismatch: {klass}.{method} {descriptor}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--javap", default="javap")
    args = parser.parse_args()
    version = args.jar.name.removeprefix("QuickShop-Hikari-").removesuffix(".jar")
    if args.jar.name != f"QuickShop-Hikari-{version}.jar" or version not in RELEASE_SHA256:
        raise ValueError("Unrecognized QuickShop-Hikari release filename")
    if hashlib.sha256(args.jar.read_bytes()).hexdigest() != RELEASE_SHA256[version]:
        raise ValueError("QuickShop-Hikari release SHA-256 mismatch")
    check_binary(args.jar, args.javap)
    print("SFL_QUICKSHOP_HIKARI_" + version.replace(".", "_") + "_PUBLIC_ABI_PASS", flush=True)


if __name__ == "__main__":
    main()
