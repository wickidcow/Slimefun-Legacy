"""Recheck the exact staged release bytes and source immediately before publication."""
import re

if __package__:
    from . import promote_v84_assets as promotion
else:
    import promote_v84_assets as promotion


def verify(dist, receipt, source, pins, inputs, remote_receipt):
    if not isinstance(receipt, dict) or receipt.get("source") != source:
        raise ValueError("Staged release source differs")
    expected = receipt.get("file_sha256")
    names = set(inputs) | set(pins)
    if (not isinstance(expected, dict) or set(expected) != names
            or any(not isinstance(value, str) or re.fullmatch(r"[0-9a-f]{64}", value) is None
                   for value in expected.values())):
        raise ValueError("Missing or invalid staged release fingerprints")
    if any(expected[name] != digest for name, digest in pins.items()):
        raise ValueError("Staged companion fingerprint differs from official pin")
    if receipt.get("assets") != remote_receipt():
        raise ValueError("Official pack source changed after staging")
    if not dist.is_dir() or dist.is_symlink() or {p.name for p in dist.iterdir()} != names:
        raise ValueError("Final staged release layout differs")
    for name in sorted(names):
        if promotion.fingerprint(dist / name) != expected[name]:
            raise ValueError(f"Staged release bytes changed before publication: {name}")
