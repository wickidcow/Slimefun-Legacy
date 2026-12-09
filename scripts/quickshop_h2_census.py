#!/usr/bin/env python3
"""Fixed-profile H2 denominator producer for trusted stopped test fixtures.

Operational CLI use refuses: no independently enforced process/filesystem
isolation profile is implemented. ``produce_fixture`` is test tooling, not
permission to open an operator store. A fixture flag cannot establish custody,
writer exclusion, an aligned runtime epoch, or migration/coverage acceptance.
"""
import hashlib
import json
import os
import re
import selectors
import signal
import stat
import subprocess
import time
from pathlib import Path

from quickshop_h2_projection import MAX_BYTES, validate_projection
from quickshop_h2_snapshot import MAX_STORE, verify_snapshot

H2_SHA256 = "d623cdc0f61d218cf549a8d09f1c391ff91096116b22e2475475fce4fbe72bd0"
H2_BYTES = 2_543_012
SOURCE = Path(__file__).parent / "quickshop-h2-fixture" / "QuickShopH2DenominatorReader.java"
MAX_WALL_SECONDS = 30.0
MAX_LOG_BYTES = 65_536


class FixtureRefusal(ValueError):
    """Coarse reason only: never expose raw provider messages or private rows."""


def _regular(path, limit):
    path = Path(os.path.abspath(path))
    for parent in path.parents:
        if not stat.S_ISDIR(parent.lstat().st_mode):
            raise FixtureRefusal("SYMLINK_OR_NON_DIRECTORY")
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or not 0 <= info.st_size <= limit:
        raise FixtureRefusal("INPUT_FILE_BOUND")
    return path


def _digest(path, limit):
    path = _regular(path, limit)
    before = path.stat()
    digest = hashlib.sha256()
    size = 0
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            size += len(block)
            if size > limit:
                raise FixtureRefusal("INPUT_FILE_BOUND")
            digest.update(block)
        opened = os.fstat(stream.fileno())
    after = path.stat()
    identity = lambda info: (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)
    if identity(before) != identity(opened) or identity(before) != identity(after):
        raise FixtureRefusal("INPUT_CHANGED")
    return {"bytes": size, "sha256": digest.hexdigest()}


def _write(path, raw):
    with Path(path).open("xb") as stream:
        os.fchmod(stream.fileno(), 0o600)
        stream.write(raw)


def _json(path, value):
    _write(path, (json.dumps(value, sort_keys=True, indent=2) + "\n").encode("utf-8"))


def _object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise FixtureRefusal("DUPLICATE_CHILD_RECEIPT_KEY")
    return result


def _copy(source, destination, limit, expected):
    source = _regular(source, limit)
    with source.open("rb") as stream, destination.open("xb") as output:
        os.fchmod(output.fileno(), 0o400)
        size = 0
        while block := stream.read(1024 * 1024):
            size += len(block)
            if size > limit:
                raise FixtureRefusal("COPY_BOUND")
            output.write(block)
    if _digest(destination, limit) != expected or _digest(source, limit) != expected:
        raise FixtureRefusal("COPY_CHANGED")


def _inventory(root):
    result = {}
    for path in sorted(root.rglob("*")):
        if len(result) > 100:
            raise FixtureRefusal("UNEXPECTED_CHILD_FILES")
        mode = path.lstat().st_mode
        if stat.S_ISDIR(mode):
            continue
        if not stat.S_ISREG(mode):
            raise FixtureRefusal("UNEXPECTED_CHILD_FILE_TYPE")
        relative = path.relative_to(root).as_posix()
        limit = MAX_STORE + 12288 if relative == "snapshot.zip" else MAX_BYTES
        result[relative] = _digest(path, limit)
    return result


def _run_bounded(command, cwd, environment, seconds):
    """Launch no shell; retain bounded logs and terminate its isolated process group."""
    if os.name != "posix" or type(seconds) not in (int, float) or not 0 < seconds <= MAX_WALL_SECONDS:
        raise FixtureRefusal("PROCESS_PROFILE")
    started = time.monotonic()
    process = subprocess.Popen(command, cwd=cwd, env=environment, stdin=subprocess.DEVNULL,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True)
    logs = {"stdout": bytearray(), "stderr": bytearray()}
    reason = None
    session_id = group_id = None
    try:
        session_id, group_id = os.getsid(process.pid), os.getpgid(process.pid)
        if session_id != process.pid or group_id != process.pid:
            raise FixtureRefusal("PROCESS_WITNESS")
        with selectors.DefaultSelector() as selector:
            for name, pipe in (("stdout", process.stdout), ("stderr", process.stderr)):
                os.set_blocking(pipe.fileno(), False)
                selector.register(pipe, selectors.EVENT_READ, name)
            while selector.get_map():
                remaining = seconds - (time.monotonic() - started)
                if remaining <= 0:
                    reason = "PROCESS_TIMEOUT"
                    break
                for key, _ in selector.select(min(remaining, 0.05)):
                    block = os.read(key.fileobj.fileno(), 8192)
                    if not block:
                        selector.unregister(key.fileobj)
                        continue
                    output = logs[key.data]
                    if len(output) + len(block) > MAX_LOG_BYTES:
                        output.extend(block[:MAX_LOG_BYTES - len(output)])
                        reason = "PROCESS_OUTPUT_BOUND"
                        break
                    output.extend(block)
                if reason:
                    break
            if reason is None:
                remaining = seconds - (time.monotonic() - started)
                if remaining <= 0:
                    reason = "PROCESS_TIMEOUT"
                else:
                    try:
                        process.wait(timeout=remaining)
                    except subprocess.TimeoutExpired:
                        reason = "PROCESS_TIMEOUT"
    except (OSError, FixtureRefusal):
        reason = "PROCESS_WITNESS"
    finally:
        if process.poll() is None or reason:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        process.wait(timeout=5)
        process.stdout.close()
        process.stderr.close()
    return {"pid": process.pid, "session_id": session_id, "process_group_id": group_id,
            "process_terminated": True, "exit_code": process.returncode, "reason": reason,
            "wall_seconds": round(time.monotonic() - started, 6),
            "stdout": bytes(logs["stdout"]), "stderr": bytes(logs["stderr"])}


def _process_receipt(work, name, result):
    result = dict(result)
    for stream in ("stdout", "stderr"):
        raw = result.pop(stream)
        _write(work / (name + "-" + stream + ".log"), raw)
        result[stream + "_bytes"] = len(raw)
        result[stream + "_sha256"] = hashlib.sha256(raw).hexdigest()
    _json(work / (name + "-process.json"), result)
    return result


def produce_fixture(source, archive, source_sha256, archive_sha256, driver, java_home, work,
                    *, wall_seconds=MAX_WALL_SECONDS):
    """Run the actual reader only on a caller-controlled, trusted stopped fixture.

    This importable fixture API always reports operational acceptance refused.
    ``work`` must be fresh private scratch outside this checkout and both input
    directories. The JVM receives only
    the detached archive and hashes, never the original source path or host
    credentials. This is not OS-enforced filesystem/network isolation.
    """
    work = Path(os.path.abspath(work))
    repository = Path(os.path.abspath(Path(__file__).parent.parent))
    if work.is_relative_to(repository):
        raise FixtureRefusal("WORK_MUST_BE_OUTSIDE_REPOSITORY")
    for original in (source, archive, driver):
        if work.is_relative_to(Path(os.path.abspath(original)).parent):
            raise FixtureRefusal("WORK_MUST_NOT_CHANGE_INPUT_DIRECTORY")
    for parent in work.parents:
        if parent.exists() and not stat.S_ISDIR(parent.lstat().st_mode):
            raise FixtureRefusal("WORK_ANCESTOR")
    work.mkdir(mode=0o700, parents=False, exist_ok=False)
    receipt = {"format": "hikari-h2-fixture-census-receipt-v1", "status": "FIXTURE_PRODUCER_REFUSED",
               "scope": "TRUSTED_STOPPED_FIXTURE_ONLY", "operational_acceptance": "REFUSED_UNQUALIFIED_ISOLATION",
               "os_isolation_guarantee": False, "epoch_verified": False,
               "migration_verified": False, "total_coverage": "UNVERIFIED"}
    before = None
    copied = None
    baseline = None
    try:
        if type(wall_seconds) not in (int, float) or not 0 < wall_seconds <= MAX_WALL_SECONDS:
            raise FixtureRefusal("PROCESS_PROFILE")
        if os.name != "posix" or not re.fullmatch(r"/[A-Za-z0-9_./+\-]+", str(work)):
            raise FixtureRefusal("FIXTURE_PATH_PROFILE")
        before = verify_snapshot(source, archive, source_sha256, archive_sha256)
        receipt["snapshot_before"] = before
        source = _regular(source, MAX_STORE)
        archive = _regular(archive, MAX_STORE + 12288)
        driver = _regular(driver, H2_BYTES)
        if _digest(driver, H2_BYTES) != {"bytes": H2_BYTES, "sha256": H2_SHA256}:
            raise FixtureRefusal("DRIVER_IDENTITY")
        java_home = Path(os.path.abspath(java_home))
        java = _regular(java_home / "bin/java", 1024 * 1024)
        javac = _regular(java_home / "bin/javac", 1024 * 1024)
        receipt["toolchain"] = {"java": _digest(java, 1024 * 1024),
                                "javac": _digest(javac, 1024 * 1024),
                                "release": _digest(java_home / "release", 65536)}
        receipt["reader_source"] = _digest(SOURCE, 128 * 1024)
        receipt["driver"] = _digest(driver, H2_BYTES)
        child = work / "child"
        child.mkdir(mode=0o700)
        (child / "tmp").mkdir(mode=0o700)
        (child / "home").mkdir(mode=0o700)
        (child / "classes").mkdir(mode=0o700)
        copied = child / "snapshot.zip"
        _copy(archive, copied, MAX_STORE + 12288,
              {"bytes": before["archive_bytes"], "sha256": archive_sha256})
        _copy(driver, child / "h2.jar", H2_BYTES, receipt["driver"])
        environment = {"LANG": "C.UTF-8", "LC_ALL": "C.UTF-8", "PATH": str(java_home / "bin")}
        compile_command = [str(javac), "-J-Xmx128m", "-J-XX:ActiveProcessorCount=2", "-J-XX:-UsePerfData",
                           "--release", "21", "-Xlint:all", "-Werror", "-encoding", "UTF-8",
                           "-d", str(child / "classes"), str(SOURCE)]
        _json(work / "compile-command.json", compile_command)
        compiled = _run_bounded(compile_command, child, environment, MAX_WALL_SECONDS)
        receipt["compile"] = _process_receipt(work, "compile", compiled)
        if compiled["reason"] or compiled["exit_code"] != 0:
            raise FixtureRefusal("COMPILE_REFUSED")
        if _digest(SOURCE, 128 * 1024) != receipt["reader_source"]:
            raise FixtureRefusal("SOURCE_CHANGED")
        baseline = _inventory(child)
        _json(work / "child-before.json", baseline)
        verified_copy = verify_snapshot(source, copied, source_sha256, archive_sha256)
        if verified_copy != before:
            raise FixtureRefusal("COPY_VERIFICATION")
        command = [str(java), "-Xms16m", "-Xmx128m", "-XX:MaxMetaspaceSize=64m",
                   "-XX:ReservedCodeCacheSize=32m", "-XX:ActiveProcessorCount=2", "-XX:-UsePerfData",
                   "-Djava.io.tmpdir=" + str(child / "tmp"), "-Duser.home=" + str(child / "home"),
                   "-cp", str(child / "classes") + os.pathsep + str(child / "h2.jar"),
                   "QuickShopH2DenominatorReader", archive_sha256, source_sha256]
        # Private receipt intentionally records this detached-only command, not the source store path.
        _json(work / "reader-command.json", command)
        run = _run_bounded(command, child, environment, wall_seconds)
        receipt["reader_process"] = _process_receipt(work, "reader", run)
        if run["reason"]:
            raise FixtureRefusal(run["reason"])
        try:
            child_result = json.loads(run["stdout"].decode("utf-8"), object_pairs_hook=_object)
        except (UnicodeError, ValueError):
            raise FixtureRefusal("INVALID_CHILD_RECEIPT") from None
        if not isinstance(child_result, dict):
            raise FixtureRefusal("INVALID_CHILD_RECEIPT")
        receipt["reader"] = child_result
        if run["exit_code"] != 0 or child_result.get("status") != "FIXTURE_PRODUCER_PASS":
            raise FixtureRefusal("READER_REFUSED")
        if (run["stderr"] or child_result.get("epoch_verified") is not False
                or child_result.get("migration_verified") is not False
                or child_result.get("os_isolation_guarantee") is not False
                or child_result.get("total_coverage") != "UNVERIFIED"
                or child_result.get("snapshot_sha256") != archive_sha256
                or child_result.get("source_sha256") != source_sha256
                or child_result.get("driver_sha256") != H2_SHA256):
            raise FixtureRefusal("CHILD_RECEIPT_IDENTITY")
        projection = child / "projection.json"
        identity = _digest(projection, MAX_BYTES)
        if (identity["sha256"] != child_result.get("projection_sha256")
                or identity["bytes"] != child_result.get("projection_bytes")):
            raise FixtureRefusal("PROJECTION_IDENTITY")
        with projection.open("rb") as stream:
            raw = stream.read(MAX_BYTES + 1)
        mapped, unmapped, shared = validate_projection(raw, identity["sha256"])
        if (any(not parent or not data for _, parent, data, _ in mapped.values())
                or child_result.get("parent_rows") != len(mapped) + len(unmapped)
                or child_result.get("mapped_rows") != len(mapped)):
            raise FixtureRefusal("INCOMPLETE_OR_CONTRADICTORY_PROJECTION")
        receipt["projection"] = identity
        receipt["snapshot_denominator"] = {
            "persisted_mapped": len(mapped), "persisted_unmapped_parents": len(unmapped),
            "persisted_id_union": len(mapped.keys() | unmapped),
            "persisted_shared_pointer_parents": len(shared),
            "persisted_shared_pointer_unmapped": len(shared & unmapped)}
        receipt["independent_projection_validation"] = "PASS"
        receipt["status"] = "FIXTURE_PRODUCER_PASS"
    except (ValueError, OSError, RuntimeError) as failure:
        receipt["reason"] = str(failure) if isinstance(failure, FixtureRefusal) else "FIXTURE_INPUT_OR_IO_REFUSED"
    finally:
        if before is not None:
            try:
                after = verify_snapshot(source, archive, source_sha256, archive_sha256)
                if after != before:
                    raise FixtureRefusal("SOURCE_OR_ARCHIVE_CHANGED")
                receipt["snapshot_after"] = after
                if copied is not None:
                    receipt["child_snapshot_after"] = verify_snapshot(source, copied, source_sha256, archive_sha256)
                if baseline is not None:
                    final = _inventory(work / "child")
                    _json(work / "child-after.json", final)
                    if any(final.get(name) != identity for name, identity in baseline.items()):
                        raise FixtureRefusal("CHILD_INPUT_CHANGED")
                    if set(final) - set(baseline) - {"projection.json", "projection.pending.json"}:
                        raise FixtureRefusal("UNEXPECTED_CHILD_FILE")
                receipt["input_bytes_unchanged"] = True
            except (ValueError, OSError):
                receipt["status"] = "FIXTURE_PRODUCER_REFUSED"
                receipt["reason"] = "POST_RUN_IDENTITY_REFUSED"
                # Keep the child's unaccepted forensic receipt, never an accepted denominator.
                receipt.pop("snapshot_denominator", None)
                receipt.pop("projection", None)
                receipt.pop("independent_projection_validation", None)
        _json(work / "receipt.json", receipt)
    return receipt


def main():
    # No --fixture flag can turn absent OS isolation into operational acceptance.
    print(json.dumps({"status": "REFUSED", "reason": "NO_QUALIFIED_PROCESS_ISOLATION_PROFILE",
                      "scope": "OPERATIONAL_CENSUS_UNAVAILABLE", "total_coverage": "UNVERIFIED",
                      "epoch_verified": False, "migration_verified": False}, sort_keys=True))
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
