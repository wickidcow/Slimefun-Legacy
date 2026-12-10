"""Verify retained 48546076395 worlds without substituting a new server run."""
import json
from pathlib import Path
import re
import sys
import tempfile
import zipfile

import version_lifetime as v
from chunk_status import region_statuses, require

RESULTS = {
    "paper-26.3-273": "ff8cdc95eff005cfe9f033860d8f03ac49d286c7ffc005d8163fd469c51844f4",
    "paper-26.4-58": "a5908d7d10b80b220f94e9fa8cdc117baad7d4cf2f8bd52fe52d7e75b290934d",
    "purpur-26.4-2663": "7efbcf5e40b0201255ffc87fec284af7959e9a6292321733b209c594b4631094",
}


def recheck(folder, runtime):
    src = folder / "result.json"
    require(v.paper.sha(src) == RESULTS[runtime], "different original report")
    report = json.loads(src.read_bytes())
    require(report["runtime"] == runtime and report["helper"] == v.HELPER, "wrong helper or runtime")
    require(v.paper.sha(folder / "compiled/POI695MatchedTicket.jar") == v.HELPER["jar_sha256"], "changed jar")
    maps = {}
    uid = None
    for label in (*v.matched.BOOTS, *v.matched.MODES):
        row = report["cases"][label]
        arm = label in v.matched.MODES
        path = folder / (label if arm else "template") / (label + ".console.log")
        require(v.paper.sha(path) == row["closed_log_sha256"], "changed log")
        require(row["label"] == label, "wrong label")
        v.audit(path.read_text(), row, runtime, uid)
        if not arm:
            require(row["accepted"] and row["regions"]["histogram"] == {"NOT_SAVED": 81}, "bootstrap")
            continue
        uid = uid or row["world"]
        require(uid == row["world"], "different initial world")
        if runtime == "paper-26.3-273":
            require(row["accepted"] and not row["errors"], "failed prior control")
        else:
            require(not row["accepted"] and row["errors"] ==
                    ["RuntimeError('missing/duplicate top-level Minecraft chunk Status')"],
                    "additional previous error")
        archive = folder / (label + "-stopped.zip")
        require(v.paper.sha(archive) == row["stopped_world"]["sha256"], "world checksum mismatch")
        with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(archive) as z:
            require(z.testzip() is None, "invalid stopped archive")
            region = Path(tmp) / "region"
            region.mkdir()
            for ent in z.infolist():
                if re.fullmatch(r"poi695-world/dimensions/minecraft/overworld/region/r\.[78]\.[78]\.mca", ent.filename):
                    require(0 < ent.file_size <= 32 * 1024 * 1024, "invalid region size")
                    with (region / Path(ent.filename).name).open("xb") as f:
                        f.write(z.read(ent))
            data = region_statuses(Path(tmp), 4, runtime)
        require(data["total"] == len(data["statuses"]) == 81 and data["central_status"] == "minecraft:full",
                "bad center or position count")
        if runtime == "paper-26.3-273":
            require(data == row["regions"], "changed historical result")
        maps[label] = data
    return {"runtime": runtime, "prior_result_sha256": RESULTS[runtime], "prior_outcome": report["outcome"],
            "scope": "Original fixed-seed helper only, stopped-world and log review", "regions": maps,
            "recheck": "PASS"}


if __name__ == "__main__":
    for runtime in RESULTS:
        row = recheck(Path(sys.argv[1]) / runtime, runtime)
        for mode, data in row["regions"].items():
            print(runtime, mode, data["histogram"])
        Path(runtime + "-review.json").write_text(json.dumps(row, indent=2, sort_keys=True) + "\n")
