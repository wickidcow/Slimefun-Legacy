#!/usr/bin/env python3
"""Exact-artifact admission for a non-publishing final 26.4 addon diagnostic."""
import argparse
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import zipfile

CORE = (9014273, "f8faf93c331a8b9b9115886a93bd1cacf27af6b30830974e3b5a41e520f25ab8")
CORE_SOURCE = "597bb0d7b41f649da2ae871780773bef8996562d"
CORE_HEAD = "f08b284175c20802d64d54a0e305af98759b802f"
MAP = "ba69b7f29ddbfd608d5abf62448ecef96efb19735d479f0e5930e630daa49757"
COHORT = (34966595, "479b2213cd81c17c00dd12045bc10d4a16a9d3695be6a786c52eeea9d4753961")
BUNDLE = (26849249, "19365cb637604fa7d9bdcc7917f5517e04d56bb6c54010b7246c8581f09ac6fb")
BUNDLE_SOURCE = "011e93d7cbff6417bdbca380cb77e0c57a502b45"
BUNDLE_NAME = "Albion-v84-DIAGNOSTIC-NOT-FOR-PRODUCTION.zip"
EXCLUDED = "wickidcow/WorldEditSlimefun"
RUNS = {
    "core": (48216590947, 16243512741, CORE_HEAD, CORE),
    "cohort": (48211085793, 16241106410, BUNDLE_SOURCE, COHORT),
}
REPO = "wickidcow/Slimefun-Legacy"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def exact(raw, pin, label):
    require((len(raw), digest(raw)) == pin, "Wrong exact bytes: " + label)


def unique_json(raw):
    def pairs(entries):
        out = {}
        for key, value in entries:
            require(key not in out, "Duplicate JSON key: " + key)
            out[key] = value
        return out
    return json.loads(raw, object_pairs_hook=pairs)


def archive(raw):
    jar = zipfile.ZipFile(io.BytesIO(raw))
    try:
        names = jar.namelist()
        require(0 < len(names) <= 50000 and len(names) == len(set(names))
                and sum(info.file_size for info in jar.infolist()) <= 256 * 1024 * 1024,
                "Duplicate or oversized ZIP")
        require(all(n and not PurePosixPath(n).is_absolute() and "\\" not in n
                    and ".." not in PurePosixPath(n).parts for n in names), "Unsafe ZIP member")
        require(jar.testzip() is None, "ZIP CRC failure")
    except Exception:
        jar.close()
        raise
    return jar


def scalar(text, key):
    pattern = rf"(?m)^{key}:\s*['\"]?([A-Za-z0-9_.+\-]+)['\"]?\s*$"
    matches = re.findall(pattern, text)
    require(len(matches) == 1, "Ambiguous descriptor scalar: " + key)
    return matches[0]


def verify_receipt(key, run, artifact):
    run_id, artifact_id, head, pin = RUNS[key]
    require(run.get("id") == run_id and run.get("head_sha") == head
            and run.get("repository", {}).get("full_name") == REPO
            and run.get("head_repository", {}).get("full_name") == REPO
            and run.get("status") == "completed" and run.get("conclusion") == "success"
            and run.get("run_attempt") == 1, "Wrong successful source run: " + key)
    require(artifact.get("id") == artifact_id and artifact.get("expired") is False
            and artifact.get("size_in_bytes") == pin[0] and artifact.get("digest") == "sha256:" + pin[1]
            and artifact.get("workflow_run", {}).get("id") == run_id
            and artifact.get("workflow_run", {}).get("head_sha") == head,
            "Wrong exact artifact receipt: " + key)


def admit(core, outer):
    exact(core, CORE, "current core")
    exact(outer, COHORT, "previous passing diagnostic archive")
    with archive(core) as jar:
        require(scalar(jar.read("plugin.yml").decode(), "name") == "Slimefun"
                and scalar(jar.read("plugin.yml").decode(), "version") == "4.1.83",
                "Wrong development core descriptor")
        require(jar.read("git.properties").decode().splitlines().count("git.source.commit=" + CORE_SOURCE) == 1,
                "Wrong exact compiled core source")
        require(digest(jar.read("item-models.yml")) == MAP, "Stale core item mappings")
    with archive(outer) as wrapper:
        require(set(wrapper.namelist()) == {BUNDLE_NAME, "Slimefun-Legacy-DIAGNOSTIC.jar",
                "admission.json", "core-source.txt", "core.sha256"}, "Wrong previous diagnostic layout")
        bundle = wrapper.read(BUNDLE_NAME)
        exact(bundle, BUNDLE, "previous addon bundle")
        admission = unique_json(wrapper.read("admission.json"))
        require(wrapper.read("core-source.txt").decode().strip() == BUNDLE_SOURCE,
                "Wrong previous diagnostic source")
    with archive(bundle) as jar:
        manifest = unique_json(jar.read("SF_ADDON_MANIFEST.json"))
        require(manifest == admission and manifest.get("core_source_commit") == BUNDLE_SOURCE
                and manifest.get("bundle_revision") == 160
                and manifest.get("build_mode") == "albion-diagnostic-overlay"
                and manifest.get("eligible_for_release") is False, "Wrong previous cohort manifest")
        rows = manifest["addons"]
        require(len(rows) == len({r["repository"] for r in rows}) == len({r["jar"] for r in rows}) == 45,
                "Wrong exact addon roster")
        require({r["jar"] for r in rows} == {n for n in jar.namelist() if n.endswith(".jar")},
                "Unexpected addon JAR roster")
        selected, excluded, names = [], [], set()
        for row in rows:
            name = row["jar"]
            require(Path(name).name == name and re.fullmatch(r"[0-9a-f]{40}", row["commit"]),
                    "Invalid addon path or source")
            raw = jar.read(name)
            require(digest(raw) == row["sha256"], "Addon digest mismatch: " + name)
            with archive(raw) as plugin:
                descriptors = [p for p in ("plugin.yml", "paper-plugin.yml") if p in plugin.namelist()]
                require(len(descriptors) == 1, "Missing or ambiguous addon descriptor: " + name)
                desc = plugin.read(descriptors[0]).decode()
                plugin_name, version = scalar(desc, "name"), scalar(desc, "version")
                require(version == row["version"] and plugin_name.casefold() not in names,
                        "Addon descriptor mismatch: " + name)
                names.add(plugin_name.casefold())
            record = {"repository": row["repository"], "name": plugin_name, "version": version,
                      "jar": name, "commit": row["commit"], "sha256": row["sha256"]}
            if row["repository"] == EXCLUDED:
                require(plugin_name == "WorldEditSlimefun", "Unexpected WorldEdit adapter identity")
                excluded.append(dict(record, reason="Final-26.4 WorldEdit provider not qualified"))
            else:
                selected.append(dict(record, bytes=raw))
        require(len(selected) == 44 and len(excluded) == 1, "Wrong diagnostic exclusion")
    report = {"scope": "FINAL_26_4_ALPHA_44_ADDON_DIAGNOSTIC_ONLY", "eligible_for_release": False,
              "full_45_qualified": False, "core_head": CORE_HEAD, "core_source": CORE_SOURCE,
              "core_sha256": CORE[1], "model_map_sha256": MAP, "previous_bundle_sha256": BUNDLE[1],
              "previous_bundle_source": BUNDLE_SOURCE, "excluded": excluded,
              "selected": [{k: v for k, v in row.items() if k != "bytes"} for row in selected]}
    return selected, report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "cohort", "receipt-dir", "pin", "launcher", "work-dir", "admission"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    for key in RUNS:
        verify_receipt(key, unique_json((args.receipt_dir / (key + "-run.json")).read_bytes()),
                       unique_json((args.receipt_dir / (key + "-artifact.json")).read_bytes()))
    selected, report = admit(args.core.read_bytes(), args.cohort.read_bytes())
    with args.admission.open("x", encoding="utf-8") as output:
        json.dump(report, output, indent=2)
        output.write("\n")
    from scripts.paper_26_4_runtime_smoke import execute, load_pin
    from scripts.verify_paper_26_4_final_pin import verify_launcher
    pin = load_pin(args.pin)
    verify_launcher(pin, args.launcher)
    execute(pin, args.launcher.resolve(), args.core.resolve(), args.work_dir.resolve(), "java",
            addons=selected, cohort=report)


if __name__ == "__main__":
    main()
