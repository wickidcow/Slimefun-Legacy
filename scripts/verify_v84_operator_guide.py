"""Lint the minimum operator directions; human review remains mandatory."""
import re


# These are deliberately small textual contracts, not semantic safety proofs.
# Keep the approved guide's wording or update the contracts with reviewed copy.
SAFETY = {
    "optional delivery": r"resource packs are optional",
    "metadata and stacking risk": r"existing items, stacking, machine recipes, cargo, shops, backpacks or other storage may become incompatible",
    "no blanket repair guarantee": r"(?:neither this pack nor doctor guarantees|no guarantee).*?all historical items",
    "restorable backup": r"full restorable backup.*?databases.*?test restoration",
    "isolated test and maintenance": r"disposable copy with separate databases/wallets.*?maintenance mode",
    "fresh install does not require repair": r"fresh servers.*?leave live repair off.*?no repair pass is needed",
    "preserve custom values": r"keep your original plugins/slimefun/item-models\.yml.*?preserve custom values",
    "pack-only fixes": r"if only artwork changed.*?unchanged ids need no item repair",
    "sync preserves configured zeros": r"sync uses the current enabled yaml assignments.*?leaves the file unchanged, including configured zeros",
    "sync reloads edited YAML": r"if you edited the yaml, restart normally before sync",
    "refresh deliberately adopts official numbers": r"refresh deliberately adopts the official v84 numeric map.*?can enable configured zero entries.*?keep local nonzero custom mappings",
    "resume only authorized unfinished operations": r"resume only an authorized unfinished operation.*?matching build, map and journal",
    "protected frame checks": r"normal and glow item frames, including protected ones, without changing visibility, locks, attachment or rotation",
    "shop stock deferral and transaction limits": r"shop listings and actual stock together.*?managed quickshop stock and unknown ownership are deferred.*?not proof of successful trades",
    "normal restart barrier": r"stop normally and restart.*?repair pass after setup",
    "session-only live repair": r"current server session.*?live repair starts off after every restart",
    "deferred and unsupported stores": r"conflicts, unsupported storage and deferred items.*?offline players, unloaded containers, private addon storage",
    "external Java delivery": r"itemsadder, oraxen.*?ownership-mode: external.*?resource-pack\.enabled: false",
    "duplicate Bedrock UUID": r"only one active slimefunbedrockrp mcpack.*?duplicate uuid",
    "uninstall is not universal rollback": r"not a universal rollback.*?not arbitrary custom models",
    "distinct identity install": r"install command is for the distinct identity- *based pack workflow.*?not for adoption of this numeric v2 pack",
    "coherent rollback": r"restore the matching full backup as a coherent set.*?never restore only the yaml",
}

COMMANDS = ("status", "sync scan", "sync confirm", "refresh scan", "refresh confirm", "resume", "live confirm", "off",
            "uninstall scan", "uninstall confirm")
MANUAL_SYNC = ("status", "sync scan", "sync confirm", "status", "sync scan")


def operator_guide_problems(raw):
    """Report missing minimum text and unfinished qualification in the exact README."""
    try:
        lines = raw.decode("utf-8").splitlines()
    except UnicodeDecodeError:
        return ["Operator guide is not UTF-8"]
    nonempty = [line.strip() for line in lines if line.strip()]
    problems = []
    if not any(line.startswith("USE AT YOUR OWN RISK") for line in nonempty[:3]):
        problems.append("Missing prominent USE AT YOUR OWN RISK warning")
    normalized = " ".join(" ".join(lines).casefold().split())
    for label, pattern in SAFETY.items():
        if not re.search(pattern, normalized):
            problems.append("Missing operator safety directions: " + label)
    # Match entire command lines, not mentions embedded in explanatory text.
    commands = []
    for line in lines:
        match = re.fullmatch(r"/sf\s+doctor\s+(?:rp|resource-pack)(?:\s+(.*))?", line.strip(), re.IGNORECASE)
        if match:
            command = " ".join((match.group(1) or "").split()).casefold()
            if command not in COMMANDS:
                problems.append("Unexpected resource-pack command: " + line.strip())
            else:
                commands.append(command)
    # Each alternative has one confirmation example. In particular, a second
    # live confirmation after off would silently leave the upgrade window open.
    for command in COMMANDS:
        if command.endswith(" confirm") and commands.count(command) > 1:
            problems.append("Duplicate operator confirmation: " + command)
    for command in COMMANDS:
        if command not in commands:
            problems.append("Missing operator command: " + command)
    # An operator who just edited the YAML must see sync and its post-pass
    # checks before refresh, which can re-enable intentionally disabled IDs.
    if tuple(commands[:len(MANUAL_SYNC)]) != MANUAL_SYNC:
        problems.append("Start with manual YAML sync: status, sync scan, sync confirm, status, sync scan")
    for scan, confirm in (("sync scan", "sync confirm"), ("refresh scan", "refresh confirm"),
                          ("uninstall scan", "uninstall confirm")):
        if scan in commands and confirm in commands and commands.index(scan) > commands.index(confirm):
            problems.append("Confirmation appears before scan: " + confirm)
    for before, after in (("sync confirm", "live confirm"), ("refresh confirm", "live confirm"),
                          ("live confirm", "off")):
        if before in commands and after in commands and commands.index(before) > commands.index(after):
            problems.append("Live repair command out of order: " + after)
    statuses = [line for line in nonempty if line.upper().startswith("RELEASE STATUS:")]
    if (any(line.upper().startswith("CANDIDATE STATUS:") for line in nonempty)
            or statuses != ["RELEASE STATUS: Qualified for v4.1.84."]):
        problems.append("Operator guide still lacks final release qualification status")
    return problems
