"""Pinned, disposable 26.4 experiment with 45 unmodified addon JARs and WorldEdit 7748."""
import hashlib
import io
import json
import re
import os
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



def provider():
    if os.environ["SERVER"] == "paper263":
        from prepare_worldedit_runtime import REVIEWED_RUNTIME_PINS, verify_staged
        path = Path("we263")
        meta = verify_staged(path, "26.3", True)
        identity, digest = REVIEWED_RUNTIME_PINS["26.3"]
        require(meta["version_id"] == identity and meta["sha256"] == digest, "wrong 26.3 WorldEdit")
        return dict(jar="WorldEdit.jar", name="WorldEdit", version=meta["descriptor_version"],
                    sha256=digest, bytes=(path / "WorldEdit-runtime.jar").read_bytes())
    return read_provider(Path("candidate/WorldEdit.jar"))


def provision(folder):
    addons = read_bundle(Path(os.environ["BUNDLE"]))
    targets = [provider(), *addons]
    require(len({t["name"].casefold() for t in targets}) == 46, "wrong runtime cohort")
    for addon in targets:
        with (folder / addon["jar"]).open("xb") as f:
            f.write(addon["bytes"])
    return targets
