"""Offline regression checks for the pinned Maven installer."""
import hashlib
import io
import os
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
import unittest


class MavenDistributionTests(unittest.TestCase):
    """Exercise the Actions installer without requiring a network or a Java runtime."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.runner = self.root / "runner temp"
        self.runner.mkdir()
        self.path = self.root / "github_path"
        self.path.write_text("existing\n", encoding="utf-8")
        self.calls = self.root / "calls"
        self.archive = self.runner / "apache-maven-3.10.2-bin.tar.gz"
        # Use a tiny distribution with a known digest only in this disposable installer.
        fixture = self.root / "fixture.tgz"
        with tarfile.open(fixture, "w:gz") as tar:
            payload = b'#!/bin/sh\necho "Apache Maven 3.10.2"\n'
            entry = tarfile.TarInfo("apache-maven-3.10.2/bin/mvn")
            entry.size, entry.mode = len(payload), 0o755
            tar.addfile(entry, io.BytesIO(payload))
        pin = hashlib.sha512(fixture.read_bytes()).hexdigest()
        source = Path(__file__).with_name("install_maven_3_10.sh").read_text(encoding="utf-8")
        source, count = re.subn(r"(?m)^MAVEN_SHA512=[0-9a-f]{128}$", "MAVEN_SHA512=" + pin, source)
        self.assertEqual(1, count)
        self.script = self.root / "install.sh"
        self.script.write_text(source, encoding="utf-8")
        curl = self.root / "curl"
        curl.write_text("""#!/usr/bin/env bash
set -eu
echo "$*" >> "$PWD/arguments"
while (( $# )); do
    case "$1" in
        --output) file=$2; shift ;;
        https://*) url=$1 ;;
    esac
    shift
done
echo "$url" >> "$PWD/calls"
if [[ "$url" == "$ACCEPT" ]]; then
    cp fixture.tgz "$file"
    exit 0
fi
echo 'partial' > "$file"
if [[ "$url" == https://downloads.apache.org/* ]]; then exit 22; fi
exit 28
""", encoding="utf-8")
        curl.chmod(0o755)

    def run_installer(self, accept):
        env = dict(os.environ, PATH=str(self.root) + os.pathsep + os.environ["PATH"],
                   RUNNER_TEMP=str(self.runner), GITHUB_PATH=str(self.path), ACCEPT=accept)
        result = subprocess.run(["bash", str(self.script)], cwd=self.root, env=env,
                                capture_output=True, text=True, timeout=10)
        return result, self.calls.read_text(encoding="utf-8").splitlines()

    def test_central_recovers_rotated_release_and_archive_timeout(self):
        central = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.2/" + self.archive.name
        result, calls = self.run_installer(central)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([
            "https://downloads.apache.org/maven/maven-3/3.10.2/binaries/" + self.archive.name,
            "https://archive.apache.org/dist/maven/maven-3/3.10.2/binaries/" + self.archive.name,
            central,
        ], calls)
        for options in (self.root / "arguments").read_text().splitlines():
            self.assertIn("--connect-timeout 10", options)
            self.assertIn("--max-time 60", options)
            self.assertIn("--retry-max-time 30", options)
            self.assertIn("--proto =https", options)
        roots = list(self.runner.glob("slimefun-maven-*"))
        self.assertEqual(1, len(roots))
        self.assertEqual(["existing", str(roots[0] / "apache-maven-3.10.2/bin")], self.path.read_text().splitlines())
        self.assertEqual((roots[0] / self.archive.name).read_bytes(), (self.root / "fixture.tgz").read_bytes())

    def test_archive_success_skips_central(self):
        archive = "https://archive.apache.org/dist/maven/maven-3/3.10.2/binaries/" + self.archive.name
        result, calls = self.run_installer(archive)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, len(calls))
        self.assertEqual(archive, calls[-1])

    def test_corrupt_download_stops_before_extraction_or_path_change(self):
        (self.root / "fixture.tgz").write_bytes(b"corrupt")
        result, calls = self.run_installer("https://downloads.apache.org/maven/maven-3/3.10.2/binaries/"
                                           + self.archive.name)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(calls))
        self.assertIn("SHA-512", result.stderr)
        self.assertEqual([], list(self.runner.iterdir()))
        self.assertEqual("existing\n", self.path.read_text())

    def test_wrong_version_cannot_publish_or_reuse_a_previous_installation(self):
        old = self.runner / "apache-maven-3.10.2"
        old.mkdir()
        (old / "sentinel").write_text("preserve")
        # A version with a shared prefix must not match 3.10.2.
        self.script.write_text(self.script.read_text().replace(
            '"$maven_bin/mvn" --version', 'echo "Apache Maven 3.10.20"'))
        result, calls = self.run_installer("https://downloads.apache.org/maven/maven-3/3.10.2/binaries/"
                                           + self.archive.name)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(calls))
        self.assertEqual([old], list(self.runner.iterdir()))
        self.assertEqual("preserve", (old / "sentinel").read_text())
        self.assertEqual("existing\n", self.path.read_text())

    def test_exhaustion_cannot_install_a_preexisting_archive(self):
        self.archive.write_bytes((self.root / "fixture.tgz").read_bytes())
        result, calls = self.run_installer("none")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(3, len(calls))
        self.assertEqual([self.archive], list(self.runner.iterdir()))
        self.assertEqual(self.archive.read_bytes(), (self.root / "fixture.tgz").read_bytes())
        self.assertEqual("existing\n", self.path.read_text())
