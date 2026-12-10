"""Pinned, disposable 26.4 experiment with 44 unmodified addon JARs."""
import hashlib
import io
import json
import re
import sys
import zipfile
from pathlib import Path

import paper_26_4_runtime_smoke as smoke
from paper_26_4_runtime_smoke import require

CORE = "752bb38f67f71fb3583bedbbad720974ba8d2a23a42e987a4b46e97e70ab75d7"
BUNDLE = "8232d8da5583438467ef848d699d5d5f05fb133637cbc173013dd9fcbf42a7dd"
OMIT = "wickidcow/WorldEditSlimefun"
PINS = {
    "paper": (58, "alpha", "main@7996df6", 55541254,
              "395dd5752a5f327f63ad8581fe16ba7145395342a226dccaa4c1a6c8206aab26"),
    "purpur": (2663, "experimental", "HEAD@5b02f8e", 58414833,
               "f5eb2580139bdf37a5060e3d21e57261156d12bc67b591578117dbb2cd8015f6"),
}


def field(text, key):
    fields = re.findall(r"(?m)^" + key + r":[ \t]*(.+)$", text)
    require(len(fields) == 1, "ambiguous descriptor " + key)
    return fields[0].strip().strip("\"'")


def read_bundle(path):
    require(smoke.sha(path) == BUNDLE, "wrong addon archive")
    with zipfile.ZipFile(path) as archive:
        require(len(archive.namelist()) == len(set(archive.namelist())), "duplicate ZIP entry")
        meta = json.loads(archive.read("SF_ADDON_MANIFEST.json"))
        rows = meta["addons"]
        require(meta["bundle_revision"] == 160 and len(rows) == 45
                and meta["core_source_commit"] == "de5f49fbc90e5788f5ff9d1a5ae489dd654f8367",
                "wrong bundle revision or parent")
        jars = {x["jar"] for x in rows}
        require(len(jars) == len({x["repository"] for x in rows}) == 45
                and jars == {f for f in archive.namelist() if f.lower().endswith(".jar")},
                "bad bundle inventory")
        names = set()
        cohort = []
        for x in rows:
            jar = x["jar"]
            require(Path(jar).name == jar and "\\" not in jar and jar.endswith(".jar"), "bad basename")
            blob = archive.read(jar)
            require(hashlib.sha256(blob).hexdigest() == x["sha256"], "bad addon hash " + jar)
            with zipfile.ZipFile(io.BytesIO(blob)) as nested:
                descriptors = [f for f in nested.namelist() if f in ("plugin.yml", "paper-plugin.yml")]
                require(len(descriptors) == 1, "ambiguous descriptor " + jar)
                d = nested.read(descriptors[0]).decode("utf-8-sig")
            name = field(d, "name")
            require(name and name.casefold() not in names and field(d, "version") == x["version"],
                    "duplicate plugin or incorrect version " + jar)
            names.add(name.casefold())
            if x["repository"] != OMIT:
                cohort.append(dict(jar=jar, name=name, version=x["version"], sha256=x["sha256"], bytes=blob))
        require(len(cohort) == 44, "wrong omission")
        return cohort


def execute(software, launcher, core, path, root):
    build, channel, revision, size, digest = PINS[software]
    pin = dict(software=software, minecraft="26.4", build=build, channel=channel,
               revision=revision, sha256=digest, java=25)
    require(launcher.stat().st_size == size and smoke.sha(core) == CORE, "incorrect inputs")
    addons = read_bundle(path)
    cohort = dict(bundle_sha256=BUNDLE, omitted=OMIT, revision=160, count=len(addons),
                  reason="No WorldEdit Bukkit release listed for 26.4 by the queried provider",
                  addon_sha256={a["name"]: a["sha256"] for a in addons})
    smoke.execute(pin, launcher, core, root, "java", addons=addons, cohort=cohort)
    result = json.loads((root / "evidence.json").read_bytes())
    for label in ("first", "second"):
        row = result["boots"][label]
        log = root / (label + ".console.log")
        text = log.read_text()
        require(row["log_sha256"] == smoke.sha(log) and len(row["addon_enable_receipts"]) == 44,
                "changed evidence")
        identity = f"{software.title()} version 26.4-{build}-{revision} "
        require(text.count("This server is running " + identity) == 1
                and text.count(f"(Implementing API version 26.4.build.{build}-{channel})") == 1,
                "wrong server identity")
    (root / "identities-verified.txt").write_text(identity.strip() + "\n")


if __name__ == "__main__":
    execute(sys.argv[1], *(Path(p).resolve() for p in sys.argv[2:]))
