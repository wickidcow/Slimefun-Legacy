"""Check final companion metadata separately from static archive validation."""
import hashlib
import re

REPOSITORY = "wickidcow/SFL_RP_Official"
HOSTED_ALIAS = "SlimefunLegacyRP.zip"
OWNER_RECORDS = f"https://github.com/{REPOSITORY}/blob/5b5619ad7ad2be2b024c52ea10bd4cceec4f958f/review/evidence/"
BEDROCK_DEFERRAL = OWNER_RECORDS + "v84-owner-bedrock-visual-deferral.md"
OFFICIAL_RUNS = f"https://github.com/{REPOSITORY}/actions/runs/"
FINAL_MODELS = "0fc0b458c1bde09d22dbf5f21f5449a524c0c9bd8dad1e308f718466dfdd8107"
FINAL_GEYSER = "7415cb935b7079719688797e1e1a0c0f39aac3c6018cd730f3cc8bf52554c3c9"
DEFERRED_SOURCE = {
    "staged_geyser_sha256": "80f09d20715f925e82c0c23d0a19dee484aa1df2b66dc4e4edc24796895a1e69",
    "java_sha256": "c0f4d9dc0c5044f655bfc12757246b6185ee06eea74248ed1b5db3997452cd21",
    "models_sha256": "fbae515996690d991e703ba0d52a31b2d642d7b653fe7b59fbec6c523b95dbe4",
    "model_map_sha256": "b7f8a5c3fc7ff2d1f377c84c4d7792301fbc0dde313dc28da0a93abcdf01972c",
    "bedrock_mcpack_sha256": "98d5aad27023c74789cbc233cb80925ca141cbf8b5f54617473d434a5976735f",
    "official_source_commit": "ae7384f5664d94b5ad023e725defc96ed47f7b56",
    "official_staging_run": 49460754253,
}
# SHA-256 of the sorted Geyser-Spigot/ lines from the staged SHA256SUMS.txt.
# Includes all 23 mapping files (including skulls) and the complete 1.0.11 mcpack.
DEFERRED_RUNTIME = "c09ab02223446cacd5e8072858d0277d2d27344968814798b65e3baa6e0f1012"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive(value):
    return type(value) is int and value > 0


def reviewed_pins(manifest, names, review, historical_geyser):
    """Bind staging evidence to reviewed files without assuming a public release."""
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
    if BEDROCK_DEFERRAL in evidence.values():
        require(len(set(evidence.values())) == len(review)
                and evidence["bedrock_client"] == BEDROCK_DEFERRAL
                and evidence["java_client"] == OWNER_RECORDS + "v84-owner-java-visual-acceptance.md"
                and evidence["distribution_rights"] == OWNER_RECORDS + "v84-owner-distribution-attestation.md"
                and evidence["official_source"] == OFFICIAL_RUNS + str(DEFERRED_SOURCE["official_staging_run"])
                and evidence["geyser_runtime"] == OFFICIAL_RUNS + "49565619450",
                "Invalid evidence for deferred Bedrock review")
        require(pins["java"]["sha256"] == DEFERRED_SOURCE["java_sha256"]
                and pins["models"]["sha256"] == FINAL_MODELS
                and pins["geyser"]["sha256"] == FINAL_GEYSER
                and manifest.get("model_map_sha256") == DEFERRED_SOURCE["model_map_sha256"]
                and isinstance(manifest.get("slimefun_mcpack"), dict)
                and manifest["slimefun_mcpack"].get("sha256") == DEFERRED_SOURCE["bedrock_mcpack_sha256"],
                "Bedrock deferral refers to another Java pack, model companion, Geyser ZIP, map or mcpack")


def approved_source(manifest, names, review, historical_geyser):
    """Validate committed pins only; the publisher must still verify remote bytes."""
    require(type(manifest.get("schema")) is int and manifest["schema"] == 1
            and manifest.get("release") == "4.1.84"
            and manifest.get("status") == "VERIFIED", "v84 pack set not qualified")
    reviewed_pins(manifest, names, review, historical_geyser)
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
    source_keys = set(names) | {"hosted_alias"}
    require(isinstance(ids, dict) and set(ids) == source_keys
            and all(positive(value) for value in ids.values()) and len(set(ids.values())) == len(source_keys),
            "Missing or duplicate official pack asset IDs")
    return source


def bedrock_review(manifest, members, provenance, armor, receipt):
    """The visual deferral only covers a metadata-only successor of the reviewed pack."""
    evidence = manifest["review_evidence"]
    deferred = evidence["bedrock_client"] == BEDROCK_DEFERRAL
    require(all(isinstance(record, dict) for record in (provenance, armor, receipt)),
            "Invalid Geyser acceptance records")
    if not deferred:
        require(all(record.get("bedrock_client") != "OWNER_DEFERRED" for record in (provenance, armor, receipt)),
                "Missing exact owner evidence for deferred Bedrock review")
        if manifest["slimefun_mcpack"]["sha256"] != DEFERRED_SOURCE["bedrock_mcpack_sha256"]:
            return None
    status = "OWNER_DEFERRED" if deferred else "VERIFIED"
    expected = {"status": "VERIFIED_FOR_PUBLICATION", "distribution_rights": "CLEARED",
                "java_client": "VERIFIED", "geyser_runtime": "VERIFIED", "bedrock_client": status}
    require(all(record.get(k) == v for record in (provenance, armor) for k, v in expected.items())
            and armor.get("publication_allowed") is True
            and armor.get("mcpack_sha256") == manifest["slimefun_mcpack"]["sha256"]
            and armor.get("model_map_sha256") == manifest["model_map_sha256"],
            "Geyser provenance or armor acceptance differs from the approved review")
    require(type(receipt.get("schema")) is int and receipt["schema"] == 1
            and receipt.get("release") == "4.1.84"
            and receipt.get("status") == "APPROVED_FOR_JOINT_METADATA_FINALIZATION"
            and receipt.get("review_evidence") == evidence
            and receipt.get("bedrock_client") == status
            and receipt.get("final_models_zip_sha256") == manifest["assets"]["models"]["sha256"],
            "Geyser finalization evidence differs from the approved review")
    if deferred:
        require(receipt.get("source") == DEFERRED_SOURCE
                and type(receipt["source"]["official_staging_run"]) is int
                and receipt.get("stage_zip_sha256") == DEFERRED_SOURCE["staged_geyser_sha256"],
                "Bedrock deferral lacks the exact staging receipt")
        lines = "".join(row["sha256"] + "  " + name + "\n" for name, row in sorted(members.items())
                        if name.startswith("Geyser-Spigot/"))
        require(hashlib.sha256(lines.encode()).hexdigest() == DEFERRED_RUNTIME,
                "Bedrock deferral does not cover changed Geyser runtime files")
    return status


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
