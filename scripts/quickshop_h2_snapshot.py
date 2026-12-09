"""Offline byte-identity verifier for a private stopped-store H2 ZIP copy.

No database is opened. Hashes must be supplied independently. This does not
establish writer exclusion, capture epoch, schema, or migration readiness.
"""
import hashlib
import os
import re
import stat
import struct
import zipfile
from pathlib import Path

MAX_STORE = 256 * 1024 * 1024
MAX_DIRECTORY = 4096
CHUNK = 1024 * 1024


def _regular(path):
    path = Path(os.path.abspath(path))
    for parent in path.parents:
        if not stat.S_ISDIR(parent.lstat().st_mode):
            raise ValueError("non-directory or symlink ancestor")
    if not stat.S_ISREG(path.lstat().st_mode):
        raise ValueError("non-regular input")
    return path


def _identity(info):
    return (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def _check(stream, path, expected):
    if (_identity(os.fstat(stream.fileno())) != expected
            or _identity(path.lstat()) != expected or _regular(path) != path):
        raise ValueError("input identity changed")


def _digest(stream, limit):
    digest = hashlib.sha256()
    size = 0
    while block := stream.read(CHUNK):
        size += len(block)
        if size > limit:
            raise ValueError("input exceeds byte limit")
        digest.update(block)
    return size, digest.hexdigest()


def _companions(source):
    if any(p != source and p.name.lower().startswith("shops.")
           for p in source.parent.iterdir()):
        raise ValueError("unexpected store companion")


def _zip_payload(stream, size, expected):
    # Bound central-directory allocation before ZipFile parses it. This narrow
    # profile permits only one conventional, unencrypted, stored ZIP member.
    if size < 22:
        raise ValueError("invalid ZIP size")
    stream.seek(-22, os.SEEK_END)
    sig, disk, cd_disk, local, total, length, offset, comment = struct.unpack(
        "<4s4H2IH", stream.read(22))
    if (sig != b"PK\x05\x06" or disk or cd_disk or local != 1 or total != 1
            or comment or not 0 < length <= MAX_DIRECTORY or offset + length != size - 22):
        raise ValueError("unsupported ZIP directory")
    with zipfile.ZipFile(stream, "r") as archive:
        members = archive.infolist()
        if len(members) != 1:
            raise ValueError("unexpected ZIP member count")
        entry = members[0]
        if (entry.filename != "shops.mv.db" or entry.orig_filename != entry.filename
                or entry.header_offset != 0 or entry.flag_bits & 1
                or entry.compress_type != zipfile.ZIP_STORED
                or entry.file_size != entry.compress_size or entry.file_size != expected[0]
                or stat.S_IFMT(entry.external_attr >> 16) not in (0, stat.S_IFREG)):
            raise ValueError("unsupported ZIP member")
        with archive.open(entry, "r") as payload:
            if _digest(payload, MAX_STORE) != expected:
                raise ValueError("ZIP payload identity mismatch")


def verify_snapshot(source, archive, source_sha256, archive_sha256):
    """Return private byte evidence; raise on refusal, never open H2.

    The caller must independently establish a stopped, isolated store and
    exclusive custody. Stability observations cannot substitute for that.
    """
    for digest in (source_sha256, archive_sha256):
        if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise ValueError("missing independent SHA-256 pin")
    source, archive = _regular(source), _regular(archive)
    if source.name != "shops.mv.db" or source.parent == archive.parent:
        raise ValueError("requires separate snapshot directory")
    _companions(source)
    limit = MAX_STORE + MAX_DIRECTORY + 8192
    s0, a0 = _identity(source.lstat()), _identity(archive.lstat())
    if not 0 < s0[2] <= MAX_STORE or not 0 < a0[2] <= limit:
        raise ValueError("input exceeds size bounds")
    with source.open("rb") as src, archive.open("rb") as arc:
        _check(src, source, s0)
        _check(arc, archive, a0)
        before = _digest(src, MAX_STORE)
        if before != (s0[2], source_sha256) or _digest(arc, limit) != (a0[2], archive_sha256):
            raise ValueError("input digest mismatch")
        _zip_payload(arc, a0[2], before)
        src.seek(0)
        arc.seek(0)
        if _digest(src, MAX_STORE) != before or _digest(arc, limit) != (a0[2], archive_sha256):
            raise ValueError("input bytes changed")
        _companions(source)
        _check(src, source, s0)
        _check(arc, archive, a0)
    return {"source_bytes": s0[2], "source_sha256": source_sha256,
            "archive_bytes": a0[2], "archive_sha256": archive_sha256,
            "epoch_verified": False, "migration_verified": False}
