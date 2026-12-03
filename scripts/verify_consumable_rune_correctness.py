#!/usr/bin/env python3
"""Verify medical consumables, limited-use items, and delayed rune transactions."""

from __future__ import annotations

import sys
from pathlib import Path


def read(root: Path, relative: str) -> str:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"Consumable/rune correctness failed: missing file {relative}")
    return path.read_text(encoding="utf-8")


def require(text: str, needle: str, label: str) -> None:
    if needle not in text:
        raise SystemExit(f"Consumable/rune correctness failed: missing {label}: {needle}")


def forbid(text: str, needle: str, label: str) -> None:
    if needle in text:
        raise SystemExit(f"Consumable/rune correctness failed: forbidden {label}: {needle}")


def require_before(text: str, first: str, second: str, label: str) -> None:
    first_at = text.find(first)
    second_at = text.find(second)
    if first_at < 0 or second_at < 0 or first_at >= second_at:
        raise SystemExit(
            f"Consumable/rune correctness failed: ordering violation for {label}: expected {first!r} before {second!r}"
        )


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()

    splint = read(root, "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/medical/Splint.java")
    require(
        splint,
        "if (p.getHealth() >= p.getAttribute(AttributeX.MAX_HEALTH).getValue())",
        "Splint full-health guard",
    )
    forbid(splint, "p.getFireTicks() <= 0", "Splint fire-based eligibility")
    require_before(
        splint,
        "if (p.getHealth() >= p.getAttribute(AttributeX.MAX_HEALTH).getValue())",
        "ItemUtils.consumeItem(e.getItem(), false);",
        "Splint need-before-consume ordering",
    )

    limited_use = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/LimitedUseItem.java",
    )
    require(
        limited_use,
        "int usesLeft = normalizeUses(pdc.getOrDefault(key, PersistentDataType.INTEGER, getMaxUseCount()));",
        "LimitedUseItem stored-counter normalization before damage",
    )
    require(
        limited_use,
        "int usesLeft = normalizeUses(getStoredUses(item).orElse(getMaxUseCount()));",
        "LimitedUseItem lore normalization",
    )
    require(
        limited_use,
        "return Math.max(1, Math.min(usesLeft, getMaxUseCount()));",
        "LimitedUseItem valid one-to-max range",
    )
    forbid(
        limited_use,
        "int usesLeft = pdc.getOrDefault(key, PersistentDataType.INTEGER, getMaxUseCount());",
        "raw LimitedUseItem stored counter",
    )

    enchantment = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/magical/runes/EnchantmentRune.java",
    )
    soulbound = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/magical/runes/SoulboundRune.java",
    )
    for text, label, output, prepare in (
        (enchantment, "Enchantment Rune", "enchanted", "enchanted.addEnchantment(enchantment, level);"),
        (soulbound, "Soulbound Rune", "soulbound", "SlimefunUtils.setSoulbound(soulbound, true);"),
    ):
        delegate = f"RuneOutputTransaction.commit(rune, item, expectedRune, expectedTarget, {output}, location)"
        require(text, "ItemStack expectedRune = rune.getItemStack().clone();", f"{label} rune preimage")
        require(text, "ItemStack liveTarget = item.getItemStack().clone();", f"{label} live-target refresh")
        require_before(text, "ItemStack liveTarget = item.getItemStack().clone();",
                       "ItemStack expectedTarget = liveTarget.clone();", f"{label} target preimage")
        require_before(text, "ItemStack expectedTarget = liveTarget.clone();",
                       f"ItemStack {output} = expectedTarget.clone();", f"{label} independent output clone")
        require_before(text, f"ItemStack {output} = expectedTarget.clone();", prepare, f"{label} output preparation")
        require_before(text, prepare, delegate, f"{label} preparation before shared transaction")
        for unsafe in ("item.remove();", "rune.remove();", "rune.setItemStack(", "consumeOneRune("):
            forbid(text, unsafe, f"{label} input consumption outside shared transaction")
        forbid(text, ".dropItemNaturally(", f"{label} output or duplicate refund outside shared transaction")

    transaction = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/magical/runes/RuneOutputTransaction.java",
    )
    require(transaction, "static boolean commit(", "shared rune transaction")
    require(transaction, "private static boolean matches(", "shared rune preimage guard")
    commit = transaction.partition("static boolean commit(")[2].partition("private static boolean matches(")[0]
    spawn = "location.getWorld().dropItemNaturally(location, outputBefore.clone(), staged::set)"
    target_write = "target.setItemStack(emptyTarget);"
    rune_write = "rune.setItemStack(remainingRunes);"
    for needle in (
        "ItemStack runeBefore = expectedRune.clone();",
        "ItemStack targetBefore = expectedTarget.clone();",
        "ItemStack outputBefore = preparedOutput.clone();",
        "rune == target",
        "runeBefore.getAmount() < 1",
        "targetBefore.getAmount() != 1",
        "outputBefore.getAmount() != 1",
        "remainingRunes.setAmount(runeBefore.getAmount() - 1);",
        "ItemStack emptyTarget = new ItemStack(Material.AIR, 0);",
        "boolean committed = false;",
    ):
        require(commit, needle, "shared rune input/output quantity and snapshot guards")
    for input_check in ("!matches(scheduler, rune, runeBefore)", "!matches(scheduler, target, targetBefore)"):
        require_before(commit, input_check, spawn, "input preimages before output staging")
    for write in (target_write, rune_write):
        require_before(commit, spawn, write, "accepted output before input consumption")
        require_before(commit, write, "committed = true;", "both input quantities before commit")
    before_spawn, _, after_spawn = commit.partition(spawn)
    forbid(before_spawn, ".setItemStack(", "input writes before output staging")
    post_spawn = after_spawn[:min(after_spawn.index(target_write), after_spawn.index(rune_write))]
    for needle in (
        "output == null", "output != staged.get()", "output == rune", "output == target",
        "!matches(scheduler, output, outputBefore)", "!matches(scheduler, rune, runeBefore)",
        "!matches(scheduler, target, targetBefore)", "return false;",
    ):
        require(post_spawn, needle, "post-spawn output and input revalidation before consumption")
    forbid(commit.partition("committed = true;")[0], ".remove();", "event-producing removal before quantity commit")
    for retire in ("retireEmpty(scheduler, target);", "retireEmpty(scheduler, rune);"):
        require_before(commit, "committed = true;", retire, "input retirement after quantity commit")
    require_before(commit, "if (!committed)", "discard(staged.get(), rune, target);",
                   "uncommitted output cleanup")
    require(commit, "restore(scheduler, target, emptyTarget, targetBefore, failure);", "failed target-write recovery")
    require(commit, "restore(scheduler, rune, remainingRunes, runeBefore, failure);", "failed rune-write recovery")
    require(transaction, "return expected.isEmpty() ? actual.isEmpty() : expected.equals(actual);",
            "exact nonempty preimages and native empty-stack normalization")
    matches = transaction.partition("private static boolean matches(")[2].partition("\n    private static ")[0]
    require_before(matches, "scheduler.isOwnedByCurrentRegion(entity)", "entity.getItemStack()",
                   "ownership before preimage access")
    require_before(matches, "entity.isValid()", "entity.getItemStack()", "validity before preimage access")
    restore = transaction.partition("private static void restore(")[2].partition("\n    private static ")[0]
    require_before(restore, "if (matches(scheduler, entity, written))", "entity.setItemStack(original.clone());",
                   "recovery only over exact still-owned written contents")
    retire = transaction.partition("private static void retireEmpty(")[2].partition("\n    private static ")[0]
    for guard in ("scheduler.isOwnedByCurrentRegion(entity)", "entity.isValid()", "entity.getItemStack().isEmpty()"):
        require_before(retire, guard, "entity.remove();", "retire only owned valid empty inputs")
    forbid(retire, ".setItemStack(", "stale input writes after retirement callbacks")
    forbid(retire, "discard(", "discarding committed output after retirement failure")

    villager = read(
        root,
        "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/magical/runes/VillagerRune.java",
    )
    require(villager, "Interaction.INTERACT_ENTITY", "Villager Rune protection check")
    require(villager, "villager.getProfession() == Profession.NONE || villager.getProfession() == Profession.NITWIT", "Villager Rune invalid-target guard")

    print("Consumable/rune correctness verification passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
