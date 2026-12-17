#!/usr/bin/env python3
"""Prime pinned Maven build and test plugins once per workflow.

Only Central-resolved dependency files from a new isolated repository are
shared. No addon, candidate core, Maven settings, or prior-run cache is shared.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

if __package__:
    from .compile_addon_paper_26_3 import MAVEN_INSTALL_GOAL, stream_maven_command
    from .maven_jacoco_seed import verify_jacoco_run
else:
    from compile_addon_paper_26_3 import MAVEN_INSTALL_GOAL, stream_maven_command
    from maven_jacoco_seed import verify_jacoco_run

PLUGIN = "org/apache/maven/plugins/maven-install-plugin/3.1.4/maven-install-plugin-3.1.4"
RESOURCES_PLUGIN = "org/apache/maven/plugins/maven-resources-plugin/3.5.0/maven-resources-plugin-3.5.0"
RESOURCES_GOAL = "org.apache.maven.plugins:maven-resources-plugin:3.5.0:resources"
COMPILER_PLUGIN = "org/apache/maven/plugins/maven-compiler-plugin/3.16.0/maven-compiler-plugin-3.16.0"
COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.16.0:compile"
TEST_COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.16.0:testCompile"
ADDON_COMPILER_PLUGIN = "org/apache/maven/plugins/maven-compiler-plugin/3.15.0/maven-compiler-plugin-3.15.0"
ADDON_COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.15.0:compile"
ALCHIMIA_COMPILER_PLUGIN = "org/apache/maven/plugins/maven-compiler-plugin/3.14.1/maven-compiler-plugin-3.14.1"
ALCHIMIA_COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.14.1:compile"
CRYSTAMAE_COMPILER_PLUGIN = "org/apache/maven/plugins/maven-compiler-plugin/3.13.0/maven-compiler-plugin-3.13.0"
CRYSTAMAE_COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.13.0:compile"
JAR_PLUGIN = "org/apache/maven/plugins/maven-jar-plugin/3.5.1/maven-jar-plugin-3.5.1"
JAR_GOAL = "org.apache.maven.plugins:maven-jar-plugin:3.5.1:jar"
HOTBAR_JAR_PLUGIN = "org/apache/maven/plugins/maven-jar-plugin/3.5.0/maven-jar-plugin-3.5.0"
HOTBAR_JAR_GOAL = "org.apache.maven.plugins:maven-jar-plugin:3.5.0:jar"
RELICS_COMPILER_PLUGIN = "org/apache/maven/plugins/maven-compiler-plugin/3.14.0/maven-compiler-plugin-3.14.0"
RELICS_COMPILER_GOAL = "org.apache.maven.plugins:maven-compiler-plugin:3.14.0:compile"
RELICS_SHADE_PLUGIN = "org/apache/maven/plugins/maven-shade-plugin/3.6.0/maven-shade-plugin-3.6.0"
RELICS_SHADE_GOAL = "org.apache.maven.plugins:maven-shade-plugin:3.6.0:shade"
EXOTIC_EXEC_PLUGIN = "org/codehaus/mojo/exec-maven-plugin/3.6.2/exec-maven-plugin-3.6.2"
EXOTIC_EXEC_GOAL = "org.codehaus.mojo:exec-maven-plugin:3.6.2:exec"
ANTRUN_PLUGIN = "org/apache/maven/plugins/maven-antrun-plugin/3.1.0/maven-antrun-plugin-3.1.0"
ANTRUN_GOAL = "org.apache.maven.plugins:maven-antrun-plugin:3.1.0:run"
SUREFIRE_PLUGIN = "org/apache/maven/plugins/maven-surefire-plugin/3.6.1/maven-surefire-plugin-3.6.1"
SUREFIRE_GOAL = "org.apache.maven.plugins:maven-surefire-plugin:3.6.1:test"
ENFORCER_PLUGIN = "org/apache/maven/plugins/maven-enforcer-plugin/3.6.2/maven-enforcer-plugin-3.6.2"
ENFORCER_GOAL = "org.apache.maven.plugins:maven-enforcer-plugin:3.6.2:enforce"
HOTBAR_SUREFIRE_PLUGIN = "org/apache/maven/plugins/maven-surefire-plugin/3.5.4/maven-surefire-plugin-3.5.4"
HOTBAR_SUREFIRE_GOAL = "org.apache.maven.plugins:maven-surefire-plugin:3.5.4:test"
FOXY_SUREFIRE_PLUGIN = "org/apache/maven/plugins/maven-surefire-plugin/3.5.2/maven-surefire-plugin-3.5.2"
FOXY_SUREFIRE_GOAL = "org.apache.maven.plugins:maven-surefire-plugin:3.5.2:test"
CRYSTAMAE_ENFORCER_PLUGIN = "org/apache/maven/plugins/maven-enforcer-plugin/3.5.0/maven-enforcer-plugin-3.5.0"
CRYSTAMAE_ENFORCER_GOAL = "org.apache.maven.plugins:maven-enforcer-plugin:3.5.0:enforce"
ENFORCER_REJECTION = "SFL Enforcer rejected invalid seed proof"
SHADE_PLUGIN = "org/apache/maven/plugins/maven-shade-plugin/3.6.2/maven-shade-plugin-3.6.2"
SHADE_GOAL = "org.apache.maven.plugins:maven-shade-plugin:3.6.2:shade"
JACOCO_PLUGIN = "org/jacoco/jacoco-maven-plugin/0.8.13/jacoco-maven-plugin-0.8.13"
JACOCO_AGENT_GOAL = "org.jacoco:jacoco-maven-plugin:0.8.13:prepare-agent"
JACOCO_REPORT_GOAL = "org.jacoco:jacoco-maven-plugin:0.8.13:report"
TEST_DEPENDENCY = "junit:junit:4.13.2"
TEST_ARTIFACT = "junit/junit/4.13.2/junit-4.13.2"
MAX_FILES = 4096
MAX_BYTES = 256 * 1024 * 1024
CENTRAL = "https://repo.maven.apache.org/maven2/"
# Maven 3.10.2 bundles Resolver 2.0.26. Its nid_hurl key is the repository
# id plus the SHA-1 of the repository URL, excluding the trailing slash here.
CENTRAL_RESOLVER_KEY = "central-" + hashlib.sha1(CENTRAL.rstrip("/").encode("ascii"), usedforsecurity=False).hexdigest()
MAX_MEMBER_BYTES = 64 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def files_in(repo):
    require(repo.is_dir() and not repo.is_symlink(), "Invalid seed repository")
    for path in sorted(repo.rglob("*")):
        require(not path.is_symlink(), "Symlink in seed repository")
        if not path.is_dir():
            require(path.is_file(), "Nonregular file in seed repository")
            yield path


def inventory(repo):
    """Validate and hash the seed payload, not a mutable Maven cache."""
    entries = {}
    total = 0
    for path in files_in(repo):
        rel = path.relative_to(repo).as_posix()
        require(not rel.startswith(("sfl/", "com/github/slimefun/", "com/github/wickidcow/")),
                "Local fixture or candidate artifact in seed")
        require(path.suffix in (".jar", ".pom") or path.name == "_remote.repositories",
                "Unexpected Maven dependency seed member: " + rel)
        total += path.stat().st_size
        require(len(entries) < MAX_FILES and total <= MAX_BYTES, "Dependency seed exceeds bound")
        entries[rel] = {"size": path.stat().st_size, "sha256": digest(path)}
        if path.name == "_remote.repositories":
            lines = [line for line in path.read_text(encoding="utf-8").splitlines()
                     if line.strip() and not line.startswith("#")]
            require(bool(lines), "Empty Central origin marker")
            for line in lines:
                name, separator, origin = line.partition(">")
                require(separator and origin == "central=" and "/" not in name
                        and "\\" not in name and name.endswith((".jar", ".pom"))
                        and (path.parent / name).is_file(),
                        "Non-Central or invalid dependency origin marker")
        else:
            marker = path.parent / "_remote.repositories"
            require(marker.is_file() and not marker.is_symlink()
                    and path.name + ">central=" in marker.read_text(encoding="utf-8").splitlines(),
                    "Missing Central origin marker for " + rel)
    require(PLUGIN + ".jar" in entries and PLUGIN + ".pom" in entries,
            "Pinned Maven install plugin not in seed")
    require(RESOURCES_PLUGIN + ".jar" in entries and RESOURCES_PLUGIN + ".pom" in entries,
            "Pinned Maven resources plugin not in seed")
    require(COMPILER_PLUGIN + ".jar" in entries and COMPILER_PLUGIN + ".pom" in entries,
            "Pinned Maven compiler plugin not in seed")
    require(ADDON_COMPILER_PLUGIN + ".jar" in entries and ADDON_COMPILER_PLUGIN + ".pom" in entries,
            "Pinned Maven addon compiler plugin not in seed")
    require(ALCHIMIA_COMPILER_PLUGIN + ".jar" in entries and ALCHIMIA_COMPILER_PLUGIN + ".pom" in entries,
            "Pinned Maven AlchimiaVitae compiler plugin not in seed")
    require(JAR_PLUGIN + ".jar" in entries and JAR_PLUGIN + ".pom" in entries,
            "Pinned Maven JAR plugin not in seed")
    for plugin, label in ((HOTBAR_JAR_PLUGIN, "HotbarPets JAR"),
                          (RELICS_COMPILER_PLUGIN, "RelicsOfCthonia compiler"),
                          (CRYSTAMAE_COMPILER_PLUGIN, "CrystamaeHistoria compiler"),
                          (RELICS_SHADE_PLUGIN, "RelicsOfCthonia Shade"),
                          (EXOTIC_EXEC_PLUGIN, "ExoticGarden Exec")):
        require(plugin + ".jar" in entries and plugin + ".pom" in entries,
                f"Pinned Maven {label} plugin not in seed")
    require(ANTRUN_PLUGIN + ".jar" in entries and ANTRUN_PLUGIN + ".pom" in entries,
            "Pinned Maven antrun plugin not in seed")
    require(SUREFIRE_PLUGIN + ".jar" in entries and SUREFIRE_PLUGIN + ".pom" in entries,
            "Pinned Maven Surefire plugin not in seed")
    require(ENFORCER_PLUGIN + ".jar" in entries and ENFORCER_PLUGIN + ".pom" in entries,
            "Pinned Maven Enforcer plugin not in seed")
    require(HOTBAR_SUREFIRE_PLUGIN + ".jar" in entries and HOTBAR_SUREFIRE_PLUGIN + ".pom" in entries,
            "Pinned Maven HotbarPets Surefire plugin not in seed")
    require(FOXY_SUREFIRE_PLUGIN + ".jar" in entries and FOXY_SUREFIRE_PLUGIN + ".pom" in entries,
            "Pinned Maven FoxyMachines Surefire plugin not in seed")
    require(CRYSTAMAE_ENFORCER_PLUGIN + ".jar" in entries and CRYSTAMAE_ENFORCER_PLUGIN + ".pom" in entries,
            "Pinned Maven CrystamaeHistoria Enforcer plugin not in seed")
    require(SHADE_PLUGIN + ".jar" in entries and SHADE_PLUGIN + ".pom" in entries,
            "Pinned Maven Shade plugin not in seed")
    require(JACOCO_PLUGIN + ".jar" in entries and JACOCO_PLUGIN + ".pom" in entries,
            "Pinned Maven JaCoCo plugin not in seed")
    require(TEST_ARTIFACT + ".jar" in entries and TEST_ARTIFACT + ".pom" in entries,
            "Pinned JUnit test dependency not in seed")
    return entries


def validate_central_member(path, rel):
    require(all(re.fullmatch(r"[A-Za-z0-9_.+-]+", part) and part not in (".", "..")
                for part in rel.parts), "Unsafe Central dependency coordinate")
    require(path.stat().st_size <= MAX_MEMBER_BYTES, "Central member exceeds bound")


def verify_central_bytes(path, rel):
    """Independently establish Central origin when Maven's tracker is absent.

    Some Maven resolver paths, including parent POM resolution, do not leave
    an ordinary Central marker. Never manufacture one from that absence alone.
    Fetch the exact immutable coordinate from the official HTTPS repository,
    reject redirects, and compare its bytes before creating a seed marker.
    """
    relative = rel.as_posix()
    validate_central_member(path, rel)
    url = CENTRAL + relative
    request = urllib.request.Request(url, headers={"User-Agent": "Slimefun-Legacy-CI"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=45) as response:
                require(response.geturl() == url, "Unexpected Central redirect")
                data = response.read(MAX_MEMBER_BYTES + 1)
            break
        except urllib.error.HTTPError as error:
            if error.code not in (429, 502, 503, 504) or attempt == 2:
                raise
            time.sleep(10 * (attempt + 1))
    require(len(data) <= MAX_MEMBER_BYTES and data == path.read_bytes(),
            "Independent Central bytes differ: " + relative)
    print("Independently verified Central bytes for " + relative, flush=True)


def has_url_keyed_central_origin(path, rel, lines):
    """Recognize only the exact Central URL marker in the isolated strict-checksum Maven build."""
    prefix = path.name + ">"
    if [line for line in lines if line.startswith(prefix)] != [prefix + CENTRAL_RESOLVER_KEY + "="]:
        return False
    # Require Maven's corresponding checksum too. SHA-1 is the resolver's
    # format here. The published inventory still uses SHA-256 for every file.
    checksum = path.with_name(path.name + ".sha1")
    require(not checksum.is_symlink(), "Symlink Maven checksum")
    if not checksum.is_file() or checksum.stat().st_size != 40:
        return False
    validate_central_member(path, rel)
    actual = hashlib.sha1(path.read_bytes(), usedforsecurity=False).hexdigest()
    return checksum.read_bytes() == actual.encode("ascii")


def build_seed(raw_repo, seed_repo):
    """Copy only regular jar/pom files with exact Central origin evidence."""
    for path in files_in(raw_repo):
        if path.suffix not in (".jar", ".pom"):
            continue
        rel = path.relative_to(raw_repo)
        # The synthetic artifact installed to resolve the plugin is never shipped.
        if rel.parts[0] == "sfl":
            continue
        marker = path.parent / "_remote.repositories"
        require(not marker.is_symlink(), "Symlink origin marker")
        lines = marker.read_text(encoding="utf-8").splitlines() if marker.is_file() else []
        origins = [line for line in lines if line.startswith(path.name + ">")]
        if origins != [path.name + ">central="] and not has_url_keyed_central_origin(path, rel, origins):
            # Absent or unrecognized provenance still requires an independent
            # byte-for-byte comparison with the exact HTTPS Central coordinate.
            verify_central_bytes(path, rel)
        target = seed_repo / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open("xb") as output, path.open("rb") as original:
            shutil.copyfileobj(original, output)
        with (target.parent / "_remote.repositories").open("a", encoding="utf-8") as origin:
            origin.write(path.name + ">central=\n")
    return inventory(seed_repo)


def verify_jar_run(work):
    """Require a real archive with the freshly compiled class and resource."""
    packaged = work / "target/bootstrap-1.jar"
    compiled = work / "target/classes/Bootstrap.class"
    require(compiled.is_file() and compiled.read_bytes()[:4] == b"\xca\xfe\xba\xbe",
            "Maven JAR fixture was not compiled")
    require(packaged.is_file() and zipfile.is_zipfile(packaged), "Maven JAR fixture was not packaged")
    with zipfile.ZipFile(packaged) as archive:
        require(archive.testzip() is None, "Maven JAR fixture has corrupt entries")
        for name, source in (("Bootstrap.class", compiled),
                             ("bootstrap.txt", work / "src/main/resources/bootstrap.txt")):
            require(source.is_file() and archive.namelist().count(name) == 1
                    and archive.read(name) == source.read_bytes(),
                    "Maven JAR fixture contents differ: " + name)


def verify_surefire_run(work):
    """Require a compiled, executed test, not a successful no-tests invocation."""
    compiled = work / "target/test-classes/SurefireBootstrapTest.class"
    require(compiled.is_file() and compiled.read_bytes()[:4] == b"\xca\xfe\xba\xbe",
            "Maven Surefire test fixture was not compiled")
    proof = work / "target/surefire-proof.txt"
    require(proof.is_file() and proof.read_text(encoding="utf-8") == "SFL Surefire seed proof\n",
            "Maven Surefire test fixture did not write its proof")
    report = work / "target/surefire-reports/TEST-SurefireBootstrapTest.xml"
    require(report.is_file(), "Maven Surefire test report is missing")
    suite = ET.parse(report).getroot()
    require(suite.tag == "testsuite" and suite.get("name") == "SurefireBootstrapTest"
            and all(suite.get(key) == value for key, value in
                    {"tests": "1", "failures": "0", "errors": "0", "skipped": "0"}.items()),
            "Maven Surefire must execute exactly one passing test")
    tests = suite.findall("testcase")
    require(len(tests) == 1 and tests[0].get("classname") == "SurefireBootstrapTest"
            and tests[0].get("name") == "runsPinnedProvider"
            and not any(tests[0].find(tag) is not None for tag in ("failure", "error", "skipped")),
            "Maven Surefire test case did not pass")


def verify_enforcer_run(accepted_code, accepted_log, rejected_code, rejected_log):
    """Require actual rule acceptance and the intended negative-control refusal."""
    rule = "org.apache.maven.enforcer.rules.property.RequireProperty"
    require(accepted_code == 0 and f"Rule 0: {rule} passed" in accepted_log
            and "BUILD SUCCESS" in accepted_log,
            "Maven Enforcer fixture did not accept the valid property")
    require(rejected_code == 1 and f"Rule 0: {rule} failed with message:" in rejected_log
            and ENFORCER_REJECTION in rejected_log and "BUILD FAILURE" in rejected_log,
            "Maven Enforcer fixture did not reject the invalid property")


def run_enforcer_proof(command, work, output, label, offline=False):
    """Exercise the same pinned rule twice without retrying an intended refusal."""
    valid_property = "-Dslimefun.seed.proof=verified"
    require(command.count(valid_property) == 1, "Unexpected Enforcer property argument")
    retry_options = {"max_attempts": 1} if offline else {}
    with (output / f"enforcer-{label}.log").open("w+", encoding="utf-8") as log:
        accepted_code = stream_maven_command(command, cwd=work, env=dict(os.environ), log=log,
                                             **retry_options)
        log.seek(0)
        accepted_log = log.read()
    # A download or configuration failure cannot qualify the refusal control.
    require(accepted_code == 0, "Pinned Maven Enforcer plugin execution failed")
    rejected = ["-Dslimefun.seed.proof=rejected" if part == valid_property else part for part in command]
    with (output / f"enforcer-{label}-rejected.log").open("w+", encoding="utf-8") as log:
        rejected_code = stream_maven_command(rejected, cwd=work, env=dict(os.environ), log=log,
                                             max_attempts=1)
        log.seek(0)
        rejected_log = log.read()
    verify_enforcer_run(accepted_code, accepted_log, rejected_code, rejected_log)


def verify_shade_run(work, repo):
    """Require freshly packaged application bytes and a real shaded dependency."""
    verify_jar_run(work)
    shaded = work / "target/bootstrap-shaded.jar"
    dependency = repo / (TEST_ARTIFACT + ".jar")
    require(shaded.is_file() and zipfile.is_zipfile(shaded), "Maven Shade fixture was not packaged")
    require(dependency.is_file() and zipfile.is_zipfile(dependency), "Maven Shade dependency is missing")
    with zipfile.ZipFile(shaded) as archive, zipfile.ZipFile(dependency) as original:
        require(archive.testzip() is None and original.testzip() is None,
                "Maven Shade fixture or dependency has corrupt entries")
        names = archive.namelist()
        require(len(names) == len(set(names)), "Maven Shade fixture has duplicate entries")
        for name, source in (("Bootstrap.class", work / "target/classes/Bootstrap.class"),
                             ("bootstrap.txt", work / "src/main/resources/bootstrap.txt")):
            require(names.count(name) == 1 and archive.read(name) == source.read_bytes(),
                    "Maven Shade application contents differ: " + name)
        for name in ("org/junit/Assert.class", "LICENSE-junit.txt"):
            require(names.count(name) == original.namelist().count(name) == 1
                    and archive.read(name) == original.read(name),
                    "Maven Shade dependency contents differ: " + name)
            if name.endswith(".class"):
                require(original.read(name)[:4] == b"\xca\xfe\xba\xbe",
                        "Maven Shade dependency class is invalid")


def prove_addon_compilers(install_command, output):
    """Compile in a new project per pin and phase so no earlier output can satisfy the proof."""
    base = install_command[:install_command.index(MAVEN_INSTALL_GOAL)]
    pom_index = base.index("-f") + 1
    pom = Path(base[pom_index])
    offline = "-o" in base
    phase = "offline" if offline else "bootstrap"
    # HotbarPets, AlchimiaVitae and CrystamaeHistoria pin different compilers from Maven 3.10.2.
    for name, goal in (("addon-compiler", ADDON_COMPILER_GOAL),
                       ("alchimia-compiler", ALCHIMIA_COMPILER_GOAL),
                       ("crystamae-compiler", CRYSTAMAE_COMPILER_GOAL)):
        project = pom.parent / f"{name}-{phase}"
        project.mkdir()
        shutil.copyfile(pom, project / "pom.xml")
        source = project / "src/main/java/AddonBootstrap.java"
        source.parent.mkdir(parents=True)
        source.write_text("final class AddonBootstrap {}\n", encoding="utf-8")
        command = base + ["-Dmaven.compiler.release=21", goal]
        command[pom_index] = str(project / "pom.xml")
        options = {"max_attempts": 1} if offline else {}
        with (output / f"{name}-{phase}.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(command, cwd=project, env=dict(os.environ), log=log, **options)
        compiled = project / "target/classes/AddonBootstrap.class"
        require(code == 0 and compiled.is_file() and compiled.read_bytes()[:8] == b"\xca\xfe\xba\xbe\x00\x00\x00\x41",
                f"Maven {goal} failed to produce Java 21 bytecode during {phase}")


def write_enforcer_pom(path, original_pom, goal):
    version = goal.split(":")[2]
    path.write_text(original_pom.replace("</project>",
        '<build><plugins><plugin><groupId>org.apache.maven.plugins</groupId>'
        f'<artifactId>maven-enforcer-plugin</artifactId><version>{version}</version>'
        '<configuration><fail>true</fail><rules><requireProperty>'
        '<property>slimefun.seed.proof</property><regex>verified</regex>'
        f'<regexMessage>{ENFORCER_REJECTION}</regexMessage>'
        '</requireProperty></rules></configuration></plugin></plugins></build></project>'),
        encoding="utf-8")


def prove_addon_test_plugins(install_command, output, original_pom):
    """Exercise the versions pinned by HotbarPets and CrystamaeHistoria in fresh projects."""
    base = install_command[:install_command.index(MAVEN_INSTALL_GOAL)]
    pom_index = base.index("-f") + 1
    pom = Path(base[pom_index])
    offline = "-o" in base
    phase = "offline" if offline else "bootstrap"

    # Keep the existing Surefire fixture intact for the default plugin and JaCoCo.
    hotbar = pom.parent / f"hotbar-surefire-{phase}"
    source = Path("src/test/java/SurefireBootstrapTest.java")
    (hotbar / source.parent).mkdir(parents=True)
    shutil.copyfile(pom.parent / source, hotbar / source)
    shutil.copyfile(pom, hotbar / "pom.xml")
    command = base + ["-Dmaven.compiler.release=21", "-DfailIfNoTests=true",
                      TEST_COMPILER_GOAL, HOTBAR_SUREFIRE_GOAL]
    command[pom_index] = str(hotbar / "pom.xml")
    options = {"max_attempts": 1} if offline else {}
    with (output / f"hotbar-surefire-{phase}.log").open("w+", encoding="utf-8") as log:
        code = stream_maven_command(command, cwd=hotbar, env=dict(os.environ), log=log, **options)
    require(code == 0, f"HotbarPets Surefire plugin failed during {phase}")
    verify_surefire_run(hotbar)

    foxy = pom.parent / f"foxy-surefire-{phase}"
    (foxy / source.parent).mkdir(parents=True)
    shutil.copyfile(pom.parent / source, foxy / source)
    shutil.copyfile(pom, foxy / "pom.xml")
    command = base + ["-Dmaven.compiler.release=21", "-DfailIfNoTests=true",
                      TEST_COMPILER_GOAL, FOXY_SUREFIRE_GOAL]
    command[pom_index] = str(foxy / "pom.xml")
    with (output / f"foxy-surefire-{phase}.log").open("w+", encoding="utf-8") as log:
        code = stream_maven_command(command, cwd=foxy, env=dict(os.environ), log=log, **options)
    require(code == 0, f"FoxyMachines Surefire plugin failed during {phase}")
    verify_surefire_run(foxy)

    crystamae = pom.parent / f"crystamae-enforcer-{phase}"
    crystamae.mkdir()
    write_enforcer_pom(crystamae / "pom.xml", original_pom, CRYSTAMAE_ENFORCER_GOAL)
    command = base + ["-Dslimefun.seed.proof=verified", CRYSTAMAE_ENFORCER_GOAL]
    command[pom_index] = str(crystamae / "pom.xml")
    run_enforcer_proof(command, crystamae, output, f"crystamae-{phase}", offline=offline)


def write_shade_pom(path, original_pom, shade_goal, extra_plugin=""):
    test_group, test_artifact, test_version = TEST_DEPENDENCY.split(":")
    version = shade_goal.split(":")[2]
    path.write_text(original_pom.replace("</project>",
        f'<dependencies><dependency><groupId>{test_group}</groupId>'
        f'<artifactId>{test_artifact}</artifactId><version>{test_version}</version>'
        f'</dependency></dependencies><build><plugins>{extra_plugin}<plugin>'
        '<groupId>org.apache.maven.plugins</groupId><artifactId>maven-shade-plugin</artifactId>'
        f'<version>{version}</version><configuration>'
        '<outputFile>${project.build.directory}/bootstrap-shaded.jar</outputFile>'
        '</configuration></plugin></plugins></build></project>'), encoding="utf-8")


def prove_addon_package(install_command, output, original_pom, repo):
    """Run the missing ExoticGarden, RelicsOfCthonia and HotbarPets goals on synthetic files only."""
    base = install_command[:install_command.index(MAVEN_INSTALL_GOAL)]
    pom_index = base.index("-f") + 1
    offline = "-o" in base
    phase = "offline" if offline else "bootstrap"
    project = Path(base[pom_index]).parent / f"addon-package-{phase}"
    project.mkdir()
    pom = project / "pom.xml"
    version = EXOTIC_EXEC_GOAL.split(":")[2]
    exec_plugin = (
        '<plugin><groupId>org.codehaus.mojo</groupId><artifactId>exec-maven-plugin</artifactId>'
        f'<version>{version}</version><configuration><executable>python3</executable><arguments>'
        '<argument>-I</argument><argument>${project.basedir}/generate.py</argument>'
        '</arguments></configuration></plugin>')
    write_shade_pom(pom, original_pom, RELICS_SHADE_GOAL, exec_plugin)
    # A metadata-only fetch or a skipped exec goal must fail even if a JAR is produced.
    java = project / "src/main/java/Bootstrap.java"
    java.parent.mkdir(parents=True)
    content = f'final class Bootstrap {{ static final String PHASE = "{phase}"; }}\n'
    (project / "generate.py").write_text(
        'from pathlib import Path\n'
        f'Path("src/main/java/Bootstrap.java").write_text({content!r}, encoding="utf-8")\n',
        encoding="utf-8")
    resource = project / "src/main/resources/bootstrap.txt"
    resource.parent.mkdir(parents=True)
    resource.write_text(phase + "\n", encoding="utf-8")
    command = base + ["-Dmaven.compiler.release=21", EXOTIC_EXEC_GOAL, RESOURCES_GOAL,
                      RELICS_COMPILER_GOAL, HOTBAR_JAR_GOAL, RELICS_SHADE_GOAL]
    command[pom_index] = str(pom)
    options = {"max_attempts": 1} if offline else {}
    with (output / f"addon-package-{phase}.log").open("w+", encoding="utf-8") as log:
        code = stream_maven_command(command, cwd=project, env=dict(os.environ), log=log, **options)
    require(code == 0, f"Addon packaging failed during {phase}")
    require(java.is_file() and java.read_text(encoding="utf-8") == content,
            f"ExoticGarden Exec did not generate the expected source during {phase}")
    compiled = project / "target/classes/Bootstrap.class"
    require(compiled.is_file() and compiled.read_bytes()[:8] == b"\xca\xfe\xba\xbe\x00\x00\x00\x41",
            f"RelicsOfCthonia compiler did not produce Java 21 bytecode during {phase}")
    verify_shade_run(project, repo)


def prime(output):
    output.mkdir(parents=True, exist_ok=False)
    repo = output / "repository"
    repo.mkdir()
    with tempfile.TemporaryDirectory() as raw:
        work = Path(raw)
        local = work / "m2"
        local.mkdir()
        pom = work / "pom.xml"
        pom.write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0">'
            '<modelVersion>4.0.0</modelVersion><groupId>sfl.ci</groupId>'
            '<artifactId>bootstrap</artifactId><version>1</version></project>\n',
            encoding="utf-8")
        settings = work / "settings.xml"
        settings.write_text('<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"/>\n',
                            encoding="utf-8")
        fixture = work / "probe.jar"
        with zipfile.ZipFile(fixture, "w") as archive:
            archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n")
        command = ["mvn", "-B", "-C", "-ntp", "-s", str(settings), "-gs", str(settings),
                   "-f", str(pom), "-Dmaven.repo.local=" + str(local),
                   MAVEN_INSTALL_GOAL, "-Dfile=" + str(fixture),
                   "-DgroupId=sfl.ci.install.bootstrap", "-DartifactId=probe",
                   "-Dversion=1", "-Dpackaging=jar", "-DgeneratePom=true"]
        with (output / "bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0, "Pinned Maven plugin bootstrap failed")
        require((local / "sfl/ci/install/bootstrap/probe/1/probe-1.jar").is_file(),
                "Expected synthetic install did not complete")
        # Prime the exact resources plugin used by Maven 3.10.2 in the failed
        # ElectricSpawners lane. Execute a real resource copy, not merely a POM fetch.
        resources = work / "src/main/resources"
        resources.mkdir(parents=True)
        content = b"Slimefun CI dependency closure\n"
        (resources / "bootstrap.txt").write_bytes(content)
        copied = work / "target/classes/bootstrap.txt"
        resources_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [RESOURCES_GOAL]
        with (output / "resources-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(resources_command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0 and copied.is_file() and copied.read_bytes() == content,
                "Pinned Maven resources plugin bootstrap failed")
        # The BetterFarming lane subsequently hit Central 429 on this exact
        # compiler plugin POM. Prove a real, dependency-free Java compilation.
        java = work / "src/main/java/Bootstrap.java"
        java.parent.mkdir(parents=True)
        java.write_text("final class Bootstrap {}\n", encoding="utf-8")
        compiled = work / "target/classes/Bootstrap.class"
        compiler_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [
            "-Dmaven.compiler.release=21", COMPILER_GOAL]
        with (output / "compiler-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(compiler_command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0 and compiled.is_file() and compiled.read_bytes()[:4] == b"\xca\xfe\xba\xbe",
                "Pinned Maven compiler plugin bootstrap failed")
        prove_addon_compilers(command, output)
        # LiteXpansion's Maven 3.10.2 lifecycle requested JAR 3.5.1 and hit
        # Central 429. Package and inspect real class/resource bytes.
        jar_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [JAR_GOAL]
        with (output / "jar-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(jar_command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0, "Pinned Maven JAR plugin bootstrap failed")
        verify_jar_run(work)
        # MilitaryArsenal's next failure was Central 429 resolving antrun 3.1.0.
        # Exercise a real Ant target in the disposable project, not a metadata fetch.
        synthetic_target = '<build><plugins><plugin><groupId>org.apache.maven.plugins</groupId>' \
            '<artifactId>maven-antrun-plugin</artifactId><version>3.1.0</version>' \
            '<configuration><target><mkdir dir="${project.build.directory}"/>' \
            '<echo file="${project.build.directory}/antrun-proof.txt" message="SFL Ant seed proof"/>' \
            '</target></configuration></plugin></plugins></build>'
        original_pom = pom.read_text(encoding="utf-8")
        require(original_pom.count("</project>") == 1, "Unexpected synthetic POM")
        pom.write_text(original_pom.replace("</project>", synthetic_target + "</project>"), encoding="utf-8")
        proof = work / "target/antrun-proof.txt"
        ant_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [ANTRUN_GOAL]
        with (output / "antrun-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(ant_command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0 and proof.is_file() and proof.read_text(encoding="utf-8").strip() == "SFL Ant seed proof",
                "Pinned Maven antrun plugin bootstrap failed")
        # Gastronomicon and SoulJars hit Central 429 resolving Surefire 3.6.1.
        # A real pinned JUnit test also resolves and exercises its provider.
        test_group, test_artifact, test_version = TEST_DEPENDENCY.split(":")
        test_dependency = f'<dependencies><dependency><groupId>{test_group}</groupId>' \
            f'<artifactId>{test_artifact}</artifactId><version>{test_version}</version>' \
            '<scope>test</scope></dependency></dependencies>'
        pom.write_text(pom.read_text(encoding="utf-8").replace(
            "</project>", test_dependency + "</project>"), encoding="utf-8")
        test_java = work / "src/test/java/SurefireBootstrapTest.java"
        test_java.parent.mkdir(parents=True)
        test_java.write_text(
            'import java.nio.file.Files;\n'
            'import java.nio.file.Path;\n'
            'import java.nio.file.StandardOpenOption;\n'
            'import org.junit.Assert;\n'
            'import org.junit.Test;\n'
            'public class SurefireBootstrapTest {\n'
            '    @Test public void runsPinnedProvider() throws Exception {\n'
            '        Assert.assertTrue(Files.isDirectory(Path.of("target/test-classes")));\n'
            '        Files.writeString(Path.of("target/surefire-proof.txt"),\n'
            '            "SFL Surefire seed proof\\n", StandardOpenOption.CREATE_NEW);\n'
            '    }\n'
            '}\n', encoding="utf-8")
        surefire_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [
            "-Dmaven.compiler.release=21", "-DfailIfNoTests=true", TEST_COMPILER_GOAL, SUREFIRE_GOAL]
        with (output / "surefire-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(surefire_command, cwd=work, env=dict(os.environ), log=log)
        require(code == 0, "Pinned Maven Surefire plugin bootstrap failed")
        verify_surefire_run(work)
        # BetterChests hit Central 429 resolving Enforcer 3.6.2. A valid rule
        # and an intentionally rejected value prove enforcement, not just resolution.
        enforcer_work = work / "enforcer"
        enforcer_work.mkdir()
        enforcer_pom = enforcer_work / "pom.xml"
        write_enforcer_pom(enforcer_pom, original_pom, ENFORCER_GOAL)
        enforcer_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [
            "-Dslimefun.seed.proof=verified", ENFORCER_GOAL]
        enforcer_command[enforcer_command.index("-f") + 1] = str(enforcer_pom)
        run_enforcer_proof(enforcer_command, enforcer_work, output, "bootstrap")
        # Gastronomicon, LuckyBlocks and SoulJars hit Central 429 on Shade 3.6.2.
        # Keep its runtime dependency scope and archive output in a separate project
        # so the original JAR and Surefire fixtures retain their existing contracts.
        shade_work = work / "shade"
        shade_work.mkdir()
        shade_pom = shade_work / "pom.xml"
        write_shade_pom(shade_pom, original_pom, SHADE_GOAL)
        shade_java = shade_work / "src/main/java/Bootstrap.java"
        shade_java.parent.mkdir(parents=True)
        shade_java.write_bytes(java.read_bytes())
        shade_resource = shade_work / "src/main/resources/bootstrap.txt"
        shade_resource.parent.mkdir(parents=True)
        shade_resource.write_bytes(content)
        shade_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [
            "-Dmaven.compiler.release=21", RESOURCES_GOAL, COMPILER_GOAL, JAR_GOAL, SHADE_GOAL]
        shade_command[shade_command.index("-f") + 1] = str(shade_pom)
        with (output / "shade-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(shade_command, cwd=shade_work, env=dict(os.environ), log=log)
        require(code == 0, "Pinned Maven Shade plugin bootstrap failed")
        verify_shade_run(shade_work, local)
        # SlimefunAdvancements 1.0.8 failed resolving JaCoCo 0.8.13.
        # Exercise an actual forked test with the agent, then generate a report.
        jacoco_work = work / "jacoco"
        jacoco_work.mkdir()
        jacoco_pom = jacoco_work / "pom.xml"
        jacoco_pom.write_text(original_pom.replace("</project>",
            test_dependency + "</project>"), encoding="utf-8")
        jacoco_java = jacoco_work / "src/main/java/Bootstrap.java"
        jacoco_java.parent.mkdir(parents=True)
        jacoco_java.write_text(
            "final class Bootstrap { static int value() { return 42; } }\n",
            encoding="utf-8")
        jacoco_test = jacoco_work / "src/test/java/SurefireBootstrapTest.java"
        jacoco_test.parent.mkdir(parents=True)
        source = test_java.read_text(encoding="utf-8")
        anchor = '        Assert.assertTrue('
        require(source.count(anchor) == 1, "Unexpected JaCoCo test fixture")
        jacoco_test.write_text(source.replace(anchor,
            '        Assert.assertEquals(42, Bootstrap.value());\n' + anchor), encoding="utf-8")
        jacoco_command = command[:command.index(MAVEN_INSTALL_GOAL)] + [
            "-Dmaven.compiler.release=21", "-DfailIfNoTests=true",
            COMPILER_GOAL, TEST_COMPILER_GOAL, JACOCO_AGENT_GOAL, SUREFIRE_GOAL, JACOCO_REPORT_GOAL]
        jacoco_command[jacoco_command.index("-f") + 1] = str(jacoco_pom)
        with (output / "jacoco-bootstrap.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(jacoco_command, cwd=jacoco_work, env=dict(os.environ), log=log)
        require(code == 0, "Pinned Maven JaCoCo plugin bootstrap failed")
        verify_surefire_run(jacoco_work)
        verify_jacoco_run(jacoco_work)
        prove_addon_test_plugins(command, output, original_pom)
        prove_addon_package(command, output, original_pom, local)
        entries = build_seed(local, repo)
        # A second isolated install in offline mode proves the seed actually
        # contains the full plugin dependency closure, not just its main JAR.
        validation = work / "validation"
        shutil.copytree(repo, validation)
        offline = [part if not part.startswith("-Dmaven.repo.local=")
                   else "-Dmaven.repo.local=" + str(validation) for part in command]
        offline.insert(1, "-o")
        with (output / "offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline, cwd=work, env=dict(os.environ), log=log,
                                        max_attempts=1)
        require(code == 0, "Maven install plugin seed does not work offline")
        # Delete the whole synthetic target, including compiler incremental
        # state and the archive. Every offline goal must produce fresh output.
        shutil.rmtree(work / "target")
        offline_resources = [part if not part.startswith("-Dmaven.repo.local=")
                             else "-Dmaven.repo.local=" + str(validation) for part in resources_command]
        offline_resources.insert(1, "-o")
        with (output / "resources-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_resources, cwd=work, env=dict(os.environ),
                                        log=log, max_attempts=1)
        require(code == 0 and copied.is_file() and copied.read_bytes() == content,
                "Maven resources plugin seed does not work offline")
        offline_compiler = [part if not part.startswith("-Dmaven.repo.local=")
                            else "-Dmaven.repo.local=" + str(validation) for part in compiler_command]
        offline_compiler.insert(1, "-o")
        with (output / "compiler-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_compiler, cwd=work, env=dict(os.environ),
                                        log=log, max_attempts=1)
        require(code == 0 and compiled.is_file() and compiled.read_bytes()[:4] == b"\xca\xfe\xba\xbe",
                "Maven compiler plugin seed does not work offline")
        prove_addon_compilers(offline, output)
        require(not (work / "target/bootstrap-1.jar").exists(), "Stale synthetic Maven JAR")
        offline_jar = [part if not part.startswith("-Dmaven.repo.local=")
                       else "-Dmaven.repo.local=" + str(validation) for part in jar_command]
        offline_jar.insert(1, "-o")
        with (output / "jar-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_jar, cwd=work, env=dict(os.environ), log=log, max_attempts=1)
        require(code == 0, "Maven JAR plugin seed does not work offline")
        verify_jar_run(work)
        require(not proof.exists(), "Stale synthetic Ant proof")
        offline_ant = [part if not part.startswith("-Dmaven.repo.local=")
                       else "-Dmaven.repo.local=" + str(validation) for part in ant_command]
        offline_ant.insert(1, "-o")
        with (output / "antrun-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_ant, cwd=work, env=dict(os.environ), log=log, max_attempts=1)
        require(code == 0 and proof.is_file() and proof.read_text(encoding="utf-8").strip() == "SFL Ant seed proof",
                "Maven antrun plugin seed does not work offline")
        # The entire target was removed before the offline compiler invocation.
        # No compiled test, report or test-written proof can survive this check.
        require(not (work / "target/test-classes").exists()
                and not (work / "target/surefire-reports").exists()
                and not (work / "target/surefire-proof.txt").exists(),
                "Stale synthetic Surefire test output")
        offline_surefire = [part if not part.startswith("-Dmaven.repo.local=")
                           else "-Dmaven.repo.local=" + str(validation) for part in surefire_command]
        offline_surefire.insert(1, "-o")
        with (output / "surefire-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_surefire, cwd=work, env=dict(os.environ),
                                        log=log, max_attempts=1)
        require(code == 0, "Maven Surefire plugin seed does not work offline")
        verify_surefire_run(work)
        offline_enforcer = [part if not part.startswith("-Dmaven.repo.local=")
                            else "-Dmaven.repo.local=" + str(validation) for part in enforcer_command]
        offline_enforcer.insert(1, "-o")
        run_enforcer_proof(offline_enforcer, enforcer_work, output, "offline", offline=True)
        # No compiled class, resource, original or shaded JAR may survive the
        # online phase; execute every producing goal again using only this seed.
        shutil.rmtree(shade_work / "target")
        offline_shade = [part if not part.startswith("-Dmaven.repo.local=")
                         else "-Dmaven.repo.local=" + str(validation) for part in shade_command]
        offline_shade.insert(1, "-o")
        with (output / "shade-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_shade, cwd=shade_work, env=dict(os.environ),
                                        log=log, max_attempts=1)
        require(code == 0, "Maven Shade plugin seed does not work offline")
        verify_shade_run(shade_work, validation)
        shutil.rmtree(jacoco_work / "target")
        offline_jacoco = [part if not part.startswith("-Dmaven.repo.local=")
                          else "-Dmaven.repo.local=" + str(validation) for part in jacoco_command]
        offline_jacoco.insert(1, "-o")
        with (output / "jacoco-offline.log").open("w+", encoding="utf-8") as log:
            code = stream_maven_command(offline_jacoco, cwd=jacoco_work, env=dict(os.environ),
                                        log=log, max_attempts=1)
        require(code == 0, "Maven JaCoCo plugin seed does not work offline")
        verify_surefire_run(jacoco_work)
        verify_jacoco_run(jacoco_work)
        prove_addon_test_plugins(offline, output, original_pom)
        prove_addon_package(offline, output, original_pom, validation)
    (output / "manifest.json").write_text(
        json.dumps({"schema": 13, "goal": MAVEN_INSTALL_GOAL, "resources_goal": RESOURCES_GOAL,
                    "compiler_goal": COMPILER_GOAL, "addon_compiler_goal": ADDON_COMPILER_GOAL,
                    "alchimia_compiler_goal": ALCHIMIA_COMPILER_GOAL,
                    "crystamae_compiler_goal": CRYSTAMAE_COMPILER_GOAL,
                    "hotbar_jar_goal": HOTBAR_JAR_GOAL, "exotic_exec_goal": EXOTIC_EXEC_GOAL,
                    "relics_compiler_goal": RELICS_COMPILER_GOAL, "relics_shade_goal": RELICS_SHADE_GOAL,
                    "jar_goal": JAR_GOAL, "antrun_goal": ANTRUN_GOAL,
                    "surefire_goal": SUREFIRE_GOAL, "enforcer_goal": ENFORCER_GOAL,
                    "hotbar_surefire_goal": HOTBAR_SUREFIRE_GOAL,
                    "foxy_surefire_goal": FOXY_SUREFIRE_GOAL,
                    "crystamae_enforcer_goal": CRYSTAMAE_ENFORCER_GOAL,
                    "shade_goal": SHADE_GOAL, "jacoco_agent_goal": JACOCO_AGENT_GOAL,
                    "jacoco_report_goal": JACOCO_REPORT_GOAL,
                    "test_dependency": TEST_DEPENDENCY, "files": entries},
                   sort_keys=True, indent=2) + "\n", encoding="utf-8")
    print(f"Prepared {len(entries)} verified Central dependency files")


def restore(seed, destination):
    require(seed.is_dir() and not seed.is_symlink(), "Invalid seed root")
    manifest_path = seed / "manifest.json"
    require(manifest_path.is_file() and not manifest_path.is_symlink(), "Invalid seed manifest")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    require(manifest.get("schema") == 13 and manifest.get("goal") == MAVEN_INSTALL_GOAL
            and manifest.get("resources_goal") == RESOURCES_GOAL
            and manifest.get("compiler_goal") == COMPILER_GOAL
            and manifest.get("addon_compiler_goal") == ADDON_COMPILER_GOAL
            and manifest.get("alchimia_compiler_goal") == ALCHIMIA_COMPILER_GOAL
            and manifest.get("crystamae_compiler_goal") == CRYSTAMAE_COMPILER_GOAL
            and manifest.get("hotbar_jar_goal") == HOTBAR_JAR_GOAL
            and manifest.get("exotic_exec_goal") == EXOTIC_EXEC_GOAL
            and manifest.get("relics_compiler_goal") == RELICS_COMPILER_GOAL
            and manifest.get("relics_shade_goal") == RELICS_SHADE_GOAL
            and manifest.get("jar_goal") == JAR_GOAL
            and manifest.get("antrun_goal") == ANTRUN_GOAL
            and manifest.get("surefire_goal") == SUREFIRE_GOAL
            and manifest.get("enforcer_goal") == ENFORCER_GOAL
            and manifest.get("hotbar_surefire_goal") == HOTBAR_SUREFIRE_GOAL
            and manifest.get("foxy_surefire_goal") == FOXY_SUREFIRE_GOAL
            and manifest.get("crystamae_enforcer_goal") == CRYSTAMAE_ENFORCER_GOAL
            and manifest.get("shade_goal") == SHADE_GOAL
            and manifest.get("jacoco_agent_goal") == JACOCO_AGENT_GOAL
            and manifest.get("jacoco_report_goal") == JACOCO_REPORT_GOAL
            and manifest.get("test_dependency") == TEST_DEPENDENCY,
            "Incorrect Maven seed schema or plugin version")
    repo = seed / "repository"
    entries = inventory(repo)
    require(entries == manifest.get("files"), "Maven seed inventory or digest differs")
    require(not destination.is_symlink(), "Symlink destination repository")
    pending = []
    # Check every target before writing. Preserve all existing local artifacts.
    for rel, identity in entries.items():
        target = destination / rel
        require(not any(p.is_symlink() for p in (target, *target.parents)),
                "Symlink in Maven restore destination")
        if target.exists():
            require(target.is_file(), "Nonregular Maven destination")
            if target.name != "_remote.repositories":
                require(digest(target) == identity["sha256"],
                        "Conflicting Maven dependency bytes: " + rel)
            # Never overwrite runner-specific Maven origin metadata. Any
            # missing Central provenance must be resolved normally by Maven.
        else:
            pending.append((repo / rel, target, identity))
    for source, target, identity in pending:
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open("xb") as output, source.open("rb") as original:
            shutil.copyfileobj(original, output)
        require(digest(target) == identity["sha256"], "Restored dependency digest differs")
    print(f"Restored {len(pending)} missing files from {len(entries)} verified seed members")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    first = sub.add_parser("prepare")
    first.add_argument("output", type=Path)
    second = sub.add_parser("restore")
    second.add_argument("seed", type=Path)
    second.add_argument("destination", type=Path)
    args = parser.parse_args()
    if args.action == "prepare":
        prime(args.output.absolute())
    else:
        restore(args.seed.absolute(), args.destination.absolute())


if __name__ == "__main__":
    main()
