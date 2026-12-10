"""Pinned, disposable 26.4 experiment with 45 unmodified addon JARs and WorldEdit 7748."""
import hashlib
import io
import json
import re
import sys
import zipfile
from pathlib import Path

from download_candidate_bundle import verify_bundle
import paper_26_4_runtime_smoke as smoke
from paper_26_4_runtime_smoke import require

CORE = "03183eff941fe13d249e99819475f58ffeba11009d6e00a1318efd7a92da2967"
BUNDLE = "c4f1af9e5ed0055fbd1c671ef163eb445d3ac895967fe31a78ce796339e099bb"
SOURCE = "934a2849a09539c0a46bca3d7c31720a4d17826c"
PROVIDER = "a7eed705e087756299b2b61a7ca3825f5f68133a4f5b6a90f51a582297e6b866"
VERSION = "7.4.7-SNAPSHOT+7748-1eb4453"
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
    matrix = json.loads(Path("compatibility/sfl-addon-release-matrix.json").read_bytes())
    verify_bundle(path, matrix, SOURCE)
    with zipfile.ZipFile(path) as archive:
        require(len(archive.namelist()) == len(set(archive.namelist())), "duplicate ZIP entry")
        meta = json.loads(archive.read("SF_ADDON_MANIFEST.json"))
        rows = meta["addons"]
        require(meta["bundle_revision"] == 160 and len(rows) == 45
                and meta["core_source_commit"] == SOURCE,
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
            cohort.append(dict(jar=jar, name=name, version=x["version"], sha256=x["sha256"], bytes=blob))
        require(len(cohort) == 45 and "worldedit" not in names, "incomplete roster or provider collision")
        return cohort


def read_provider(path):
    require(path.stat().st_size == 8028890 and smoke.sha(path) == PROVIDER, "wrong WorldEdit build")
    with zipfile.ZipFile(path) as jar:
        require(jar.namelist().count("plugin.yml") == 1 and jar.testzip() is None, "bad WorldEdit archive")
        descriptor = jar.read("plugin.yml").decode()
        require(field(descriptor, "name") == "WorldEdit" and field(descriptor, "version") == VERSION
                and field(descriptor, "main") == "com.sk89q.worldedit.bukkit.WorldEditPlugin",
                "wrong WorldEdit identity")
    return dict(jar="WorldEdit.jar", name="WorldEdit", version=VERSION, sha256=PROVIDER, bytes=path.read_bytes())


def execute(software, launcher, core, path, provider, root):
    build, channel, revision, size, digest = PINS[software]
    pin = dict(software=software, minecraft="26.4", build=build, channel=channel,
               revision=revision, sha256=digest, java=25)
    require(launcher.stat().st_size == size and smoke.sha(core) == CORE, "incorrect inputs")
    addons = read_bundle(path)
    plugins = [read_provider(provider), *addons]
    smoke.execute(pin, launcher, core, root, "java", addons=plugins)
    result = json.loads((root / "evidence.json").read_bytes())
    require(result["result"] == "PASS" and result["core_sha256"] == CORE, "wrong boot evidence")
    expected = {p["name"]: p["version"] for p in plugins}
    require(len(expected) == 46, "incorrect number of plugins")
    for label in ("first", "second"):
        row = result["boots"][label]
        log = root / (label + ".console.log")
        text = log.read_text()
        require(row["log_sha256"] == smoke.sha(log) and row["addon_enable_receipts"] == expected,
                "changed evidence")
        identity = f"{software.title()} version 26.4-{build}-{revision} "
        require(text.count("This server is running " + identity) == 1
                and text.count(f"(Implementing API version 26.4.build.{build}-{channel})") == 1,
                "wrong server identity")
    roster = dict(scope="EXPERIMENTAL_45_ADDONS_WORLD_EDIT_7748_FLAT_WORLD_TWO_BOOTS_ONLY",
                  bundle_sha256=BUNDLE, source=SOURCE, revision=160, core_sha256=CORE,
                  addon_count=len(addons), provider_version=VERSION,
                  plugin_sha256={a["name"]: a["sha256"] for a in plugins},
                  evidence_sha256=smoke.sha(root / "evidence.json"))
    (root / "roster.json").write_text(json.dumps(roster, indent=2) + "\n")
    (root / "identities-verified.txt").write_text(identity.strip() + "\n")


if __name__ == "__main__":
    execute(sys.argv[1], *(Path(p).resolve() for p in sys.argv[2:]))
