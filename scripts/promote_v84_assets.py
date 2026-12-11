"""Fail-closed local promotion of already verified v84 release inputs.

The caller must own both directories exclusively. Rollback is conditional on
observed inode identity; this is not a cross-process filesystem transaction.
"""
import hashlib
import os
import stat


def identity(path):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode):
        raise ValueError(f"Not a regular release file: {path.name}")
    return info.st_dev, info.st_ino


def fingerprint(path):
    before = identity(path)
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if identity(path) != before:
        raise ValueError(f"Release file replaced while hashing: {path.name}")
    return digest


def promote(staged, dist, inputs, companions, expected):
    """Link only validated files, checking the final layout and rolling back our links."""
    inputs, companions = set(inputs), tuple(companions)
    names = inputs | set(companions)
    if (len(names) != len(inputs) + len(companions) or set(expected) != names
            or any(not name or name in (".", "..") or "/" in name or "\\" in name for name in names)):
        raise ValueError("Invalid release promotion names")
    if {p.name for p in dist.iterdir()} != inputs or {p.name for p in staged.iterdir()} != names:
        raise ValueError("Release layout changed before promotion")
    for name in sorted(names):
        if fingerprint(staged / name) != expected[name]:
            raise ValueError(f"Staged release bytes changed: {name}")
    for name in sorted(inputs):
        if fingerprint(dist / name) != expected[name]:
            raise ValueError(f"Release input changed: {name}")
    linked = []
    try:
        for name in companions:
            source, target = staged / name, dist / name
            source_identity = identity(source)
            os.link(source, target, follow_symlinks=False)
            linked.append((target, source_identity))
            if identity(target) != source_identity:
                raise ValueError(f"Promoted release file replaced: {name}")
        if {p.name for p in dist.iterdir()} != names:
            raise ValueError("Final v84 asset set differs")
        for name in sorted(names):
            if fingerprint(dist / name) != expected[name]:
                raise ValueError(f"Promoted release bytes differ: {name}")
    except BaseException as error:
        cleanup = []
        for path, original in reversed(linked):
            try:
                if identity(path) == original:
                    path.unlink()
                else:
                    cleanup.append(path.name + " replaced; preserved")
            except FileNotFoundError:
                continue
            except (OSError, ValueError) as failure:
                cleanup.append(f"{path.name}: {failure}")
        if cleanup:
            error.add_note("Release promotion cleanup incomplete: " + "; ".join(cleanup))
        raise
