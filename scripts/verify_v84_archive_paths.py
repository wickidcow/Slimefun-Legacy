"""Portable extraction-path checks for the separate v84 pack archives.

Read-only; rejects ambiguous paths before a pack is distributed. This is not a
sandbox, a decompression limit, or proof of client/runtime compatibility.
"""
import re
import stat
import unicodedata

_DEVICE = re.compile(r"(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])", re.IGNORECASE)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def verify_archive_paths(archive):
    """Require ordinary files/directories with unambiguous portable paths."""
    seen = set()
    prefixes = {}
    for entry in archive.infolist():
        name = entry.filename
        require(entry.orig_filename == name and name not in seen,
                "Duplicate or truncated ZIP member: " + repr(entry.orig_filename))
        seen.add(name)
        is_dir = entry.is_dir()
        parts = (name[:-1] if is_dir else name).split('/')
        for part in parts:
            require(part and part not in ('.', '..') and not part.endswith((' ', '.'))
                    and not any(c in '<>:"\\|?*' or ord(c) < 32 or ord(c) == 127 for c in part)
                    and not _DEVICE.fullmatch(part.split('.', 1)[0].rstrip(' ')),
                    "Unsafe portable ZIP member: " + repr(name))
        if entry.create_system == 3:
            kind = stat.S_IFMT(entry.external_attr >> 16)
            require(kind in (0, stat.S_IFDIR if is_dir else stat.S_IFREG),
                    "Nonordinary ZIP member: " + repr(name))
        require(not (entry.flag_bits & 1), "Encrypted ZIP member: " + repr(name))
        # Register implicit parent directories too: A/x and a/y are ambiguous
        # even if neither directory has its own central-directory entry.
        for end in range(1, len(parts) + 1):
            path = '/'.join(parts[:end])
            key = unicodedata.normalize('NFC', path.casefold())
            record = (path, is_dir or end < len(parts))
            prior = prefixes.setdefault(key, record)
            require(prior == record, "Ambiguous portable ZIP path: " + repr(path)
                    + " conflicts with " + repr(prior[0]))
    return len(seen)
