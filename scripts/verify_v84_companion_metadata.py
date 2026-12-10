"""Check final companion metadata separately from static archive validation."""
import re

REPOSITORY = "wickidcow/SFL_RP_Official"
HOSTED_ALIAS = "SlimefunLegacyRP.zip"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive(value):
    return type(value) is int and value > 0


def approved_source(manifest, names, review, historical_geyser):
    """Validate committed pins only; the publisher must still verify remote bytes."""
    require(type(manifest.get("schema")) is int and manifest["schema"] == 1
            and manifest.get("release") == "4.1.84"
            and manifest.get("status") == "VERIFIED", "v84 pack set not qualified")
    evidence = manifest.get("review_evidence")
    require(isinstance(evidence, dict) and set(evidence) == review
            and all(isinstance(value, str) and value.strip() for value in evidence.values()),
            "Incomplete v84 pack review evidence")
    pins = manifest.get("assets")
    require(isinstance(pins, dict) and set(pins) == set(names), "Incomplete v84 asset pins")
    for key, name in names.items():
        pin = pins[key]
        require(isinstance(pin, dict) and pin.get("name") == name and positive(pin.get("size"))
                and isinstance(pin.get("sha256"), str) and re.fullmatch(r"[0-9a-f]{64}", pin["sha256"]),
                "Invalid v84 exact asset pin: " + key)
    require(pins["geyser"]["sha256"] != historical_geyser, "Historical Geyser carry refused")
    source = manifest.get("official_source")
    require(isinstance(source, dict) and set(source) == {
        "repository", "release_tag", "release_id", "source_commit", "asset_ids"},
        "Missing exact official v84 source")
    require(source["repository"] == REPOSITORY, "Unexpected pack source repository")
    tag = source["release_tag"]
    match = re.fullmatch(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)", tag) if isinstance(tag, str) else None
    require(match is not None and tuple(map(int, match.groups())) > (4, 0, 3),
            "Historical or nonstable pack source tag refused")
    commit = source["source_commit"]
    require(positive(source["release_id"]) and isinstance(commit, str) and re.fullmatch(r"[0-9a-f]{40}", commit),
            "Invalid exact official release or source commit")
    ids = source["asset_ids"]
    # The compatibility download has its own asset ID but the same SHA as
    # the Java pack. It is not a sixth asset on the core release.
    source_keys = set(names) | {"hosted_alias"}
    require(isinstance(ids, dict) and set(ids) == source_keys
            and all(positive(value) for value in ids.values()) and len(set(ids.values())) == len(source_keys),
            "Missing or duplicate official pack asset IDs")
    return source


def companion_problems(mapping, java_sha, provenance, mcpack_sha, version):
    """Return unresolved metadata problems; staging may report them, final may not."""
    problems = []
    headers = [line for line in mapping.decode("utf-8").splitlines()
               if re.match(r"^\s*#\s*Java pack SHA-256\s*:", line, re.IGNORECASE)]
    if headers != ["# Java pack SHA-256: " + java_sha]:
        problems.append("YAML Java pack SHA-256 header missing, ambiguous or stale")
    if provenance.get("slimefun_mcpack_sha256") != mcpack_sha:
        problems.append("Geyser provenance mcpack digest differs")
    recorded = provenance.get("legacy_pack_version")
    if (not isinstance(recorded, list) or any(type(part) is not int for part in recorded)
            or recorded != version):
        problems.append("Geyser provenance pack version differs")
    return problems
