#!/usr/bin/env python3
"""Independently recheck an exported energy-capacity artifact without starting a server."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import sys
import zipfile


ROOT = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("energy_capacity_reviewed_runner", ROOT / "run_probe.py")
probe = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(probe)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def evidence_path(root, relative):
    path = Path(relative)
    probe.require(not path.is_absolute() and ".." not in path.parts
                  and path.parts and path.parts[0] == "evidence", "Unsafe evidence member path")
    target = (root / Path(*path.parts[1:])).resolve(strict=True)
    probe.require(target.is_relative_to(root.resolve()) and target.is_file(), "Evidence member leaves the artifact")
    return target


def verify(evidence, inputs=None, expected_manifest=None):
    evidence = evidence.resolve(strict=True)
    manifest_path = evidence / "manifest.json"
    if expected_manifest is not None:
        probe.require(re.fullmatch(r"[0-9a-f]{64}", expected_manifest) is not None
                      and probe.digest(manifest_path) == expected_manifest, "Artifact manifest digest differs")
    manifest = read(manifest_path)
    probe.require(manifest.get("schema") == 2 and manifest.get("result") == "PASS"
                  and manifest.get("binary_identity_retained") is True, "Completed exact-input native evidence is required")
    mode = manifest["expected_mode"]
    probe.expected_cases(mode)
    proof = manifest.get("proof_files")
    probe.require(isinstance(proof, dict) and proof, "Proof-file index is absent")
    actual = {"evidence/" + str(path.relative_to(evidence)) for path in evidence.rglob("*")
              if path.is_file() and path != manifest_path}
    probe.require(set(proof) == actual, "Exported artifact has missing or unindexed proof files")
    for name, identity in proof.items():
        path = evidence_path(evidence, name)
        probe.require(path.stat().st_size == identity["size"] and probe.digest(path) == identity["sha256"],
                      "Proof file differs: " + name)
    probe.require(isinstance(manifest.get("probe_sources"), dict)
                  and set(manifest["probe_sources"]) == set(probe.PROBE_SOURCES), "Executed source set is incomplete")
    for name, expected in manifest["probe_sources"].items():
        probe.require(probe.digest(ROOT / name) == probe.digest(evidence / "source" / name) == expected,
                      "Executed fixture source differs from the reviewed checkout/export")
    probe.require(manifest["helper"].get("source_sha256") == manifest["probe_sources"]["src/audit/NetworkAllocationProbe.java"],
                  "Compiled helper source does not match the executed Java source")
    if inputs is not None:
        probe.require(set(inputs) == {"core", "addon", "paper"}, "All original input JARs are required together")
        for role, path in inputs.items():
            identity = probe.jar_input(path)
            probe.require(all(identity[key] == manifest["inputs"][role][key] for key in ("size", "sha256")),
                          "Independently supplied original JAR differs: " + role)
        probe.verify_core_source(inputs["core"], manifest["core_source"])
    phases = manifest.get("phases")
    probe.require(isinstance(phases, list) and [phase.get("label") for phase in phases] == ["bootstrap", "transfers", "restart"],
                  "Native phase sequence is incomplete")
    failures = []
    for phase in phases:
        log = evidence_path(evidence, phase["log"])
        probe.require(phase.get("exit_code") == 0 and probe.digest(log) == phase["log_sha256"]
                      and "Stopping server" in log.read_text(encoding="utf-8", errors="replace"), "Normal native shutdown/log differs")
        classified = probe.inspect_log(log)
        probe.require(classified == phase["log_checks"], "Actual native log classification differs")
        failures.extend(classified["plugin_failures"])
        if phase["label"] != "bootstrap":
            report = read(evidence_path(evidence, phase["result_path"]))
            probe.require(report == phase["result"] and report.get("pid") == phase.get("pid"), "Actual process/receipt binding differs")
            probe.validate_context(report, manifest)
    seed, restart = (phase["result"] for phase in phases[1:])
    probe.require(read(evidence / "native/run-result.json") == seed
                  and read(evidence / "native/read-result.json") == restart, "Native raw reports differ from the phase evidence")
    validation = probe.validate_reports(seed, restart, mode, failures)
    probe.require(validation["accepted"] and validation == manifest["validation"], "Strict native case/assertion gate failed")
    accounting = probe.validate_accounting(seed, restart, mode)
    probe.require(accounting == manifest["accounting"], "Independently recomputed raw energy accounting differs")
    captures = {name: read(evidence / "native" / filename) for name, filename in (
        ("fixtures", "fixtures.json"), ("passive", "restart-encodings.json"), ("active", "restart-active-encodings.json"))}
    comparisons = probe.verify_item_streams(seed, restart, captures)
    summaries = {}
    for name, rows in comparisons.items():
        path = evidence / ("typed-native-" + name + "-comparisons.json")
        probe.require(read(path) == rows, "Complete typed native evidence differs: " + name)
        summaries[name] = {"items": len(rows), "raw_bytes_equal": sum(row["compressed_bytes_equal"] for row in rows),
                           "size": path.stat().st_size, "sha256": probe.digest(path)}
    probe.require(summaries == manifest["native_item_comparisons"], "Native item totals/digests differ")
    classes = 0
    for phase in phases[1:]:
        label = phase["label"]
        report = phase["result"]
        bindings = manifest["loaded_bindings"][label]
        probe.require(set(bindings) == set(probe.CLASS_INPUTS), "Loaded-class binding set is incomplete")
        for name, (role, class_name) in probe.CLASS_INPUTS.items():
            identity = manifest["helper"] if role == "helper" else manifest["inputs"][role]
            observed = report["loaded_binaries"][name]
            binding = bindings[name]
            captured_class = evidence / "loaded" / label / (name + ".class")
            probe.require(observed.get("class_name") == class_name
                          and probe.digest(captured_class) == observed.get("class_sha256") == binding.get("class_sha256")
                          and binding.get("input_sha256") == identity["sha256"]
                          and binding.get("loaded_sha256") == observed.get("sha256"), "Actual loaded-class provenance differs")
            original_name = Path(probe.INSTALLED[role]).name
            loaded_path = Path(observed["path"])
            probe.require(loaded_path.name == original_name, "Loaded class came from an unexpected plugin filename")
            if binding["mode"] == "direct":
                probe.require(observed["sha256"] == identity["sha256"] and observed["size"] == identity["size"],
                              "Direct loaded JAR identity differs")
                if inputs is not None and role in inputs:
                    with zipfile.ZipFile(inputs[role]) as archive:
                        raw = archive.read(class_name.replace(".", "/") + ".class")
                    probe.require(hashlib.sha256(raw).hexdigest() == binding["class_sha256"],
                                  "Captured direct-loaded class differs from the reviewed original")
            else:
                probe.require(binding["mode"] == "paper-remapped" and loaded_path.parent.name == ".paper-remapped",
                              "Unknown loaded-JAR transformation")
                index_path = evidence / "loaded" / label / "paper-remap-index.json"
                index = read(index_path)
                probe.require(probe.digest(index_path) == binding["index_sha256"]
                              and index.get("hashes", {}).get(identity["sha256"].upper()) == original_name
                              and index.get("mappingsHash", "").lower() == binding["mappings_sha256"],
                              "Paper remap does not bind the reviewed original input")
            classes += 1
    return {"result": "PASS", "mode": mode, "manifest_sha256": probe.digest(manifest_path),
            "source_commit": manifest["core_source"], "addon_source": manifest["addon_source"],
            "runtime": manifest["runtime"], "accounting_trajectories": len(accounting), "loaded_classes": classes,
            "input_jars_independently_rechecked": inputs is not None, "native_item_comparisons": summaries}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path)
    parser.add_argument("--manifest-sha256")
    for role in ("core", "addon", "paper"):
        parser.add_argument("--" + role, type=Path)
    args = parser.parse_args()
    supplied = {role: getattr(args, role) for role in ("core", "addon", "paper") if getattr(args, role)}
    result = verify(args.evidence, supplied or None, args.manifest_sha256)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as failure:
        print(f"Native energy evidence review failed: {failure}", file=sys.stderr)
        sys.exit(1)
