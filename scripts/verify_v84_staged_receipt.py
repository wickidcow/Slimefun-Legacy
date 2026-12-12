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


def verify_runtime_pair(runtime, source, core, bundle):
    """Bind publication to the earlier independent exact-runtime receipt."""
    if (not isinstance(runtime, dict) or type(runtime.get("schema")) is not int
            or runtime["schema"] != 1 or runtime.get("status") != "PASS"
            or not isinstance(source, str) or re.fullmatch(r"[0-9a-f]{40}", source) is None
            or runtime.get("source") != source):
        raise ValueError("Missing successful exact-source runtime evidence")
    inputs = runtime.get("release_inputs")
    if not isinstance(inputs, dict) or set(inputs) != {"core", "bundle"}:
        raise ValueError("Missing exact runtime pair identities")
    for role, path in (("core", core), ("bundle", bundle)):
        row = inputs[role]
        if (not isinstance(row, dict) or set(row) != {"bytes", "sha256"}
                or type(row["bytes"]) is not int or row["bytes"] <= 0
                or not isinstance(row["sha256"], str)
                or re.fullmatch(r"[0-9a-f]{64}", row["sha256"]) is None):
            raise ValueError(f"Invalid runtime input identity: {role}")
        if promotion.fingerprint(path) != row["sha256"] or path.stat().st_size != row["bytes"]:
            raise ValueError(f"Release input differs from tested runtime bytes: {role}")

    # Check what each independent verifier actually inspected, even if the outer
    # summary has been refreshed alongside a different pair of staged files.
    for key, status in (("native", "PASS_EXACT_RELEASE_NATIVE_PAIR"), ("full_stack", "PASS")):
        section = runtime.get(key)
        if (not isinstance(section, dict) or type(section.get("schema")) is not int
                or section["schema"] != 1 or section.get("status") != status
                or section.get("source") != source):
            raise ValueError(f"Missing successful exact-source {key} verification")
        for role, row in inputs.items():
            tested = section.get(role)
            if tested != row or type(tested["bytes"]) is not int:
                raise ValueError(f"Runtime {key} evidence differs for {role}")
    monitor = runtime.get("live_monitor")
    if (not isinstance(monitor, dict) or monitor.get("status") != "PASS_EXACT_RELEASE_LIVE_MONITOR"
            or monitor.get("source") != source or monitor.get("core_sha256") != inputs["core"]["sha256"]):
        raise ValueError("Runtime live_monitor evidence differs for core")


def main():
    import argparse
    import json
    from pathlib import Path

    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"Duplicate runtime receipt key: {key}")
            result[key] = value
        return result

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-receipt", type=Path, required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--core", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    args = parser.parse_args()
    runtime = json.loads(args.runtime_receipt.read_bytes(), object_pairs_hook=unique)
    verify_runtime_pair(runtime, args.source, args.core, args.bundle)
    print("Final core and addon bundle match the exact tested runtime pair.")


if __name__ == "__main__":
    main()
