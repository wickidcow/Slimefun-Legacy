#!/usr/bin/env python3
"""Self-tests for the centralized Paper 26.3 addon compile probe."""

from __future__ import annotations

import importlib.util
import io
import json
import os
import sys
import stat
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SCRIPT = Path(__file__).with_name("compile_addon_paper_26_3.py")
SPEC = importlib.util.spec_from_file_location("paper_probe", SCRIPT)
if SPEC is None or SPEC.loader is None:
    raise SystemExit("Could not load compile_addon_paper_26_3.py")
probe = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = probe
SPEC.loader.exec_module(probe)


def local_name(tag: str) -> str:
    return tag.split("}")[-1]


def dependencies(pom: Path) -> list[tuple[str, str, str]]:
    root = ET.parse(pom).getroot()
    rows = []
    for dependency in root.iter():
        if local_name(dependency.tag) != "dependency":
            continue
        values = {local_name(child.tag): (child.text or "").strip() for child in dependency}
        rows.append((values.get("groupId", ""), values.get("artifactId", ""), values.get("version", "")))
    return rows


def test_coordinate_classification() -> None:
    assert probe.is_core_slimefun_dependency("com.github.slimefun", "Slimefun")
    assert probe.is_core_slimefun_dependency("com.github.SlimefunGuguProject", "Slimefun4")
    assert probe.is_core_slimefun_dependency("com.github.StarWishsama", "Slimefun4")
    assert probe.is_core_slimefun_dependency("com.github.wickidcow", "Slimefun-Legacy")
    assert not probe.is_core_slimefun_dependency("com.github.someoneelse", "Slimefun-Legacy")
    assert not probe.is_core_slimefun_dependency("net.guizhanss", "SlimefunTranslation")
    assert probe.is_server_api_dependency("io.papermc.paper", "paper-api")
    assert probe.is_server_api_dependency("org.spigotmc", "spigot-api")
    assert probe.is_server_api_dependency("org.bukkit", "bukkit")
    assert not probe.is_server_api_dependency("com.sk89q.worldedit", "worldedit-bukkit")


def test_transient_repository_classification() -> None:
    assert probe.is_transient_repository_failure(
        "Could not transfer artifact from repo: Connection reset"
    )
    assert probe.is_transient_repository_failure(
        "Received status code 503 from server: Service Unavailable"
    )
    assert probe.is_transient_repository_failure("HTTP 429 Too Many Requests")
    # A provider that truncates a Maven API JAR after advertising Content-Length is
    # an interrupted download, not a compile/linkage error. Retry the exact artifact.
    assert probe.is_transient_repository_failure(
        "Could not transfer artifact WildStackerAPI:2023.2: "
        "Premature end of Content-Length delimited message body "
        "(expected: 41,270; received: 15,837)"
    )
    assert not probe.is_transient_repository_failure(
        "COMPILATION ERROR: cannot find symbol SlimefunItem"
    )


def test_partial_build_output_survives_runner_timeout() -> None:
    # A stopped runner cannot rely on process exit or file close to flush either log.
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        line = "Resolving the candidate dependency\n"
        with (root / "compile.log").open("w") as log, (root / "console").open("w") as console:
            def output():
                yield line
                for path in (root / "compile.log", root / "console"):
                    if not path.read_text().endswith(line):
                        raise AssertionError(f"Missing live output in {path.name}")

            with patch.object(probe.subprocess, "Popen") as spawn, patch.object(sys, "stdout", console):
                spawn.return_value.stdout = output()
                spawn.return_value.wait.return_value = 1
                result = probe.stream_command(["mvn", "package"], cwd=root, env={}, log=log)
                if result != 1:
                    raise AssertionError("Compile failure was hidden")


def test_only_retry_failed_maven_transfers() -> None:
    transfer = "[ERROR] Could not transfer artifact org.example:jar:1.0 from central: status code: 429"
    assert probe.is_transient_maven_resolution_failure(transfer)
    assert probe.is_transient_maven_resolution_failure(transfer.replace("429", "503"))
    assert probe.is_transient_maven_resolution_failure(transfer.replace("status code: 429", "Read timed out"))
    assert not probe.is_transient_maven_resolution_failure(transfer.replace("429", "404"))
    assert not probe.is_transient_maven_resolution_failure(transfer.replace("status code: 429", "artifact-429.jar"))
    assert not probe.is_transient_maven_resolution_failure(transfer.replace("[ERROR]", "[WARNING]"))
    assert not probe.is_transient_maven_resolution_failure(transfer + "\n[ERROR] There are test failures.")
    assert not probe.is_transient_maven_resolution_failure(transfer + "\n[ERROR] COMPILATION ERROR")
    assert not probe.is_transient_maven_resolution_failure("[ERROR] HTTP 429 in a test assertion")


def test_failed_floor_build_preserves_last_exit_and_each_attempt() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        path = root / "tests.log"
        calls = []
        command = ["mvn", "--batch-mode", "clean", "verify"]

        def run(args, *, cwd, env, log):
            calls.append(list(args))
            log.write("[ERROR] Could not transfer artifact from central: HTTP 429\n")
            return 10 + len(calls)

        with path.open("x", encoding="utf-8") as log, patch.object(
            probe, "stream_command", side_effect=run
        ), patch("time.sleep") as delay:
            result = probe.stream_maven_command(command, cwd=root, env={}, log=log, max_attempts=3)
        assert result == 13 and delay.call_count == 2
        retry = ["mvn", "-U", *command[1:]]
        assert calls == [command, retry, retry]
        assert path.read_text().count("HTTP 429") == 3


def test_maven_retry_backoff_remains_fail_closed() -> None:
    # Isolate network/build execution; simulate a transient 429 four times.
    # All five attempts must use the same Maven source inputs and never
    # convert a persistent failed build into PASS.
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        commands = []
        delays = []

        def flaky_maven(command, *, cwd, env, log):
            commands.append(list(command))
            if len(commands) < 5:
                log.write("[ERROR] Could not transfer artifact x: HTTP 429 Too Many Requests\n")
                return 1
            log.write("BUILD SUCCESS\n")
            return 0

        with (root / "transient.log").open("w+", encoding="utf-8") as log:
            with patch.object(probe, "stream_command", side_effect=flaky_maven), patch(
                "time.sleep", side_effect=delays.append
            ):
                code = probe.stream_maven_command(["mvn", "install:install-file"],
                                                  cwd=root, env={}, log=log)
        assert code == 0
        assert len(commands) == 5
        assert commands[0] == ["mvn", "install:install-file"]
        assert all(cmd == ["mvn", "-U", "install:install-file"] for cmd in commands[1:])
        assert delays == [10, 20, 30, 40]

        calls = []
        def real_source_error(command, *, cwd, env, log):
            calls.append(list(command))
            log.write("COMPILATION ERROR: cannot find symbol SlimefunItem\n")
            return 17

        with (root / "compile.log").open("w+", encoding="utf-8") as log:
            with patch.object(probe, "stream_command", side_effect=real_source_error), patch(
                "time.sleep", side_effect=AssertionError("Do not retry source errors")
            ):
                code = probe.stream_maven_command(["mvn", "package"], cwd=root, env={}, log=log)
        assert code == 17
        assert calls == [["mvn", "package"]]


def test_gradle_resolution_retry_keeps_exact_command_and_fails_closed() -> None:
    error = ("Could not resolve all artifacts for configuration 'classpath'.\n"
             "Could not GET 'https://repo.maven.apache.org/maven2/example.pom'.\n"
             "Received status code 429 from server: Too Many Requests\n")
    assert probe.is_transient_gradle_resolution_failure(error)
    assert not probe.is_transient_gradle_resolution_failure("HTTP 429 in an unrelated warning")
    assert not probe.is_transient_gradle_resolution_failure(error + "Compilation failed")
    command = ["gradlew", "clean", "assemble", "--no-build-cache"]
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        for outcomes, expected, expected_delays in [
            ([(error, 1), ("BUILD SUCCESS", 0)], 0, [30]),
            ([(error, 7)] * 3, 7, [30, 60]),
            ([(error, 1), ("cannot find symbol SlimefunItem", 17)], 17, [30]),
            ([("Could not resolve all artifacts: artifact not found", 19)], 19, []),
        ]:
            calls, delays = [], []

            def run(args, *, cwd, env, log):
                calls.append(list(args))
                message, code = outcomes[len(calls) - 1]
                log.write(message + "\n")
                return code

            with (root / "gradle.log").open("w+", encoding="utf-8") as log:
                with patch.object(probe, "stream_command", side_effect=run), patch(
                    "time.sleep", side_effect=delays.append
                ):
                    code = probe.stream_gradle_command(command, cwd=root, env={}, log=log)
            assert code == expected
            assert calls == [command] * len(outcomes)
            assert delays == expected_delays


def test_pinned_candidate_install_avoids_plugin_prefix_resolution() -> None:
    # Avoid the unversioned install:install-file alias: that can request
    # org.apache.maven.plugins/maven-metadata.xml and hit a transient HTTP 429
    # even when the exact plugin version is already known.
    with tempfile.TemporaryDirectory() as raw:
        project = Path(raw)
        candidate = project / "slimefun-candidate.jar"
        calls = []

        def capture(command, *, cwd, env, log):
            calls.append((list(command), cwd))
            return 0

        with patch.object(probe, "stream_maven_command", side_effect=capture):
            code = probe.install_slimefun_candidate(project, candidate, {}, io.StringIO())
        assert code == 0
        assert len(calls) == 1
        command, cwd = calls[0]
        assert cwd == project
        assert command[:4] == [
            "mvn", "-B", "-Dmaven.wagon.http.retryHandler.count=3",
            "org.apache.maven.plugins:maven-install-plugin:3.1.4:install-file",
        ]
        assert f"-Dfile={candidate}" in command
        assert "-Dpackaging=jar" in command
        assert "-DgeneratePom=true" in command


def test_legacy_runtime_builder_uses_pinned_goal_and_fails_closed() -> None:
    import build_addon_against_local_slimefun as builder

    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        candidate = root / "candidate.jar"
        calls = []

        def capture(command, *, cwd, env, log):
            calls.append(list(command))
            assert cwd == root
            assert Path(log.name).is_file()
            return 0

        with patch.object(builder, "patch_maven_dependencies", return_value=True), patch.object(
            builder, "stream_maven_command", side_effect=capture
        ):
            builder.build_maven(root, candidate)
        assert len(calls) == 2
        assert calls[0][:4] == [
            "mvn", "-B", "-Dmaven.wagon.http.retryHandler.count=3",
            "org.apache.maven.plugins:maven-install-plugin:3.1.4:install-file",
        ]
        assert f"-Dfile={candidate}" in calls[0]
        assert "-Dversion=Legacy-CI" in calls[0]
        assert calls[1] == [
            "mvn", "-B", "-Dmaven.wagon.http.retryHandler.count=3", "-DskipTests", "package",
        ]

        # Exhausted install failures must never run the addon build.
        with patch.object(builder, "patch_maven_dependencies", return_value=True), patch.object(
            builder, "stream_maven_command", return_value=17
        ) as failing:
            try:
                builder.build_maven(root, candidate)
            except subprocess.CalledProcessError as error:
                assert error.returncode == 17
            else:
                raise AssertionError("Failed candidate install must stop the build")
        assert failing.call_count == 1


def test_shared_runtime_install_uses_exact_pinned_goal() -> None:
    import compare_addon_slimefun_compatibility_base as shared

    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        candidate = root / "candidate.jar"
        log = io.StringIO()
        with patch.object(shared, "stream_maven_command", return_value=17) as run:
            result = shared.install_maven_jar(
                project=root, jar=candidate, version="Legacy-Runtime-CI",
                env={}, log=log
            )
        assert result == 17
        assert run.call_count == 1
        command = run.call_args.args[0]
        assert command[:4] == [
            "mvn", "-B", "-Dmaven.wagon.http.retryHandler.count=3",
            "org.apache.maven.plugins:maven-install-plugin:3.1.4:install-file",
        ]
        assert f"-Dfile={candidate}" in command
        assert "-Dversion=Legacy-Runtime-CI" in command
        assert "-DgeneratePom=true" in command
        assert run.call_args.kwargs["cwd"] == root


def test_maven_property_rewrite() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        pom = root / "pom.xml"
        pom.write_text(
            """<?xml version=\"1.0\" encoding=\"UTF-8\"?>
<project xmlns=\"http://maven.apache.org/POM/4.0.0\">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId><artifactId>addon</artifactId><version>1</version>
  <properties>
    <paper.version>1.21.11-R0.1-SNAPSHOT</paper.version>
    <sf.group>com.github.SlimefunGuguProject</sf.group>
    <sf.artifact>Slimefun4</sf.artifact>
    <sf.version>old</sf.version>
  </properties>
  <dependencies>
    <dependency><groupId>io.papermc.paper</groupId><artifactId>paper-api</artifactId><version>${paper.version}</version><scope>provided</scope></dependency>
    <dependency><groupId>${sf.group}</groupId><artifactId>${sf.artifact}</artifactId><version>${sf.version}</version><scope>provided</scope></dependency>
  </dependencies>
</project>
""",
            encoding="utf-8",
        )

        core, paper, core_injected, paper_injected = probe.patch_maven_project(root, "26.3.build.7")
        assert core == 1
        assert paper == 1
        assert not core_injected
        assert not paper_injected
        rows = dependencies(pom)
        assert ("com.github.slimefun", "Slimefun", "Paper-26.3-CI") in rows
        assert ("io.papermc.paper", "paper-api", "26.3.build.7") in rows
        text = pom.read_text(encoding="utf-8")
        assert probe.PAPER_REPOSITORY in text


def test_maven_rewrites_legacy_fork_coordinate() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        pom = root / "pom.xml"
        pom.write_text(
            """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId><artifactId>addon</artifactId><version>1</version>
  <dependencies>
    <dependency><groupId>com.github.wickidcow</groupId><artifactId>Slimefun-Legacy</artifactId><version>4.1.60</version><scope>provided</scope></dependency>
  </dependencies>
</project>
""",
            encoding="utf-8",
        )

        core, paper, core_injected, paper_injected = probe.patch_maven_project(root, "26.3.build.8")
        assert core == 1
        assert paper == 0
        assert not core_injected
        assert paper_injected
        rows = dependencies(pom)
        assert ("com.github.slimefun", "Slimefun", "Paper-26.3-CI") in rows
        assert ("com.github.wickidcow", "Slimefun-Legacy", "4.1.60") not in rows


def test_maven_injects_missing_direct_dependencies() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        pom = root / "pom.xml"
        pom.write_text(
            """<project xmlns=\"http://maven.apache.org/POM/4.0.0\">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId><artifactId>addon</artifactId><version>1</version>
  <dependencies>
    <dependency><groupId>org.bstats</groupId><artifactId>bstats-bukkit</artifactId><version>3.0.0</version></dependency>
  </dependencies>
</project>
""",
            encoding="utf-8",
        )

        core, paper, core_injected, paper_injected = probe.patch_maven_project(root, "26.3.build.8")
        assert core == 0
        assert paper == 0
        assert core_injected
        assert paper_injected
        rows = dependencies(pom)
        assert ("com.github.slimefun", "Slimefun", "Paper-26.3-CI") in rows
        assert ("io.papermc.paper", "paper-api", "26.3.build.8") in rows


def test_shell_wrapper_normalization() -> None:
    with tempfile.TemporaryDirectory() as raw:
        wrapper = Path(raw) / "gradlew"
        wrapper.write_bytes(b"#!/bin/sh\r\necho wrapper\r\n")

        probe.prepare_shell_wrapper(wrapper)

        assert wrapper.read_bytes() == b"#!/bin/sh\necho wrapper\n"
        assert wrapper.stat().st_mode & stat.S_IXUSR


def test_ephemeral_wrapper_timeout_keeps_source_distribution_pin() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        properties = root / "gradle" / "wrapper" / "gradle-wrapper.properties"
        properties.parent.mkdir(parents=True)
        distribution = ("distributionUrl=https\\\\://services.gradle.org/distributions/"
                        "gradle-9.8.2-bin.zip\n"
                        "distributionSha256Sum=old-version-pinned-sha\n")
        properties.write_text(distribution + "networkTimeout=10000\n", encoding="utf-8")
        assert probe.prepare_ephemeral_gradle_wrapper_timeout(root)
        fixed = properties.read_text(encoding="utf-8")
        assert fixed == distribution + "networkTimeout=120000\n"
        assert not probe.prepare_ephemeral_gradle_wrapper_timeout(root)
        assert properties.read_text(encoding="utf-8") == fixed

        properties.write_text(distribution + "networkTimeout=240000\n", encoding="utf-8")
        assert not probe.prepare_ephemeral_gradle_wrapper_timeout(root)
        assert properties.read_text(encoding="utf-8") == distribution + "networkTimeout=240000\n"

        properties.write_text(distribution, encoding="utf-8")
        assert probe.prepare_ephemeral_gradle_wrapper_timeout(root)
        assert properties.read_text(encoding="utf-8") == distribution + "networkTimeout=120000\n"

        for bad in ("networkTimeout=10000\nnetworkTimeout=5000\n",
                    "networkTimeout=ten-seconds\n"):
            properties.write_text(distribution + bad, encoding="utf-8")
            try:
                probe.prepare_ephemeral_gradle_wrapper_timeout(root)
            except RuntimeError:
                pass
            else:
                raise AssertionError("Ambiguous or invalid wrapper timeout must fail closed")
            assert properties.read_text(encoding="utf-8") == distribution + bad
        properties.unlink()
        assert not probe.prepare_ephemeral_gradle_wrapper_timeout(root)


def test_maintained_jeg_staging_is_exact_and_fail_closed() -> None:
    import hashlib

    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        project = root / "addon"
        project.mkdir()
        report = root / "report"
        build = project / "build.gradle.kts"
        build.write_text('dependencies {}', encoding="utf-8")
        env = {}
        log = io.StringIO()
        with patch.object(probe.urllib.request, "urlopen", side_effect=AssertionError("Unrelated addon must not download JEG")):
            assert probe.stage_maintained_jeg(project, report, env, log) is None
        build.write_text('providers.environmentVariable("JEG_JAR")\\ncompileOnly("' + probe.JEG_COORDINATE + '")', encoding="utf-8")
        payload = b"fixture released JEG bytes"
        with patch.object(probe, "JEG_SIZE", len(payload)), patch.object(
            probe, "JEG_SHA256", hashlib.sha256(payload).hexdigest()
        ), patch.object(probe.urllib.request, "urlopen", return_value=io.BytesIO(payload)) as download:
            staged = probe.stage_maintained_jeg(project, report, env, log)
            assert staged.read_bytes() == payload
            assert env["JEG_JAR"] == str(staged)
            assert download.call_count == 1
            assert download.call_args.args[0].full_url == probe.JEG_URL
            assert probe.stage_maintained_jeg(project, report, env, log) == staged
            assert download.call_count == 1
            # Wrong bytes, including same-length tampering, are never accepted.
            staged.write_bytes(b"x" * len(payload))
            try:
                probe.stage_maintained_jeg(project, report, {}, log)
            except RuntimeError:
                pass
            else:
                raise AssertionError("Corrupt cached JEG must fail closed")
            staged.unlink()
            with patch.object(probe.urllib.request, "urlopen", return_value=io.BytesIO(b"x" * len(payload))):
                try:
                    probe.stage_maintained_jeg(project, report, {}, log)
                except RuntimeError:
                    pass
                else:
                    raise AssertionError("Corrupt downloaded JEG must fail closed")
            assert not staged.exists()


def test_gradle_init_script_guards_both_stacks() -> None:
    with tempfile.TemporaryDirectory() as raw:
        root = Path(raw)
        script = probe.write_gradle_init_script(root)
        text = script.read_text(encoding="utf-8")
        assert "details.useTarget(\"com.github.slimefun:Slimefun:${probeSlimefunVersion}\")" in text
        assert "details.useTarget(\"io.papermc.paper:paper-api:${probePaperVersion}\")" in text
        assert "maintainedJegVersion = '2.1.67'" in text
        assert "isMaintainedJegRedirect" in text
        assert "com.github.wickidcow.release:SF_JustEnoughGuide:${maintainedJegVersion}" in text
        assert "https://github.com/wickidcow/SF_JustEnoughGuide/releases/download" in text
        assert "includeGroup('com.github.wickidcow.release')" in text
        assert "org.spigotmc" in text
        assert "org.bukkit" in text
        assert "org.purpurmc.purpur" in text
        assert "SLIMEFUN_COMPATIBILITY_JAR" in text
        assert "TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE" in text
        assert "probeRuntimeJvm = 25" in text
        assert "options.release" not in text
        assert "targetCompatibility" not in text
        assert "jvmTarget" not in text
        assert probe.PAPER_REPOSITORY in text


class GradleMinebenchRoutingTest(unittest.TestCase):
    def test_real_gradle_preserves_modules_and_other_repository_hosts(self) -> None:
        """Resolve through a local HTTP proxy using the actual generated init script."""
        requests = []
        target_modules = {("me.clip", "placeholderapi"), ("de.tr7zw", "item-nbt-api-plugin"),
                          ("de.tr7zw", "item-nbt-parent")}

        class MavenProxy(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_HEAD(self):
                self.do_GET()

            def do_GET(self):
                request = urllib.parse.urlsplit(self.path)
                host = request.hostname
                parts = request.path.removeprefix("/repository/maven-public/").removeprefix("/second/").strip("/").split("/")
                if len(parts) < 4:
                    self.send_error(404)
                    return
                group, artifact, version = ".".join(parts[:-3]), parts[-3], parts[-2]
                requests.append((host, group, artifact, version, parts[-1]))
                if host == "repo.minebench.de" and (group, artifact) in target_modules:
                    self.send_error(503, "Controlled unavailable mirror")
                    return
                if host == "repo.codemc.org" or (host == "repo.codemc.io" and (group, artifact) == ("me.clip", "placeholderapi")):
                    self.send_error(503, "Controlled unavailable CodeMC mirror")
                    return
                if parts[-1].endswith(".pom"):
                    if (group, artifact) == ("de.tr7zw", "item-nbt-api-plugin"):
                        # The real published plugin POM inherits this parent.
                        # Inherit group/version too, requiring Gradle to parse it.
                        content = ("<project><modelVersion>4.0.0</modelVersion><parent>"
                                   "<groupId>de.tr7zw</groupId><artifactId>item-nbt-parent</artifactId>"
                                   "<version>" + version + "</version></parent>"
                                   "<artifactId>item-nbt-api-plugin</artifactId></project>").encode()
                    else:
                        packaging = "<packaging>pom</packaging>" if artifact == "item-nbt-parent" else ""
                        content = ("<project><modelVersion>4.0.0</modelVersion><groupId>" + group
                                   + "</groupId><artifactId>" + artifact + "</artifactId><version>"
                                   + version + "</version>" + packaging + "</project>").encode()
                elif parts[-1].endswith(".jar"):
                    stream = io.BytesIO()
                    with zipfile.ZipFile(stream, "w") as archive:
                        archive.writestr("origin.txt", host + ":" + group + ":" + artifact + ":" + version)
                    content = stream.getvalue()
                else:
                    self.send_error(404)
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(content)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(content)

        server = ThreadingHTTPServer(("127.0.0.1", 0), MavenProxy)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with tempfile.TemporaryDirectory(prefix="sfl-gradle-routing-") as raw:
                root = Path(raw)
                (root / "settings.gradle").write_text("rootProject.name = 'routing-regression'\n")
                (root / "build.gradle").write_text(r'''
repositories.clear()
def repositoryUrls = [
    'http://repo.minebench.de/', 'http://repo.minebench.de/second/',
    'http://repo.codemc.org/repository/maven-public/', 'http://repo.extendedclip.com/',
    'http://declared-provider.invalid/', 'http://repo.minebench.de.unrelated.invalid/'
]
repositoryUrls.each { address ->
    repositories.maven { url = uri(address); allowInsecureProtocol = true }
}
configurations { routed; lookalike; unrelated }
def requested = [
    'me.clip:placeholderapi:2.11.6', 'de.tr7zw:item-nbt-api-plugin:2.15.1',
    'me.clip:other-module:7', 'de.tr7zw:other-module:8', 'other.group:placeholderapi:9',
    'example.codemc:unrelated:1'
]
dependencies {
    requested.each { routed it }
    lookalike 'me.clip:placeholderapi:2.11.7'
    unrelated 'de.tr7zw:item-nbt-api-plugin:2.15.2'
}
repositories.each { repository ->
    repository.content {
        if (repository.url.host == 'repo.codemc.org') {
            includeModule('me.clip', 'placeholderapi')
            includeModule('example.codemc', 'unrelated')
            includeVersion('de.tr7zw', 'item-nbt-api-plugin', '2.15.1')
            includeVersion('de.tr7zw', 'item-nbt-parent', '2.15.1')
            excludeVersion('me.clip', 'placeholderapi', '2.11.7')
        } else if (repository.url.host == 'repo.extendedclip.com') {
            includeVersion('me.clip', 'placeholderapi', '2.11.6')
        } else if (repository.url.host == 'repo.minebench.de.unrelated.invalid') {
            includeVersion('me.clip', 'placeholderapi', '2.11.7')
        } else if (repository.url.host == 'declared-provider.invalid') {
            excludeVersion('me.clip', 'placeholderapi', '2.11.7')
        } else {
            excludeModule('example.codemc', 'unrelated')
            excludeVersion('me.clip', 'placeholderapi', '2.11.7')
            excludeVersion('de.tr7zw', 'item-nbt-api-plugin', '2.15.2')
        }
    }
}
tasks.register('verifyRouting') {
    doLast {
        def resolved = [configurations.routed, configurations.lookalike, configurations.unrelated]
            .collectMany { it.resolvedConfiguration.resolvedArtifacts as List }
            .collect { artifact ->
                assert artifact.file.isFile()
                artifact.moduleVersion.id.toString()
            }.sort()
        assert resolved == (requested + ['me.clip:placeholderapi:2.11.7', 'de.tr7zw:item-nbt-api-plugin:2.15.2']).sort()
        println('MINEBENCH_ROUTING_PASS exact dependency coordinates retained')
    }
}
''', encoding="utf-8")
                script = probe.write_gradle_init_script(root)
                command = ["bash", str(SCRIPT.parent.parent / "gradlew"), "-p", str(root),
                           "verifyRouting", "--no-daemon", "--no-configuration-cache", "--no-build-cache",
                           "--refresh-dependencies", "-I", str(script),
                           "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=" + str(server.server_port),
                           "-Dhttp.nonProxyHosts=", "--console=plain"]
                environment = dict(os.environ, PAPER_API_VERSION="26.3.routing-fixture")
                result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                        env=environment, timeout=180)
                self.assertEqual(0, result.returncode, result.stdout + "\nRequests: " + json.dumps(requests))
                self.assertIn("MINEBENCH_ROUTING_PASS", result.stdout)
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)
        jar_requests = {(host, group, artifact, version) for host, group, artifact, version, name in requests
                        if name.endswith(".jar")}
        self.assertFalse(any(host == "repo.minebench.de" and (group, artifact) in target_modules
                             for host, group, artifact, _, _ in requests), requests)
        pom_requests = {(host, group, artifact, version) for host, group, artifact, version, name in requests
                        if name.endswith(".pom")}
        self.assertTrue({("repo.codemc.io", "de.tr7zw", "item-nbt-parent", "2.15.1"),
                         ("declared-provider.invalid", "de.tr7zw", "item-nbt-parent", "2.15.2")}
                        .issubset(pom_requests), pom_requests)
        self.assertFalse(any(host == "repo.codemc.org" for host, _, _, _, _ in requests), requests)
        self.assertFalse(any(host == "repo.codemc.io" and (group, artifact) == ("me.clip", "placeholderapi")
                             for host, group, artifact, _, _ in requests), requests)
        self.assertTrue({("repo.extendedclip.com", "me.clip", "placeholderapi", "2.11.6"),
                         ("repo.codemc.io", "example.codemc", "unrelated", "1"),
                         ("repo.codemc.io", "de.tr7zw", "item-nbt-api-plugin", "2.15.1"),
                         ("repo.minebench.de", "me.clip", "other-module", "7"),
                         ("repo.minebench.de", "de.tr7zw", "other-module", "8"),
                         ("repo.minebench.de", "other.group", "placeholderapi", "9"),
                         ("repo.minebench.de.unrelated.invalid", "me.clip", "placeholderapi", "2.11.7"),
                         ("declared-provider.invalid", "de.tr7zw", "item-nbt-api-plugin", "2.15.2")}
                        .issubset(jar_requests), jar_requests)


def main() -> int:
    test_coordinate_classification()
    test_transient_repository_classification()
    test_partial_build_output_survives_runner_timeout()
    test_only_retry_failed_maven_transfers()
    test_failed_floor_build_preserves_last_exit_and_each_attempt()
    test_maven_retry_backoff_remains_fail_closed()
    test_gradle_resolution_retry_keeps_exact_command_and_fails_closed()
    test_pinned_candidate_install_avoids_plugin_prefix_resolution()
    test_legacy_runtime_builder_uses_pinned_goal_and_fails_closed()
    test_shared_runtime_install_uses_exact_pinned_goal()
    test_maven_property_rewrite()
    test_maven_rewrites_legacy_fork_coordinate()
    test_maven_injects_missing_direct_dependencies()
    test_shell_wrapper_normalization()
    test_ephemeral_wrapper_timeout_keeps_source_distribution_pin()
    test_maintained_jeg_staging_is_exact_and_fail_closed()
    test_gradle_init_script_guards_both_stacks()
    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.defaultTestLoader.loadTestsFromTestCase(GradleMinebenchRoutingTest))
    if not result.wasSuccessful():
        return 1
    print("Paper 26.3 addon compile probe self-tests passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
