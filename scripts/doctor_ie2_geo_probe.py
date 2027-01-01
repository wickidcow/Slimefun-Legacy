#!/usr/bin/env python3
"""Compose same-run Doctor coverage with the pinned native IE2 GEO producer proof.

Only fresh disposable Paper fixtures are accepted. This does not migrate items
or certify historical player data, other producers, or Folia addon support.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from scripts import identity_coverage as coverage
from scripts import r158_official_addons as official

REPOSITORY = "wickidcow/SF_InfinityExpansion2"
RUNTIME_LABEL = "paper-26.3-145"
KOTLIN_VERSION = "2.3.21"  # Cache layout in the exact pinned IE2 harness.
CASE = "ie2_geo_quarry_actual_output_restart"
HISTORICAL_CARD_COMMIT = "870ee0e23d1b75f9c25e967cbc3123f2a41ebd24"
HISTORICAL_CARD_JAR_SHA = "2f710d8c00eed6efa329d1e0e5ae9ee8622f936335acfdd4c04df05a7cb39840"
HISTORICAL_CARD_BLOB = "584019ecda92cbe854a8cde248a6f019fb5cedca"
HISTORICAL_CARD_PATH = "scripts/runtime/mob_card_refresh/NativeMobCardRefreshProbe.java"
CARD_RUNNER_PATH = "scripts/runtime/mob_card_refresh/run.py"
CARD_RUNNER_ORIGINAL_BLOB = "aab329b0077b22ec179fd0bdfcfaa367080d9d2b"
CARD_RUNNER_FIXED_COMMIT = "bb72091164591079308d133faf42febc2bd42995"
CARD_RUNNER_FIXED_BLOB = "d84cff80878215eefbf8440cd8aaa86733493abd"
CARD_RUNNER_DISPOSABLE_GEO_BLOB = "5cdd3be118722c6999b435ad07bcbb890de8cd49"
CARD_RUNNER_HELPERS = '''# Explicit vanilla classic-flat layers; an empty generator-settings object
# produces a codec error on modern Paper even when the server falls back.
FLAT_WORLD_SETTINGS = json.dumps({
    "biome": "minecraft:plains",
    "layers": [
        {"block": "minecraft:bedrock", "height": 1},
        {"block": "minecraft:dirt", "height": 2},
        {"block": "minecraft:grass_block", "height": 1},
    ],
    "features": False,
    "lakes": False,
    "structure_overrides": [],
}, separators=(",", ":"))


def verify_flat_world_log(log: Path) -> None:
    """Reject the known flat-generator codec error after the JVM has exited."""
    if not log.is_file() or log.stat().st_size == 0:
        raise RuntimeError(f"Missing or empty native card console: {log}")
    with log.open(encoding="utf-8", errors="replace") as console:
        for line in console:
            if "No key layers in MapLike" in line:
                raise RuntimeError(f"Flat-world settings rejected by server: {log}: {line.strip()}")


'''
# Test-runner-only deterministic GEO controls, applied AFTER verifying the addon-owned flat-world fix.
CARD_RUNNER_GEO_HELPERS = r'''def install_deterministic_geo_config(data: Path, addon: Path) -> None:
    """Use normal quarry output, excluding optional chance-based branches in a disposable fixture."""
    if data.is_symlink() or not data.is_dir() or addon.is_symlink() or not addon.is_file():
        raise RuntimeError("Unsafe disposable GEO fixture input")
    with zipfile.ZipFile(addon) as jar:
        default = jar.read("config.yml")
    if not default or len(default) > 2 * 1024 * 1024:
        raise RuntimeError("Invalid or oversized IE2 GEO default config")
    text = default.decode("utf-8")
    changes = (
        ("  geo-miner-discoveries:\n    enabled: true\n",
         "  geo-miner-discoveries:\n    enabled: false\n"),
        ("  rare-geo-drops:\n    IE_ENDER_ESSENCE: 0.0005\n",
         "  rare-geo-drops:\n    IE_ENDER_ESSENCE: 0.0\n"),
    )
    for previous, replacement in changes:
        if text.count(previous) != 1:
            raise RuntimeError("IE2 optional GEO drops defaults changed; refuse unreviewed fixture")
        text = text.replace(previous, replacement, 1)
    target = data / "config.yml"
    if target.exists() or target.is_symlink():
        raise RuntimeError("Refusing preexisting disposable GEO config")
    target.write_text(text, encoding="utf-8")
    print("Disposable fixture: optional GEO rare drops and discoveries disabled; normal quarry unchanged")


'''
SOURCE_FILES = (
    "scripts/runtime/release/run.py",
    "scripts/runtime/release/NativeModernizationProbe.java",
    "scripts/runtime/release/NativeForgeCrashProbe.java",
    "scripts/runtime/mob_card_refresh/run.py",
    "scripts/runtime/mob_card_refresh/NativeMobCardRefreshProbe.java",
)


def ordinary_path(path: Path, *, directory: bool = False) -> Path:
    """Check before resolving so an ancestor symlink cannot conceal a different input."""
    path = path.absolute()
    if any(part.is_symlink() for part in (path, *path.parents)):
        raise ValueError("Linked fixture input is not accepted: " + str(path))
    if not (path.is_dir() if directory else path.is_file()):
        raise ValueError("Missing ordinary fixture input: " + str(path))
    return path.resolve()


def digest(path: Path) -> str:
    path = ordinary_path(path)
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def read_json(path: Path) -> dict:
    path = ordinary_path(path)
    if path.stat().st_size > 20 * 1024 * 1024:
        raise ValueError("Oversized fixture JSON input: " + str(path))
    result = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(result, dict):
        raise ValueError("Fixture JSON must contain an object: " + str(path))
    return result


def git(source: Path, *arguments: str) -> str:
    return subprocess.run(["git", "-C", str(source), *arguments], check=True,
                          capture_output=True, text=True).stdout.strip()


def verify_checkout(source: Path, row: dict) -> None:
    if (git(source, "rev-parse", "--show-toplevel") != str(source)
            or git(source, "rev-parse", "HEAD") != row["source_commit"]
            or git(source, "rev-parse", "HEAD^{tree}") != row["source_tree"]):
        raise ValueError("IE2 checkout does not match the exact locked source and tree")
    if git(source, "status", "--porcelain", "--untracked-files=all"):
        raise ValueError("IE2 fixture checkout must remain clean")


def core_source(core: Path) -> str:
    with zipfile.ZipFile(core) as archive:
        if archive.testzip() is not None or len(archive.namelist()) != len(set(archive.namelist())):
            raise ValueError("Core JAR is corrupt or ambiguous")
        values = dict(line.split("=", 1) for line in archive.read("git.properties").decode().splitlines()
                      if "=" in line and not line.startswith("#"))
    source = values.get("git.source.commit", "")
    if not re.fullmatch(r"[0-9a-f]{40}", source) or source != values.get("git.commit.id"):
        raise ValueError("Core source provenance mismatch")
    return source


def verify_libraries(lock: dict, paths: dict[str, Path]) -> None:
    rows = lock.get("libraries")
    if (lock.get("schema") != 1 or lock.get("version") != KOTLIN_VERSION
            or not isinstance(rows, list) or len(rows) != 2
            or {row.get("name") for row in rows} != set(paths)):
        raise ValueError("The pinned IE2 harness requires exactly both Kotlin 2.3.21 libraries")
    classes = {"kotlin-stdlib": "kotlin/Unit.class",
               "kotlin-reflect": "kotlin/reflect/jvm/internal/ReflectionFactoryImpl.class"}
    for row in rows:
        name = row["name"]
        filename = name + "-" + KOTLIN_VERSION + ".jar"
        url = ("https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/" + name + "/"
               + KOTLIN_VERSION + "/" + filename)
        path = ordinary_path(paths[name])
        if (row.get("file") != filename or path.name != filename or row.get("url") != url
                or type(row.get("bytes")) is not int or path.stat().st_size != row["bytes"]
                or digest(path) != row.get("sha256")):
            raise ValueError("Kotlin library differs from the committed exact artifact pin: " + name)
        with zipfile.ZipFile(path) as archive:
            if archive.testzip() is not None or classes[name] not in archive.namelist():
                raise ValueError("Kotlin library ZIP/component mismatch: " + name)
            manifest = archive.read("META-INF/MANIFEST.MF").decode()
            if not re.search(r"(?m)^Implementation-Version: 2\.3\.21(?:-[^\r\n]+)?\r?$", manifest):
                raise ValueError("Kotlin library implementation version mismatch: " + name)


@dataclass(frozen=True)
class Inputs:
    repository: Path
    doctor: Path
    source: Path
    addon: Path
    work: Path
    java_home: Path
    libraries: dict[str, Path]
    row: dict
    core_commit: str
    baseline: dict
    hashes: dict[Path, str]


def prepare(args: argparse.Namespace, repository: Path = ROOT) -> Inputs:
    repository = ordinary_path(repository, directory=True)
    doctor = ordinary_path(args.doctor_runtime, directory=True)
    source = ordinary_path(args.ie2_source, directory=True)
    addon = ordinary_path(args.ie2_jar)
    # setup-java exposes installed toolchains through directory aliases. Resolve
    # that toolchain once; fixture, source and artifact paths remain unlinked.
    java_home = ordinary_path(args.java_home.resolve(strict=True), directory=True)
    for tool in ("java", "javac"):
        executable = ordinary_path(java_home / "bin" / tool)
        if not os.access(executable, os.X_OK):
            raise ValueError("Missing executable fixture JDK tool: " + tool)
    work = args.work_dir.absolute()
    if work.exists() or work.is_symlink():
        raise ValueError("IE2 runtime must be a new absent directory")
    parent = ordinary_path(work.parent, directory=True)
    if parent != doctor.parent or work.name in (".", ".."):
        raise ValueError("IE2 runtime must be a separate fresh sibling of the Doctor runtime")
    work = parent / work.name
    if source == doctor or source.is_relative_to(doctor) or doctor.is_relative_to(source):
        raise ValueError("IE2 source and Doctor runtime must be separate directories")

    configuration = repository / "compatibility"
    matrix_file = configuration / "sfl-addon-release-matrix.json"
    matrix = read_json(matrix_file)
    release_file = official.lock_path(matrix.get("bundle_revision"), configuration)
    runtime_file = configuration / "resource-pack-doctor-runtimes.json"
    libraries_file = configuration / "doctor-ie2-geo-libraries.json"
    rows = official.validate_local(matrix, read_json(release_file), require_complete=True)
    row = next(row for row in rows if row["repository"] == REPOSITORY)
    verify_checkout(source, row)
    official.verify_binary(addon.read_bytes(), row)
    selected = [runtime for runtime in read_json(runtime_file).get("runtimes", [])
                if runtime.get("ie2_geo_native") is True]
    if (len(selected) != 1 or selected[0].get("label") != RUNTIME_LABEL
            or args.runtime_label != RUNTIME_LABEL or selected[0].get("folia", False) is not False
            or selected[0].get("java") != "25"):
        raise ValueError("IE2 GEO admission requires the single pinned Paper 26.3/145 runtime")
    runtime = selected[0]
    libraries = {"kotlin-stdlib": ordinary_path(args.kotlin_stdlib),
                 "kotlin-reflect": ordinary_path(args.kotlin_reflect)}
    verify_libraries(read_json(libraries_file), libraries)

    core = ordinary_path(doctor / "plugins/Slimefun.jar")
    server = ordinary_path(doctor / "server.jar")
    if digest(server) != runtime.get("sha256"):
        raise ValueError("Doctor server differs from the selected pinned Paper artifact")
    commit = core_source(core)
    if git(repository, "rev-parse", "HEAD") != commit:
        raise ValueError("Doctor core source differs from the checked-out core candidate")
    proof = doctor / "plugins/ResourcePackDoctorProbe"
    registry_file = ordinary_path(proof / "identity-registry.json")
    evidence_file = ordinary_path(doctor / "evidence.json")
    baseline_file = ordinary_path(doctor / "identity-coverage.json")
    registry, evidence = read_json(registry_file), read_json(evidence_file)
    if registry.get("software") != "Paper" or registry.get("minecraft") != "26.3":
        raise ValueError("Doctor registry must identify the admitted Paper 26.3 runtime")
    if (evidence.get("folia_ownership_checks") is not False
            or evidence.get("connected_player_checks") is not bool(runtime.get("connected_players", False))):
        raise ValueError("Doctor evidence does not match the selected runtime scope")
    capture_paths = ([ordinary_path(proof / name) for name in coverage.CAPTURE_NAMES]
                     if evidence.get("connected_player_checks") is True else [])
    captures = {path.name: path.read_bytes() for path in capture_paths}
    baseline = coverage.attach_native_evidence(
        coverage.build_report(registry, commit, digest(core), digest(server)), evidence, captures)
    if baseline != read_json(baseline_file):
        raise ValueError("Original Doctor coverage does not match its exact registry and native evidence")
    output = doctor / "identity-coverage-ie2-geo.json"
    if output.exists() or output.is_symlink():
        raise ValueError("Refusing an existing integrated Doctor report")

    paths = [matrix_file, release_file, runtime_file, libraries_file,
             registry_file, evidence_file, baseline_file, core, server, addon,
             repository / "scripts/identity_coverage.py", *libraries.values(), *capture_paths]
    paths.extend(source / path for path in SOURCE_FILES)
    hashes = {ordinary_path(path): digest(path) for path in paths}
    return Inputs(repository, doctor, source, addon, work, java_home, libraries,
                  row, commit, baseline, hashes)


def recheck(inputs: Inputs) -> None:
    if any(digest(path) != expected for path, expected in inputs.hashes.items()):
        raise ValueError("Fixture input changed during native IE2 execution")
    verify_checkout(inputs.source, inputs.row)
    if git(inputs.repository, "rev-parse", "HEAD") != inputs.core_commit:
        raise ValueError("Core candidate checkout changed during native IE2 execution")


def historical_card_fixture(raw: bytes) -> bytes:
    """Correct only the locked synthetic pre-pack fixture, not the released addon.

    With v84 fresh defaults, template(id) already carries a numeric model.
    The old stale() fixture accidentally inherited that model, so the actual
    addon correctly refused to convert its carrier as uncustomized old stock.
    """
    blob = hashlib.sha1(b"blob " + str(len(raw)).encode("ascii") + b"\x00" + raw).hexdigest()
    if blob != HISTORICAL_CARD_BLOB:
        raise ValueError("Historical card fixture blob differs from the reviewed source")
    source = raw.decode("utf-8")
    before = (
        "        ItemStack item = template(id).withType(material);\n"
        "        ItemMeta meta = item.getItemMeta();\n"
        "        if (generic)"
    )
    after = (
        "        ItemStack item = template(id).withType(material);\n"
        "        ItemMeta meta = item.getItemMeta();\n"
        "        // Synthetic pre-pack fixture: do not inherit a fresh v84 model.\n"
        "        meta.setCustomModelDataComponent(null);\n"
        "        if (generic)"
    )
    old_write = (
        "        item.setItemMeta(meta);\n"
        "        return item;\n"
        "    }\n"
        "    private static void set("
    )
    new_write = (
        "        check(item.setItemMeta(meta), \"Historical fixture metadata accepted\");\n"
        "        check(item.getItemMeta().getCustomModelDataComponent().getFloats().isEmpty(),\n"
        "            \"Historical fixture must not inherit the current registered model\");\n"
        "        return item;\n"
        "    }\n"
        "    private static void set("
    )
    if source.count(before) != 1 or source.count(old_write) != 1:
        raise ValueError("Historical card fixture layout differs from the reviewed source")
    return source.replace(before, after, 1).replace(old_write, new_write, 1).encode("utf-8")



def card_runner_fixture(raw: bytes) -> bytes:
    """Apply the exact addon-owned flat-world runner correction to a staged copy."""
    blob = hashlib.sha1(b"blob " + str(len(raw)).encode("ascii") + b"\x00" + raw).hexdigest()
    if blob != CARD_RUNNER_ORIGINAL_BLOB:
        raise ValueError("Historical card runner blob differs from the reviewed source")
    source = raw.decode("utf-8")
    replacements = (
        ("def main() -> int:\n", CARD_RUNNER_HELPERS + "def main() -> int:\n"),
        ('        "level-type=minecraft:flat\\ngenerate-structures=false\\nview-distance=2\\nsimulation-distance=2\\n"\n',
         '        "level-type=minecraft:flat\\n"\n'
         '        f"generator-settings={FLAT_WORLD_SETTINGS}\\n"\n'
         '        "generate-structures=false\\nview-distance=2\\nsimulation-distance=2\\n"\n'),
        ('    result = plugins / "NativeMobCardRefreshProbe/results.txt"\n',
         '    verify_flat_world_log(runtime / "console.log")\n'
         '    result = plugins / "NativeMobCardRefreshProbe/results.txt"\n'),
    )
    for before, after in replacements:
        if source.count(before) != 1:
            raise ValueError("Historical card runner layout differs from the reviewed source")
        source = source.replace(before, after, 1)
    payload = source.encode("utf-8")
    executed = hashlib.sha1(b"blob " + str(len(payload)).encode("ascii") + b"\x00" + payload).hexdigest()
    if executed != CARD_RUNNER_FIXED_BLOB:
        raise ValueError("Corrected card runner differs from the pinned addon-owned donor")
    # The pinned donor fixes flat-world metadata but still permits two intentional
    # randomized GEO outputs. This test only proves normal uranium production;
    # never remove or relax the native assertion against unrelated stock.
    source = payload.decode("utf-8")
    changes = (
        ("def main() -> int:\n", CARD_RUNNER_GEO_HELPERS + "def main() -> int:\n"),
        ('    data = plugins / "InfinityExpansion2"\n    data.mkdir()\n',
         '    data = plugins / "InfinityExpansion2"\n    data.mkdir()\n'
         '    install_deterministic_geo_config(data, args.ie2)\n'),
    )
    for before, after in changes:
        if source.count(before) != 1:
            raise ValueError("Disposable GEO runner layout differs from reviewed addon donor")
        source = source.replace(before, after, 1)
    payload = source.encode("utf-8")
    executed = hashlib.sha1(b"blob " + str(len(payload)).encode("ascii") + b"\x00" + payload).hexdigest()
    if executed != CARD_RUNNER_DISPOSABLE_GEO_BLOB:
        raise ValueError("Deterministic GEO runner differs from reviewed fixture")
    return payload

def run_native_harness(inputs: Inputs, command: list[str]) -> None:
    # Preserve the exact official checkout and binary for every release row.
    # Only the historical Java test and its exact addon-owned world runner are overlaid.
    if inputs.row["source_commit"] != HISTORICAL_CARD_COMMIT:
        # IE2 2.0.27 imports storage_transport from the locked checkout.
        # Keep the import and child runners from creating untracked .pyc files.
        subprocess.run(command, check=True, env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"})
        return
    if digest(inputs.addon) != HISTORICAL_CARD_JAR_SHA:
        raise ValueError("Historical fixture overlay requires the exact published IE2 binary")
    with tempfile.TemporaryDirectory(prefix=".ie2-historical-fixture-", dir=inputs.work.parent) as temporary:
        staged = Path(temporary)
        hashes = {}
        for relative in SOURCE_FILES:
            source = ordinary_path(inputs.source / relative)
            raw = source.read_bytes()
            if hashlib.sha256(raw).hexdigest() != inputs.hashes[source]:
                raise ValueError("Historical harness input changed during staging")
            if relative == HISTORICAL_CARD_PATH:
                payload = historical_card_fixture(raw)
            elif relative == CARD_RUNNER_PATH:
                payload = card_runner_fixture(raw)
            else:
                payload = raw
            target = staged / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(payload)
            hashes[relative] = {"original_sha256": hashlib.sha256(raw).hexdigest(),
                                "executed_sha256": hashlib.sha256(payload).hexdigest()}
        changed = [name for name, values in hashes.items()
                   if values["original_sha256"] != values["executed_sha256"]]
        if set(changed) != {HISTORICAL_CARD_PATH, CARD_RUNNER_PATH} or len(changed) != 2:
            raise ValueError("Historical fixture overlay must change only its Java fixture and card runner")
        native_command = list(command)
        native_command[1] = str(staged / SOURCE_FILES[0])
        subprocess.run(native_command, check=True)
        recheck(inputs)
        if any(digest(staged / name) != values["executed_sha256"] for name, values in hashes.items()):
            raise ValueError("Staged historical fixture changed during execution")
        # Keep a separate provenance receipt; the GEO producer evidence still
        # refers to the unchanged original producer probe and actual addon JAR.
        with (inputs.work / "historical-card-fixture-overlay.json").open("x", encoding="utf-8") as receipt:
            json.dump({"schema": 1, "official_source_commit": HISTORICAL_CARD_COMMIT,
                       "official_addon_sha256": HISTORICAL_CARD_JAR_SHA,
                       "core_commit": inputs.core_commit,
                       "scope": "synthetic historical card fixture and disposable flat-world/GEO-option runner only",
                       "card_runner": {"path": CARD_RUNNER_PATH,
                                       "official_blob": CARD_RUNNER_ORIGINAL_BLOB,
                                       "reviewed_donor_commit": CARD_RUNNER_FIXED_COMMIT,
                                       "reviewed_donor_blob": CARD_RUNNER_FIXED_BLOB,
                                       "executed_blob": CARD_RUNNER_DISPOSABLE_GEO_BLOB,
                                       "geo_test_only_random_outputs_disabled": True},
                       "sources": hashes}, receipt, indent=2, sort_keys=True)
            receipt.write("\n")


def run_probe(args: argparse.Namespace, repository: Path = ROOT) -> dict:
    inputs = prepare(args, repository)
    core, server = inputs.doctor / "plugins/Slimefun.jar", inputs.doctor / "server.jar"
    command = [sys.executable, str(inputs.source / SOURCE_FILES[0]),
               "--runtime", str(inputs.work), "--paper-source", str(inputs.doctor),
               "--core", str(core), "--ie2", str(inputs.addon),
               "--java-home", str(inputs.java_home),
               "--kotlin-stdlib", str(inputs.libraries["kotlin-stdlib"]),
               "--kotlin-reflect", str(inputs.libraries["kotlin-reflect"]), "--timeout", "300"]
    run_native_harness(inputs, command)
    recheck(inputs)
    installed = [("server.jar", server), ("plugins/Slimefun.jar", core),
                 ("plugins/InfinityExpansion2.jar", inputs.addon)]
    installed.extend(("libraries/org/jetbrains/kotlin/" + name + "/" + KOTLIN_VERSION + "/" + path.name, path)
                     for name, path in inputs.libraries.items())
    for relative, original in installed:
        if digest(inputs.work / relative) != inputs.hashes[original]:
            raise ValueError("IE2 completed with a different installed runtime artifact: " + relative)
    evidence = ordinary_path(inputs.work / "release-runtime-evidence.json")
    capture = ordinary_path(inputs.work / "plugins/NativeModernizationProbe/native-geo-uranium.bin")
    probe = inputs.source / "scripts/runtime/release/NativeModernizationProbe.java"
    expected = coverage.attach_ie2_geo_evidence(
        inputs.baseline, read_json(evidence), capture.read_bytes(), inputs.addon.read_bytes(), probe.read_bytes())
    if sum(case.get("case") == CASE for case in expected["actual_cases"]) != 1:
        raise ValueError("IE2 integration must append exactly one source-specific producer case")
    producer_hashes = {path: digest(path) for path in (evidence, capture)}
    with tempfile.TemporaryDirectory(prefix=".ie2-coverage-", dir=inputs.doctor) as temporary:
        staged = Path(temporary) / "identity-coverage-ie2-geo.json"
        command = [sys.executable, str(inputs.repository / "scripts/identity_coverage.py"),
                   "--registry", str(inputs.doctor / "plugins/ResourcePackDoctorProbe/identity-registry.json"),
                   "--core", str(core), "--server", str(server), "--output", str(staged),
                   "--native-evidence", str(inputs.doctor / "evidence.json"),
                   "--captures-dir", str(inputs.doctor / "plugins/ResourcePackDoctorProbe"),
                   "--ie2-geo-evidence", str(evidence), "--ie2-geo-capture", str(capture),
                   "--ie2-geo-addon-jar", str(inputs.addon), "--ie2-geo-probe-source", str(probe)]
        subprocess.run(command, check=True)
        if read_json(staged) != expected:
            raise ValueError("Integrated coverage differs from the strict additive importer result")
        recheck(inputs)
        if any(digest(path) != value for path, value in producer_hashes.items()):
            raise ValueError("Native IE2 producer evidence changed during coverage import")
        # A hard link publishes the complete file atomically and refuses a competing/stale report.
        os.link(staged, inputs.doctor / "identity-coverage-ie2-geo.json")
    return expected


def main(argv: list[str] | None = None, *, repository: Path = ROOT) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("doctor-runtime", "ie2-source", "ie2-jar", "work-dir", "java-home",
                 "kotlin-stdlib", "kotlin-reflect"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--runtime-label", required=True)
    args = parser.parse_args(argv)
    try:
        report = run_probe(args, repository)
    except (OSError, ValueError, KeyError, TypeError, StopIteration,
            subprocess.CalledProcessError, zipfile.BadZipFile) as failure:
        print("Doctor IE2 GEO integration failed: " + str(failure), file=sys.stderr)
        return 1
    print("Doctor IE2 GEO integration PASS: one actual producer/restart case; "
          + str(report["counts"]["UNTESTED"]) + " broad producer combinations remain UNTESTED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
