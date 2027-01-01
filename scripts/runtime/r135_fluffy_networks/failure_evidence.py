"""Retain one failed, stopped, disposable Paper runtime without changing it.

This is evidence retention, never a gameplay PASS or a repair. No Java process is
started, no database/NBT file is interpreted, and no environment dump is taken.
The caller owns shutdown, the original exception, and Curios configuration restore.
"""
from __future__ import annotations

from contextlib import contextmanager
import datetime
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import tarfile


MAX_ENTRIES = 30_000
MAX_TOTAL_BYTES = 2 * 1024 * 1024 * 1024
MAX_METADATA_BYTES = 16 * 1024 * 1024
MAX_JDK_FILE_BYTES = 1024 * 1024 * 1024
KNOWN_FIFOS = frozenset({"first.stdin", "second.stdin"})
CONFIG_PATH = "plugins/Slimefun/configSFLAddons.yml"
SOURCE_PATHS = (
    "scripts/runtime/r135_fluffy_networks/run_probe.py",
    "scripts/runtime/r135_fluffy_networks/failure_evidence.py",
    "scripts/runtime/r135_fluffy_networks/R135FluffyNetworksProbe.java",
    "scripts/runtime/r135_fluffy_networks/plugin.yml",
    ".github/workflows/paper-26.3-full-stack.yml",
    "scripts/full_stack_runtime_smoke.sh",
    "gradle.properties",
    "compatibility/sfl-addon-release-matrix.json",
    "compatibility/r161-official-addon-releases.json",
    "compatibility/r162-official-addon-releases.json",
    "compatibility/r163-official-addon-releases.json",
    "compatibility/r164-official-addon-releases.json",
    "compatibility/r165-official-addon-releases.json",
    "compatibility/r166-official-addon-releases.json",
    "compatibility/r167-official-addon-releases.json",
    "compatibility/r168-official-addon-releases.json",
    "compatibility/r169-official-addon-releases.json",
    "compatibility/r170-official-addon-releases.json",
    "compatibility/r171-official-addon-releases.json",
    "compatibility/r172-official-addon-releases.json",
    "compatibility/r173-official-addon-releases.json",
    "compatibility/r174-official-addon-releases.json",
    "compatibility/r175-official-addon-releases.json",
    "compatibility/r176-official-addon-releases.json",
    "compatibility/r177-official-addon-releases.json",
    "compatibility/r178-official-addon-releases.json",
    "compatibility/r179-official-addon-releases.json",
    "compatibility/r180-official-addon-releases.json",
    "compatibility/r181-official-addon-releases.json",
    "compatibility/r182-official-addon-releases.json",
    "compatibility/r183-official-addon-releases.json",
    "compatibility/r184-official-addon-releases.json",
    "compatibility/r185-official-addon-releases.json",
    "scripts/prepare_v84_r161.py",
    "scripts/r158_official_addons.py",
    "scripts/verify_addon_bytecode.py",
)
_DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC
_FILE_FLAGS = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC


class RetentionError(RuntimeError):
    """Secondary retention failure; the caller must preserve its original error."""


def _require(condition, message):
    # These checks must remain effective under python -O.
    if not condition:
        raise RetentionError(message)


def _json_bytes(value):
    raw = (json.dumps(value, sort_keys=True, indent=2, allow_nan=False) + "\n").encode("utf-8")
    _require(len(raw) <= MAX_METADATA_BYTES, "Retention metadata exceeds its byte limit")
    return raw


def _digest(raw):
    return hashlib.sha256(raw).hexdigest()


def _fingerprint(info):
    return (info.st_dev, info.st_ino, info.st_mode, info.st_nlink,
            info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def _directory_identity(fd):
    info = os.fstat(fd)
    return {"device": info.st_dev, "inode": info.st_ino}


def _same_directory(path, fd):
    with _absolute_directory(path) as current:
        _require(_directory_identity(current) == _directory_identity(fd),
                 f"Evidence directory path was replaced: {path.name}")


def _absolute(path):
    path = Path(path)
    _require(path.is_absolute() and ".." not in path.parts, "An absolute path without parent traversal is required")
    return path


def _parts(relative):
    path = PurePosixPath(relative)
    _require(not path.is_absolute() and path.parts and
             all(part not in ("", ".", "..") for part in path.parts), "Invalid relative evidence path")
    return path.parts


@contextmanager
def _absolute_directory(path):
    path = _absolute(path)
    fd = os.open("/", _DIR_FLAGS)
    try:
        for part in path.parts[1:]:
            child = os.open(part, _DIR_FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


@contextmanager
def _parent(root_fd, relative):
    parts = _parts(relative)
    fd = os.dup(root_fd)
    try:
        for part in parts[:-1]:
            child = os.open(part, _DIR_FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd, parts[-1]
    finally:
        os.close(fd)


def _stat_relative(root_fd, relative):
    with _parent(root_fd, relative) as (parent_fd, name):
        return os.stat(name, dir_fd=parent_fd, follow_symlinks=False)


def _regular(info, label):
    _require(stat.S_ISREG(info.st_mode), f"Not a regular evidence file: {label}")
    _require(info.st_nlink == 1, f"Hard-linked evidence file refused: {label}")


@contextmanager
def _regular_file(root_fd, relative, expected=None):
    with _parent(root_fd, relative) as (parent_fd, name):
        before = os.stat(name, dir_fd=parent_fd, follow_symlinks=False)
        _regular(before, relative)
        if expected is not None:
            _require(_fingerprint(before) == expected, f"Evidence changed before reading: {relative}")
        fd = os.open(name, _FILE_FLAGS, dir_fd=parent_fd)
        try:
            opened = os.fstat(fd)
            _regular(opened, relative)
            _require(_fingerprint(opened) == _fingerprint(before), f"Evidence replaced while opening: {relative}")
            with os.fdopen(fd, "rb", closefd=False) as stream:
                yield stream, opened
            _require(_fingerprint(os.fstat(fd)) == _fingerprint(opened), f"Evidence changed while reading: {relative}")
            after = os.stat(name, dir_fd=parent_fd, follow_symlinks=False)
            _require(_fingerprint(after) == _fingerprint(opened), f"Evidence replaced after reading: {relative}")
        finally:
            os.close(fd)


def _scan(root_fd):
    entries = {"": {"type": "directory", "fingerprint": _fingerprint(os.fstat(root_fd))}}
    total = 0

    def visit(fd, prefix):
        nonlocal total
        before = _fingerprint(os.fstat(fd))
        names = sorted(os.listdir(fd))
        for name in names:
            relative = f"{prefix}/{name}" if prefix else name
            _require(len(entries) < MAX_ENTRIES, "Runtime inventory exceeds its entry limit")
            info = os.stat(name, dir_fd=fd, follow_symlinks=False)
            if stat.S_ISDIR(info.st_mode):
                kind = "directory"
            elif stat.S_ISREG(info.st_mode):
                _regular(info, relative)
                kind = "file"
                total += info.st_size
                _require(total <= MAX_TOTAL_BYTES, "Runtime files exceed the total byte limit")
            elif stat.S_ISFIFO(info.st_mode) and relative in KNOWN_FIFOS:
                kind = "control_fifo"
            else:
                raise RetentionError(f"Symlink or unexpected special entry refused: {relative}")
            entries[relative] = {"type": kind, "fingerprint": _fingerprint(info)}
            if kind == "directory":
                child = os.open(name, _DIR_FLAGS, dir_fd=fd)
                try:
                    _require(_fingerprint(os.fstat(child)) == _fingerprint(info), f"Directory replaced: {relative}")
                    visit(child, relative)
                finally:
                    os.close(child)
        _require(names == sorted(os.listdir(fd)) and before == _fingerprint(os.fstat(fd)),
                 f"Runtime inventory changed during scan: {prefix or '.'}")

    visit(root_fd, "")
    return entries


def _read_small(root_fd, relative):
    with _regular_file(root_fd, relative) as (stream, info):
        _require(info.st_size <= MAX_METADATA_BYTES, f"Metadata file too large: {relative}")
        raw = stream.read(MAX_METADATA_BYTES + 1)
        _require(len(raw) == info.st_size, f"Metadata file changed: {relative}")
        return raw


def _hash_file(root_fd, relative, limit=MAX_JDK_FILE_BYTES):
    with _regular_file(root_fd, relative) as (stream, info):
        _require(info.st_size <= limit, f"Provenance file exceeds its byte limit: {relative}")
        digest = hashlib.sha256()
        count = 0
        while chunk := stream.read(1024 * 1024):
            count += len(chunk)
            _require(count <= limit, f"Provenance file grew beyond its byte limit: {relative}")
            digest.update(chunk)
        _require(count == info.st_size, f"Provenance file changed size: {relative}")
        return {"bytes": count, "sha256": digest.hexdigest()}


def _jdk_identity(java):
    # Tool caches may expose JAVA_HOME through an architecture-directory alias.
    # Resolve only this caller-supplied JDK root. Runtime/source/bundle paths and
    # every file beneath the resolved JDK retain their no-follow protections.
    requested_home = java.parent.parent
    resolved_home = requested_home.resolve(strict=True)
    with _absolute_directory(resolved_home) as jdk_fd:
        def check_home():
            _require(requested_home.resolve(strict=True) == resolved_home,
                     "JDK home alias target changed during provenance capture")
            _same_directory(resolved_home, jdk_fd)

        check_home()
        identity = {
            "provenance": "Observed JDK release and executable/modules bytes; no Java process launched",
            "java_path": str(java), "requested_home": str(requested_home),
            "resolved_home": str(resolved_home),
            "resolved_java_path": str(resolved_home / "bin" / java.name),
            "directory_identity": _directory_identity(jdk_fd),
            "java": _hash_file(jdk_fd, "bin/" + java.name),
            "modules": _hash_file(jdk_fd, "lib/modules"),
        }
        release = _read_small(jdk_fd, "release")
        identity["release"] = {"bytes": len(release), "sha256": _digest(release)}
        check_home()
        return identity, release


def _git_identity(repo_root):
    result = subprocess.run(
        ["git", "--no-optional-locks", "-C", str(repo_root), "rev-parse", "HEAD", "HEAD^{tree}"],
        capture_output=True, text=True, timeout=10, check=False,
    )
    lines = result.stdout.splitlines()
    _require(result.returncode == 0 and len(lines) == 2 and
             all(re.fullmatch(r"[0-9a-f]{40}", line) for line in lines), "Cannot bind checkout commit/tree")
    return {"checkout_commit": lines[0], "checkout_tree": lines[1],
            "scope": "Checkout identity; archived source bytes are independently hashed, including local edits"}


def _process_context(evidence):
    _require(isinstance(evidence, dict) and evidence.get("result") == "FAIL", "Only a failed native result may be retained")
    for key in ("error", "error_type", "failure_stage"):
        _require(isinstance(evidence.get(key), str) and evidence[key], f"Missing original failure field: {key}")
    process = evidence.get("process")
    _require(isinstance(process, dict), "Missing process lifecycle metadata")
    for key in ("started", "terminated", "log_closed"):
        _require(type(process.get(key)) is bool, f"Invalid process lifecycle field: {key}")
    _require(process["log_closed"], "Refusing capture before native log closure")
    if process["started"]:
        _require(process["terminated"], "Refusing capture of a running native process")
        _require(type(process.get("pid")) is int and process["pid"] > 0, "Started process has no valid PID")
        _require(type(process.get("exit_code")) is int, "Terminated process has no actual exit code")
        state = "POST_PROCESS_EXIT"
    else:
        _require(not process["terminated"], "Unstarted process cannot claim termination")
        _require(process.get("pid") is None and process.get("exit_code") is None,
                 "Unstarted process must not claim a PID or exit code")
        state = "PRELAUNCH_FAILURE_NO_PROCESS"
    # A JSON round trip freezes the caller's record, with no references to mutable dictionaries.
    return state, json.loads(_json_bytes(evidence))


class _HashingReader:
    def __init__(self, stream):
        self.stream = stream
        self.digest = hashlib.sha256()
        self.count = 0

    def read(self, size):
        raw = self.stream.read(size)
        self.digest.update(raw)
        self.count += len(raw)
        return raw


class _Archive:
    def __init__(self, tar):
        self.tar = tar
        self.entries = {}
        self.bytes = 0

    def _admit(self, name, size):
        _parts(name)
        _require(name not in self.entries, f"Duplicate archive member: {name}")
        _require(len(self.entries) < MAX_ENTRIES, "Archive exceeds its entry limit")
        self.bytes += size
        _require(self.bytes <= MAX_TOTAL_BYTES, "Archive exceeds its total byte limit")

    def directory(self, name):
        self._admit(name, 0)
        member = tarfile.TarInfo(name)
        member.type = tarfile.DIRTYPE
        member.mode = 0o700
        self.tar.addfile(member)
        self.entries[name] = {"type": "directory", "archived": True}

    def data(self, name, raw):
        self._admit(name, len(raw))
        member = tarfile.TarInfo(name)
        member.size = len(raw)
        member.mode = 0o600
        self.tar.addfile(member, io.BytesIO(raw))
        self.entries[name] = {"type": "file", "archived": True, "bytes": len(raw), "sha256": _digest(raw)}

    def file(self, name, root_fd, relative, expected=None):
        with _regular_file(root_fd, relative, expected) as (stream, info):
            self._admit(name, info.st_size)
            reader = _HashingReader(stream)
            member = tarfile.TarInfo(name)
            member.size = info.st_size
            member.mode = 0o600
            self.tar.addfile(member, reader)
            _require(reader.count == info.st_size and stream.read(1) == b"", f"File size changed while archiving: {relative}")
            self.entries[name] = {"type": "file", "archived": True,
                                  "bytes": reader.count, "sha256": reader.digest.hexdigest()}

    def fifo(self, name):
        self._admit(name, 0)
        self.entries[name] = {"type": "control_fifo", "archived": False,
                              "reason": "Known closed startup control pipe; metadata only; never opened"}


def _write_exclusive(dir_fd, name, raw):
    fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600, dir_fd=dir_fd)
    try:
        with os.fdopen(fd, "wb", closefd=False) as output:
            output.write(raw)
            output.flush()
            os.fsync(fd)
    finally:
        os.close(fd)


def _replace_json(dir_fd, name, value):
    temporary = name + ".partial"
    raw = _json_bytes(value)
    _write_exclusive(dir_fd, temporary, raw)
    os.rename(temporary, name, src_dir_fd=dir_fd, dst_dir_fd=dir_fd)
    os.fsync(dir_fd)
    return _digest(raw)


def _verify_archive(output_fd, name, inventory_raw):
    inventory = json.loads(inventory_raw)
    expected = {name: row for name, row in inventory["entries"].items() if row["archived"]}
    seen = set()
    with _regular_file(output_fd, name) as (stream, _):
        with tarfile.open(fileobj=stream, mode="r|gz") as archive:
            for member in archive:
                _require(member.name not in seen, "Duplicate archive member during verification")
                seen.add(member.name)
                if member.name == "archive-inventory.json":
                    _require(member.isfile(), "Archive inventory is not a regular file")
                    source = archive.extractfile(member)
                    _require(source is not None and source.read(MAX_METADATA_BYTES + 1) == inventory_raw,
                             "Embedded archive inventory differs")
                    continue
                _require(member.name in expected, "Unexpected archive member during verification")
                row = expected[member.name]
                if row["type"] == "directory":
                    _require(member.isdir(), "Archive directory type mismatch")
                else:
                    _require(member.isfile() and member.size == row["bytes"], "Archive file size/type mismatch")
                    source = archive.extractfile(member)
                    _require(source is not None, "Cannot read archived regular file")
                    digest = hashlib.sha256()
                    count = 0
                    while chunk := source.read(1024 * 1024):
                        count += len(chunk)
                        digest.update(chunk)
                    _require(count == row["bytes"] and digest.hexdigest() == row["sha256"], "Archive member digest mismatch")
    _require(seen == set(expected) | {"archive-inventory.json"}, "Archive inventory is incomplete")


def capture_failure(work: Path, *, repo_root: Path, java: Path, bundle: Path,
                    evidence: dict, original_config: bytes | None) -> dict:
    """Archive one immutable failed observation; raises only secondary retention errors."""
    repo_root, work, java, bundle = map(_absolute, (repo_root, work, java, bundle))
    _require(work == repo_root / "build/full-stack-26.3", "Refusing runtime outside exact disposable Paper 26.3 path")
    _require(java.parent.name == "bin", "A JDK bin/java path is required")
    _require(bundle.is_relative_to(repo_root), "Bundle provenance must be a regular repository-local file")
    _require(original_config is None or isinstance(original_config, bytes), "Original config must be bytes or None")
    if original_config is not None:
        _require(len(original_config) <= MAX_METADATA_BYTES, "Original config exceeds metadata limit")
    process_state, frozen_evidence = _process_context(evidence)
    output_path = repo_root / "build/full-stack-26.3-failure-evidence"
    result = {"schema": 1, "status": "IN_PROGRESS", "runtime_result": "FAIL", "process_state": process_state,
              "output_dir": str(output_path), "runtime_dir": str(work), "repo_root": str(repo_root),
              "archive": str(output_path / "runtime-state.tar.gz"),
              "inventory": str(output_path / "archive-inventory.json"),
              "manifest": str(output_path / "manifest.json"),
              "seed_interpretation": "NOT_DECODED", "restoration": {"status": "PENDING"}}
    with _absolute_directory(repo_root) as root_fd:
        with _parent(root_fd, "build/full-stack-26.3") as (build_fd, runtime_name):
            runtime_fd = os.open(runtime_name, _DIR_FLAGS, dir_fd=build_fd)
            try:
                # Exclusive sibling output prevents recursive archives and stale-evidence reuse.
                os.mkdir(output_path.name, mode=0o700, dir_fd=build_fd)
                output_fd = os.open(output_path.name, _DIR_FLAGS, dir_fd=build_fd)
                try:
                    _replace_json(output_fd, "capture-status.json", result)
                    try:
                        before = _scan(runtime_fd)
                        active_config = _read_small(runtime_fd, CONFIG_PATH)
                        source_identity = _git_identity(repo_root)
                        jdk, release = _jdk_identity(java)
                        context = {"schema": 1, "runtime_result": "FAIL", "process_state": process_state,
                                   "captured_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                                   "evidence": frozen_evidence, "source": source_identity,
                                   "seed_interpretation": "NOT_DECODED",
                                   "binary_provenance": "Installed/remapped bytes only; not a loaded-class attestation",
                                   "github": {key: value for key in ("GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")
                                              if re.fullmatch(r"[0-9]{1,20}", value := os.environ.get(key, ""))},
                                   "original_config": {"provided": original_config is not None,
                                                       "sha256": _digest(original_config) if original_config is not None else None},
                                   "active_config": {"bytes": len(active_config), "sha256": _digest(active_config)}}
                        bundle_relative = bundle.relative_to(repo_root).as_posix()
                        bundle_source = bundle.with_name("bundle-source.txt").relative_to(repo_root).as_posix()
                        try:
                            _stat_relative(root_fd, bundle_source)
                        except FileNotFoundError:
                            has_bundle_source = False
                        else:
                            has_bundle_source = True
                        context["bundle_source_text"] = "RETAINED" if has_bundle_source else "ABSENT"
                        context_raw = _json_bytes(context)
                        temporary = "runtime-state.tar.gz.partial"
                        archive_fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC,
                                             0o600, dir_fd=output_fd)
                        try:
                            with os.fdopen(archive_fd, "wb", closefd=False) as stream:
                                with tarfile.open(fileobj=stream, mode="w:gz", compresslevel=6) as tar:
                                    writer = _Archive(tar)
                                    for relative, row in sorted(before.items()):
                                        name = "runtime" + ("/" + relative if relative else "")
                                        if row["type"] == "directory":
                                            writer.directory(name)
                                        elif row["type"] == "control_fifo":
                                            writer.fifo(name)
                                        else:
                                            writer.file(name, runtime_fd, relative, row["fingerprint"])
                                    writer.data("failure-context.json", context_raw)
                                    if original_config is not None:
                                        writer.data("configuration/original-configSFLAddons.yml", original_config)
                                    writer.data("provenance/jdk/release", release)
                                    writer.data("provenance/jdk/identity.json", _json_bytes(jdk))
                                    for relative in SOURCE_PATHS:
                                        writer.file("provenance/source/" + relative, root_fd, relative)
                                    writer.file("provenance/bundle/" + bundle.name, root_fd, bundle_relative)
                                    if has_bundle_source:
                                        writer.file("provenance/bundle/bundle-source.txt", root_fd, bundle_source)
                                    inventory = {"schema": 1, "runtime_result": "FAIL", "entries": writer.entries,
                                                 "total_regular_bytes": writer.bytes,
                                                 "inventory_self_excluded": True}
                                    inventory_raw = _json_bytes(inventory)
                                    # The inventory cannot hash itself; its exact bytes are separately bound.
                                    member = tarfile.TarInfo("archive-inventory.json")
                                    member.size = len(inventory_raw)
                                    member.mode = 0o600
                                    tar.addfile(member, io.BytesIO(inventory_raw))
                                stream.flush()
                                os.fsync(archive_fd)
                        finally:
                            os.close(archive_fd)
                        _require(_scan(runtime_fd) == before, "Runtime inventory or file identity changed during capture")
                        _require(_fingerprint(os.stat(runtime_name, dir_fd=build_fd, follow_symlinks=False)) ==
                                 before[""]["fingerprint"], "Runtime root was replaced during capture")
                        _same_directory(repo_root, root_fd)
                        _same_directory(work, runtime_fd)
                        _same_directory(output_path, output_fd)
                        _verify_archive(output_fd, temporary, inventory_raw)
                        archive_identity = _hash_file(output_fd, temporary, MAX_TOTAL_BYTES + 64 * 1024 * 1024)
                        _write_exclusive(output_fd, "archive-inventory.json", inventory_raw)
                        os.rename(temporary, "runtime-state.tar.gz", src_dir_fd=output_fd, dst_dir_fd=output_fd)
                        os.fsync(output_fd)
                        result.update({"status": "CAPTURED_FAILURE", "archive_sha256": archive_identity["sha256"],
                                       "archive_bytes": archive_identity["bytes"], "inventory_sha256": _digest(inventory_raw),
                                       "failure_context_sha256": _digest(context_raw), "source": source_identity,
                                       "runtime_directory_identity": _directory_identity(runtime_fd),
                                       "output_directory_identity": _directory_identity(output_fd),
                                       "original_config_sha256": context["original_config"]["sha256"],
                                       "active_config_sha256": _digest(active_config),
                                       "regular_files": sum(row["type"] == "file" for row in writer.entries.values()),
                                       "regular_bytes": writer.bytes})
                        result["manifest_sha256"] = _replace_json(output_fd, "manifest.json", result)
                        _replace_json(output_fd, "capture-status.json", result)
                        return result
                    except Exception as error:
                        result.update({"status": "INCOMPLETE", "retention_error_type": type(error).__name__,
                                       "retention_error": str(error)})
                        try:
                            _replace_json(output_fd, "capture-status.json", result)
                        except Exception:
                            pass  # Never substitute a status-write error for the capture error.
                        raise
                finally:
                    os.close(output_fd)
            finally:
                os.close(runtime_fd)


def finalize_restoration(capture: dict, work: Path, original_config: bytes | None) -> dict:
    """Record post-context config bytes without modifying the frozen failure archive."""
    _require(isinstance(capture, dict) and capture.get("status") == "CAPTURED_FAILURE", "No completed failure capture to finalize")
    root, work = _absolute(capture["repo_root"]), _absolute(work)
    _require(work == root / "build/full-stack-26.3" and str(work) == capture["runtime_dir"], "Restoration runtime path mismatch")
    output_path = root / "build/full-stack-26.3-failure-evidence"
    _require(str(output_path) == capture["output_dir"], "Restoration output path mismatch")
    _require(original_config is None or isinstance(original_config, bytes), "Original config must be bytes or None")
    expected_original = _digest(original_config) if original_config is not None else None
    _require(expected_original == capture.get("original_config_sha256"), "Restoration original config differs from frozen input")
    with _absolute_directory(output_path) as output_fd:
        _require(_directory_identity(output_fd) == capture.get("output_directory_identity"),
                 "Restoration output directory was replaced")
        manifest_raw = _read_small(output_fd, "manifest.json")
        external = json.loads(manifest_raw)
        _require(_digest(manifest_raw) == capture["manifest_sha256"], "External capture manifest changed")
        for field in ("status", "archive_sha256", "inventory_sha256", "runtime_dir", "output_dir"):
            _require(external.get(field) == capture.get(field), "Capture/manifest identity mismatch")
        _require(_hash_file(output_fd, "runtime-state.tar.gz", MAX_TOTAL_BYTES + 64 * 1024 * 1024)["sha256"] ==
                 capture["archive_sha256"], "Frozen archive changed before restoration recording")
        _require(_digest(_read_small(output_fd, "archive-inventory.json")) == capture["inventory_sha256"], "Frozen inventory changed")
        with _absolute_directory(work) as runtime_fd:
            _require(_directory_identity(runtime_fd) == capture.get("runtime_directory_identity"),
                     "Restoration runtime directory was replaced")
            restored = _read_small(runtime_fd, CONFIG_PATH)
        _same_directory(output_path, output_fd)
        equal = restored == original_config if original_config is not None else None
        record = {"status": "RESTORED_MATCH" if equal else "RESTORED_MISMATCH" if equal is False else "NO_ORIGINAL_PROVIDED",
                  "restored_config": str(output_path / "restored-configSFLAddons.yml"),
                  "restored_bytes": len(restored), "restored_sha256": _digest(restored),
                  "original_sha256": expected_original, "original_equal": equal,
                  "archive_sha256": capture["archive_sha256"], "archive_unchanged": True}
        _write_exclusive(output_fd, "restored-configSFLAddons.yml", restored)
        _write_exclusive(output_fd, "restoration.json", _json_bytes(record))
        external["restoration"] = record
        capture["manifest_sha256"] = _replace_json(output_fd, "manifest.json", external)
        record["manifest_sha256"] = capture["manifest_sha256"]
        _replace_json(output_fd, "capture-status.json", {**capture, "restoration": record})
        return record
