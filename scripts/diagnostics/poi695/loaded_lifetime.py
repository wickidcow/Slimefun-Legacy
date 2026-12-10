"""Disposable #695 comparison, same fixed seed and lifetimes with the verified 44-addon cohort."""
import argparse
import os
from pathlib import Path
import re
import shutil

import experimental_264_cohort as cohort
import version_lifetime as control
from version_lifetime import matched, paper, require

CORE = Path("candidate/Slimefun-Legacy-doctor.jar")
BUNDLE = Path("bundle/SF_Addons_1.21.11-26.3.zip")


class Loaded:
    # Patched runtime bytes from all three helper-only controls in run 48546076395.
    PATCHED = {
        "paper-26.3-273": matched.PAPER_RUNTIME,
        "paper-26.4-58": "f8f9635581f02c456174ac7a7f0a8a29d25e32add2b122370c768bd0ed7ac02f",
        "purpur-26.4-2663": "f9d6f3eae1bf3aa9d3d4f0c034ffab60181da48f21621d862751fe9649f12d32",
    }

    def install(self, template, core=CORE, bundle=BUNDLE):
        plugins = template / "plugins"
        require(not any(plugins.iterdir()) and not (template / paper.WORLD_NAME).exists(),
                "loaded template must be fresh")
        require(paper.sha(core) == cohort.CORE == matched.CANDIDATE
                and cohort.smoke.core_version(core) == "4.1.83", "wrong combined candidate")
        addons = cohort.read_bundle(bundle)
        self.jars = {"Slimefun.jar": cohort.CORE, **{p["jar"]: p["sha256"] for p in addons}}
        self.versions = {"Slimefun": "4.1.83", **{p["name"]: p["version"] for p in addons}}
        require(len(self.jars) == len(self.versions) == 45 and matched.HELPER not in self.jars
                and "POI695MatchedTicket" not in self.versions, "wrong loaded roster")
        shutil.copyfile(core, plugins / "Slimefun.jar")
        for p in addons:
            (plugins / p["jar"]).write_bytes(p["bytes"])
        matched.verify_jars(template, self.jars)
        return {"bundle_sha256": cohort.BUNDLE, "revision": 160, "omitted": cohort.OMIT,
                "candidate": "360c4b083e3312b84c07a08c0ddb1298245d294d", "jars": self.jars,
                "versions": self.versions}

    def audit_plugins(self, text, row, counts, arm):
        expected = dict(self.versions)
        if arm:
            expected["POI695MatchedTicket"] = "1.0.0"
        require(len(expected) == 45 + arm and counts == [str(len(expected))], "wrong loaded plugin count")
        require(not cohort.smoke.FAILURES.search(text), "runtime error in loaded console")
        ready = text.index("Done (")
        stop = text.index("Stopping server")
        for verb in ("Loading server plugin", "Enabling", "Disabling"):
            entries = list(re.finditer(r"(?m)\[([^\]\n]+)\] " + verb + r" ([^\n]+)$", text))
            require(sorted((m[1], m[2]) for m in entries) ==
                    sorted((name, name + " v" + version) for name, version in expected.items()),
                    "wrong identity, version or duplicate receipt for " + verb)
            require(all(m.start() > stop if verb == "Disabling" else m.end() < ready for m in entries),
                    "wrong plugin timing for " + verb)
        row["verified_plugins"] = expected
        if not arm:
            ack = text.index("POI695_ACK_" + row["label"].upper())
            section = text[ready:ack]
            require(section.count("Slimefun Upgrade Readiness") == 1
                    and cohort.smoke.DOCTOR_STATUS.findall(section) == ["READY"]
                    and section.index("Slimefun Upgrade Readiness") < section.index("Overall status:"),
                    "missing READY upgrade diagnosis")
            if row["label"] == matched.BOOTS[1]:
                require(cohort.smoke.CLEAN.search(section), "unclean Slimefun restart")
            row["doctor"] = "READY"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", choices=tuple(control.PINS))
    args = parser.parse_args()
    java = (Path(os.environ["JAVA_HOME"]) / "bin/java").resolve()
    raise SystemExit(control.execute(args.runtime, java, loaded=Loaded()))
