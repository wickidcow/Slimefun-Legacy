"""Reject source/byte drift and mismatched historical r158/r159/r160/r161/r162/r163/r164/r165/r166/r167/r168/r169/r170/r171/r172/r173/r174/r175/r176/r177/r178/r179/r180/r181/r182/r183/r184/current r185 locks."""
from copy import deepcopy
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from scripts import r158_official_addons as official
from scripts import prepare_v84_r161 as r161
from scripts import stage_r158_official_addons as staging
from scripts.verify_published_addon_bundle import validate_bundle
from scripts.runtime.paired_addon_storage.run_probe import validate_jar


def fake_jar(row, marker, major=65):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as archive:
        archive.writestr(row["descriptor"],
            f"name: {row['plugin_name']}\nversion: '{row['plugin_version']}'\n"
            f"main: {row['main_class']}\napi-version: '{row['api_version']}'\n"
            f"folia-supported: {str(row['folia_declared']).lower()}\n")
        archive.writestr(row["main_class"].replace(".", "/") + ".class",
                        bytes.fromhex("cafebabe0000") + major.to_bytes(2, "big"))
        archive.writestr("META-INF/build-marker", marker + "x" * 1000)
    return output.getvalue()


def pending_updates_fixture():
    """Keep unfinished-release regressions explicit after the real lock completes."""
    return [{"repository": repository, "target_version": "99.0.0",
             "reason": "Synthetic future publication remains incomplete."}
            for repository in ("wickidcow/SF_SlimeTinkerIE2", "wickidcow/SF_AlchimiaVitae",
                               "wickidcow/SF_BetterChests", "wickidcow/SF_RelicsOfCthonia")]


class R158ProvenanceTest(unittest.TestCase):
    def setUp(self):
        self.matrix = json.loads(official.MATRIX.read_text())
        self.lock = json.loads(official.LOCK.read_text())

    def test_all45_official_sources_advance_and_complete_without_historical_mutation(self):
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        historical = json.loads((official.ROOT / "scripts/fixtures/r157-addon-release-matrix.json").read_text())
        before = {row["repository"]: row["source_commit"] for row in historical["addons"]}
        self.assertEqual(45, sum(row["source_commit"] != before[row["repository"]] for row in rows))
        self.assertEqual(157, historical["bundle_revision"])
        self.assertEqual([], self.matrix["pending_addon_updates"])
        self.assertEqual([], self.lock["pending_addon_updates"])
        successors = {row["repository"] for row in pending_updates_fixture()}
        self.assertEqual({
            "wickidcow/SF_SlimeTinkerIE2": "2.0.8",
            "wickidcow/SF_AlchimiaVitae": "1.0.8",
            "wickidcow/SF_BetterChests": "1.0.6",
            "wickidcow/SF_RelicsOfCthonia": "2.0.5",
        }, {row["repository"]: row["plugin_version"] for row in rows if row["repository"] in successors})
        source = (official.ROOT / "scripts/runtime/paired_addon_storage/fixture-lock.json").read_bytes()
        self.assertEqual("4406954468379fe8f1f3ae2d2806b09475694fe0",
                         hashlib.sha1(b"blob " + str(len(source)).encode() + b"\0" + source).hexdigest())

    def test_r159_advances_only_fluffy_and_preserves_exact_v83_history(self):
        matrix_path = official.ROOT / "scripts/fixtures/r158-addon-release-matrix.json"
        lock_path = official.ROOT / "compatibility/r158-official-addon-releases.json"
        self.assertEqual("1e1b178329baa7c985c70a9ce9410a7961b409d28fce1feddb284588f5d251fd",
                         hashlib.sha256(matrix_path.read_bytes()).hexdigest())
        self.assertEqual("ee14bd1c94532b156e9757abc9ef39461ad4c9171607439beb2692a6153ad574",
                         hashlib.sha256(lock_path.read_bytes()).hexdigest())
        historical_matrix = json.loads(matrix_path.read_text())
        historical_lock = json.loads(lock_path.read_text())
        r159_matrix = json.loads((official.ROOT / "scripts/fixtures/r159-addon-release-matrix.json").read_text())
        r159_lock = json.loads(official.lock_path(159).read_text())
        self.assertEqual(45, len(official.validate_local(historical_matrix, historical_lock, True)))
        self.assertEqual(45, len(official.validate_local(r159_matrix, r159_lock, True)))
        self.assertEqual(159, r159_matrix["bundle_revision"])
        for key, before, after in (("addons", historical_matrix, r159_matrix),
                                   ("releases", historical_lock, r159_lock)):
            original = {row["repository"]: row for row in before[key]}
            current = {row["repository"]: row for row in after[key]}
            self.assertEqual(original.keys(), current.keys())
            self.assertEqual({"wickidcow/SF_FluffyMachines"},
                             {repo for repo in original if original[repo] != current[repo]})
        pin = next(row for row in r159_lock["releases"] if row["repository"] == "wickidcow/SF_FluffyMachines")
        self.assertEqual(("v26.2.26", "a9f4ccbafc450018d2193f90f3ae1a9dc975d9c1", 467728289, 827144128,
                          396269, "e60628ecde23b4149b386e7ab0b9ee5a684e105cb5fc9e396455218393d988a8"),
                         tuple(pin[key] for key in ("tag", "source_commit", "release_id", "asset_id", "bytes", "sha256")))

    def test_r160_advances_only_three_official_successors_and_preserves_r159(self):
        matrix_path = official.ROOT / "scripts/fixtures/r159-addon-release-matrix.json"
        lock_path = official.lock_path(159)
        self.assertEqual("5eb5fffcf07608eacab0262997e7ba689fc15df07dea610a70879b2e9c956967",
                         hashlib.sha256(matrix_path.read_bytes()).hexdigest())
        self.assertEqual("57876079e988866a681beb19d78910c9f8ac306df6353152d27c2ecfded03f77",
                         hashlib.sha256(lock_path.read_bytes()).hexdigest())
        historical_matrix = json.loads(matrix_path.read_text())
        historical_lock = json.loads(lock_path.read_text())
        r160_matrix = json.loads((official.ROOT / "scripts/fixtures/r160-addon-release-matrix.json").read_bytes())
        r160_lock = json.loads(official.lock_path(160).read_bytes())
        self.assertEqual(45, len(official.validate_local(r160_matrix, r160_lock, True)))
        self.assertEqual(160, r160_matrix["bundle_revision"])
        successors = {"wickidcow/SF_MagicExpansion", "wickidcow/SF_NetworksExp",
                      "wickidcow/SF_InfinityExpansion2"}
        for key, before, after in (("addons", historical_matrix, r160_matrix),
                                   ("releases", historical_lock, r160_lock)):
            original = {row["repository"]: row for row in before[key]}
            current = {row["repository"]: row for row in after[key]}
            self.assertEqual(original.keys(), current.keys())
            self.assertEqual(successors, {repo for repo in original if original[repo] != current[repo]})
        self.assertEqual({"wickidcow/SF_MagicExpansion": "1.1.23", "wickidcow/SF_NetworksExp": "1.0.70",
                          "wickidcow/SF_InfinityExpansion2": "2.0.24"},
                         {row["repository"]: row["plugin_version"] for row in r160_lock["releases"]
                          if row["repository"] in successors})

    def test_r161_updates_only_the_five_qualified_addons_and_both_storage_locks(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r161-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(161).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r160-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(160).read_bytes()
        self.assertEqual(r161.BASELINE[r161.MATRIX], hashlib.sha256(matrix).hexdigest())
        self.assertEqual(r161.BASELINE[r161.LOCK], hashlib.sha256(lock).hexdigest())
        self.assertEqual(161, self.matrix["bundle_revision"])
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        self.assertEqual(45, len({row["release_id"] for row in rows}))
        self.assertEqual(45, len({row["asset_id"] for row in rows}))
        previous = {r["repository"]: r for r in json.loads(lock)["releases"]}
        current = {r["repository"]: r for r in rows}
        self.assertEqual(previous.keys(), current.keys())
        expected = {r161.NETWORKS, r161.MAGIC, "wickidcow/SF_Galactifun",
                    "wickidcow/SF_AlchimiaVitae", "wickidcow/SF_JustEnoughGuide"}
        self.assertEqual(expected, {repo for repo in previous if previous[repo] != current[repo]})
        self.assertEqual(expected, set(r161.QUALIFIED))
        wanted = json.loads(matrix)
        wanted["bundle_revision"] = 161
        for row in wanted["addons"]:
            repo = row["repository"]
            if repo in expected:
                source = r161.published_source(repo)
                pin = r161.QUALIFIED[repo]
                self.assertNotEqual(previous[repo]["source_commit"], source)
                row["source_commit"] = source
                jar = official.canonical_name(repo, previous[repo]["artifact_base"], pin.version)
                expected_row = previous[repo] | {
                    "plugin_version": pin.version, "tag": "v" + pin.version, "asset": jar, "jar": jar,
                    "source_commit": source, "release_target": source, "source_tree": pin.tree,
                    "sha256": pin.digest, "bytes": pin.size,
                    "release_id": current[repo]["release_id"], "asset_id": current[repo]["asset_id"],
                }
                self.assertEqual(expected_row, current[repo])
                for field in ("asset_id", "release_id"):
                    self.assertNotEqual(previous[repo][field], current[repo][field])
                if pin.published_ids:
                    self.assertEqual(pin.source, source)
                    self.assertEqual(pin.published_ids, (current[repo]["release_id"], current[repo]["asset_id"]))
        self.assertEqual(wanted, self.matrix)
        for name in (r161.DISTRIBUTION, r161.NATIVE):
            storage = json.loads((official.ROOT / name).read_bytes())
            if name == r161.NATIVE:
                historical = official.ROOT / "scripts/runtime/paired_addon_storage/fixture-lock.json"
                storage["fixture_sources"] = json.loads(historical.read_bytes())["fixture_sources"]
            storage["addons"]["ie2"] = r161.storage_pin(current["wickidcow/SF_InfinityExpansion2"])
            storage["addons"]["networks"] = r161.storage_pin(previous[r161.NETWORKS])
            original = (json.dumps(storage, indent=2, ensure_ascii=False) + "\n").encode()
            self.assertEqual(r161.BASELINE[name], hashlib.sha256(original).hexdigest())
        self.assertIn('officialReleaseLock.set(layout.projectDirectory.file("compatibility/r185-official-addon-releases.json"))',
                      (official.ROOT / "build.gradle.kts").read_text())

    def test_r162_updates_only_the_three_released_storage_addons(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r162-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(162).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r161-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(161).read_bytes()
        self.assertEqual("25b9cf050d0257b2c50e2db1a2541784e1e93e5e26f3f42c24759ee82af681de",
                         hashlib.sha256(matrix).hexdigest())
        self.assertEqual("d4221e352473a7160f6af05d65501142dfeea08aa0d26f4ca7a3f9bf162e41cc",
                         hashlib.sha256(lock).hexdigest())
        self.assertEqual("bc802255335fe8602df8fead6a460921ed24036c29f6521782c6aabc48739ee2", hashlib.sha256(official.lock_path(162).read_bytes()).hexdigest())
        expected = {
            r161.NETWORKS: ("1.0.72", "9b1a0b4251af6d4cda981b454999ee6714ea78eb"),
            "wickidcow/SF_InfinityExpansion2": ("2.0.25", "86d4ef8466c4d2d19a6d4b788472fb53474301ce"),
            "wickidcow/SF_BetterChests": ("1.0.6", "d551ef89432d3a3ff4e05c03e31e53e2533202e8"),
        }
        before = {r["repository"]: r for r in official.validate_local(json.loads(matrix), json.loads(lock), True)}
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        current = {r["repository"]: r for r in rows}
        self.assertEqual(before.keys(), current.keys())
        self.assertEqual(expected.keys(), {repo for repo in before if before[repo] != current[repo]})
        wanted = json.loads(matrix)
        wanted["bundle_revision"] = 162
        for row in wanted["addons"]:
            repo = row["repository"]
            if repo in expected:
                version, source = expected[repo]
                row["source_commit"] = source
                self.assertEqual((version, source), (current[repo]["plugin_version"], current[repo]["source_commit"]))
                for field in ("release_id", "asset_id", "sha256"):
                    self.assertNotEqual(before[repo][field], current[repo][field])
        self.assertEqual(wanted, self.matrix)
        for field in ("release_id", "asset_id"):
            self.assertEqual(45, len({row[field] for row in rows}))

    def test_current_bundle_includes_one_official_fn_amplifications_plugin(self):
        # A matching total alone would allow another addon to displace FN in both manifests.
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        fn = [row for row in rows if row["plugin_name"] == "FNAmplifications"]
        self.assertEqual(1, len(fn))
        self.assertEqual("wickidcow/SF_FNAmplifications", fn[0]["repository"])
        self.assertEqual("ne.fnfal113.fnamplifications.FNAmplifications", fn[0]["main_class"])
        self.assertEqual(f'SF_FNAmplifications{fn[0]["plugin_version"]}.jar', fn[0]["jar"])

    def test_r185_updates_only_ie2_and_preserves_r184(self):
        matrix = (official.ROOT / "scripts/fixtures/r184-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(184).read_bytes()
        self.assertEqual("7e144e720de197cbb9eda6ccca3a64c8947f4984e11f8ccfa5e4ef37ba4b5136", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("dc4d46d0f6f142244f41d61b237ea4e06db3a84167870f87e83231337bea1cac", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 185
        self.check_addon_changes(previous, previous_lock, rows, {
            "infinityexpansion2": ("v2.0.28", "SF_InfinityExpansion2.0.28.jar"),
        })

        current = {row["repository"]: row for row in rows}
        ie2 = current["wickidcow/SF_InfinityExpansion2"]
        self.assertEqual(("f2ae3f634e2a8bf161bfe277e126cfa9bb5c3a8f", 1809631,
                          "7cd85a8f3dead90a0a6ddfef9bc040ce1c7f1c67d4a4ecb261869cdf9efbfd68"),
                         (ie2["source_commit"], ie2["bytes"], ie2["sha256"]))
        for name in (r161.DISTRIBUTION, r161.NATIVE):
            storage = json.loads((official.ROOT / name).read_bytes())
            self.assertEqual({"networks": r161.storage_pin(current[r161.NETWORKS]),
                              "ie2": r161.storage_pin(current["wickidcow/SF_InfinityExpansion2"])},
                             storage["addons"])

    def test_r184_updates_only_ie2_and_preserves_r183(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r184-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(184).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r183-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(183).read_bytes()
        self.assertEqual("bf3e07eacd4cc28513d58c896871b5921bd1432adea4e97088fc5265c18f727a", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("be08b457e63ec688216ba7669287f640a6bd5063c0ba0867e92c24c87f015319", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 184
        self.check_addon_changes(previous, previous_lock, rows, {
            "infinityexpansion2": ("v2.0.27", "SF_InfinityExpansion2.0.27.jar"),
        })

        current = {row["repository"]: row for row in rows}
        ie2 = current["wickidcow/SF_InfinityExpansion2"]
        self.assertEqual(("015fea5e550ee1785b8ea8926c70ff55ea28d3e0", 1801855,
                          "6d4db6a4c5433630fbfebb658cf8cf578e27c5245a5c5325312c33a344036c48"),
                         (ie2["source_commit"], ie2["bytes"], ie2["sha256"]))

    def test_r183_updates_only_networks_and_preserves_r182(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r183-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(183).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r182-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(182).read_bytes()
        self.assertEqual("7581dadf6ee362f24a86dee404754a0ffef952632c23add2f1edf447c33af7e2", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("53aff3152f7f1bffedf5fa97ce33a1e998fedb19a80170e10a640db6dee622c8", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 183
        self.check_addon_changes(previous, previous_lock, rows, {
            "networksexp": ("v1.0.78", "SF_Networks1.0.78.jar"),
        })

    def test_r182_updates_only_guide_and_ryken_and_preserves_r181(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r182-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(182).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r181-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(181).read_bytes()
        self.assertEqual("ea83e6d955f5d09dc4840263c91b126fa25ee1ad484bc309983942bfccd290c8", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("ea13cab388ea4e9376c3faa5b8f5e67919bd672e0020de4cfcab9a1916b73565", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 182
        self.check_addon_changes(previous, previous_lock, rows, {
            "justenoughguide": ("v2.1.82", "SF_JustEnoughGuide2.1.82.jar"),
            "rykenslimecustomizer": ("v3.1.14", "SF_RykenSlimeCustomizer3.1.14.jar"),
        })

    def test_r181_updates_only_slimeglue_and_preserves_r180(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r181-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(181).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r180-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(180).read_bytes()
        self.assertEqual("524932468cd06143971fed4d62af5993ad09c39a64c3c378fccc31d3408976b5", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("7221eb2603971750add52c824b8033508ee32891757dcbd3934db0a1db031dfd", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 181
        self.check_addon_changes(previous, previous_lock, rows, {"slimeglue": ("v1.0.8", "SF_SlimeGlue1.0.8.jar")})

    def test_r180_updates_only_networks_and_preserves_r179(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r180-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(180).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r179-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(179).read_bytes()
        self.assertEqual("06a2c0664509598f8604a383c626d977e5c3329dc5a86a0e909879afbb890539", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("343dd742d4e44eed80d6a0fd4d46478217990206789c9198ef6b09b44f684900", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 180
        updates = {"networksexp": ("v1.0.77", "SF_Networks1.0.77.jar")}
        self.check_addon_changes(previous, previous_lock, rows, updates)

    def test_r179_advances_only_the_five_recipe_addons_and_preserves_r178(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r179-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(179).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r178-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(178).read_bytes()
        self.assertEqual("e9e00537c6726ff0a6d61b66b9b002188eb2023f896cf7946c76cd844f023ad2", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("623fd41abfacac003c60f5431057b741e9c43c2e0e5c003d4d66ac302e04dd83", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 179
        updates = {
            "dynatech": ("v1.1.06", "SF_DynaTech1.1.06.jar"),
            "flowerpower": ("v1.0.6", "SF_FlowerPower1.0.6.jar"),
            "idreamofeasy": ("v1.0.5", "SF_IDreamOfEasy1.0.5.jar"),
            "magicexpansion": ("v1.1.26", "SF_MagicExpansion1.1.26.jar"),
            "militaryarsenal": ("v1.1.11", "SF_MilitaryArsenal1.1.11.jar"),
        }
        self.check_addon_changes(previous, previous_lock, rows, updates)

    def test_r178_ships_the_smg_guide_fix_and_preserves_r177(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r178-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(178).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r177-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(177).read_bytes()
        self.assertEqual("d6d46d68b17f4c4cb83c385f461a9556bd6dd68f196a8ac7120ea42cbc6bed1b", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("eab7e5868e99fdf22df12356d4175c9b3f5d8f063582c5c71b21e7555989871e", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 178
        updates = {
            "fastmachines": ("v1.0.12", "SF_FastMachines1.0.12.jar"),
            "finaltech": ("v3.0.24", "SF_FinalTECH3.0.24.jar"),
            "justenoughguide": ("v2.1.81", "SF_JustEnoughGuide2.1.81.jar"),
        }
        self.check_addon_changes(previous, previous_lock, rows, updates)

    def test_r177_only_advances_startup_addons_and_preserves_r176(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r177-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(177).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r176-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(176).read_bytes()
        self.assertEqual("d8502e550617a44ad94cd8604099275cbac68e54bab408a30bca3f1fdadd7dda", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("6fdbda7068ee4228b9f56a4724dc8d47bc0f3aa99acc0c9fae0abf7904ba4721", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 177
        updates = {
            "fastmachines": ("v1.0.11", "SF_FastMachines1.0.11.jar"),
            "finaltech": ("v3.0.23", "SF_FinalTECH3.0.23.jar"),
            "justenoughguide": ("v2.1.80", "SF_JustEnoughGuide2.1.80.jar"),
        }
        self.check_addon_changes(previous, previous_lock, rows, updates)

    def check_addon_changes(self, previous, previous_lock, rows, updates):
        for slug, identity in updates.items():
            old = next(row for row in previous_lock["releases"] if row["slug"] == slug)
            new = next(row for row in rows if row["slug"] == slug)
            self.assertEqual(identity, (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("repository", "plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            source = next(row for row in previous["addons"] if row["slug"] == slug)
            source["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r176_only_advances_magicexpansion_and_preserves_r175(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r176-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(176).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r175-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(175).read_bytes()
        self.assertEqual("6ce751c33384d49afd3fa3bbcf0e582448363e8033edfa738afdb45ff1c222b6", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("f2a3bbd1332708528f4b36fd41cc1886e8fb504f684436fbcd3512b415beeb1c", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 176
        updates = {"magicexpansion": ("v1.1.25", "SF_MagicExpansion1.1.25.jar")}
        for slug, identity in updates.items():
            old = next(row for row in previous_lock["releases"] if row["slug"] == slug)
            new = next(row for row in rows if row["slug"] == slug)
            self.assertEqual(identity, (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("repository", "plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            source = next(row for row in previous["addons"] if row["slug"] == slug)
            source["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r175_only_advances_networks_and_preserves_r174(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r175-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(175).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r174-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(174).read_bytes()
        self.assertEqual("bb46e92b26818e8fb1359c6bc493862c4f8543dea4ddcd250176b329d86be744", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("60c58ab4970a56e59181d56d6a6ccc8c4c9ea2f62eeb65eca2d5884f348042cd", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 175
        updates = {"networksexp": ("v1.0.76", "SF_Networks1.0.76.jar")}
        for slug, identity in updates.items():
            old = next(row for row in previous_lock["releases"] if row["slug"] == slug)
            new = next(row for row in rows if row["slug"] == slug)
            self.assertEqual(identity, (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("repository", "plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            source = next(row for row in previous["addons"] if row["slug"] == slug)
            source["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r174_only_replaces_verified_crafting_addons_and_preserves_r173(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r174-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(174).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r173-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(173).read_bytes()
        self.assertEqual("7f113bb3260f706e00641e3f6ffd72fed9a83faef1635d6c3b69e118e7a56ca2", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("9bdfabf7890de39e9fbc73e6b67a11f00d26d6823440f38e615d7d274cd06fb5", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 174
        updates = {
            "crystamaehistoria": ("v1.0.5", "SF_CrystamaeHistoria1.0.5.jar"),
            "fastmachines": ("v1.0.10", "SF_FastMachines1.0.10.jar"),
            "finaltech": ("v3.0.22", "SF_FinalTECH3.0.22.jar"),
            "flowerpower": ("v1.0.5", "SF_FlowerPower1.0.5.jar"),
            "fluffymachines": ("v26.2.27", "SF_FluffyMachines26.2.27.jar"),
            "fnamplifications": ("v4.2.10", "SF_FNAmplifications4.2.10.jar"),
            "galactifun": ("v1.0.11", "SF_Galactifun1.0.11.jar"),
            "infinityexpansion2": ("v2.0.26", "SF_InfinityExpansion2.0.26.jar"),
            "networksexp": ("v1.0.74", "SF_Networks1.0.74.jar"),
        }
        for slug, identity in updates.items():
            old = next(row for row in previous_lock["releases"] if row["slug"] == slug)
            new = next(row for row in rows if row["slug"] == slug)
            self.assertEqual(identity, (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("repository", "plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            source = next(row for row in previous["addons"] if row["slug"] == slug)
            source["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r173_only_replaces_smg_and_preserves_r172(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r173-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(173).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r172-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(172).read_bytes()
        self.assertEqual("bd22d074a3f2c992eb3927c3e9ed93b989a647e2d1b0ba36b56270ef9b98c5c5", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("4a03f2ffd720c7fd5ebc46e03eee83e8f37a0cf9843481130f2a27f0a1bdb3b9", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 173
        repo = "wickidcow/SF_SMG"
        tag, jar = "v1.0.8", "SF_SMG1.0.8.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r172_only_replaces_fastmachines_and_preserves_r171(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r172-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(172).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r171-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(171).read_bytes()
        self.assertEqual("6a15a9ea8b6717c47cc495412245a914b43747b0da428b7450db0e608446b5a2", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("5764371b4a0bb7497d846fd3f0e28afce1712cf8d687374d5ff4d0d80dfbcd95", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 172
        repo = "wickidcow/SF_FastMachines"
        tag, jar = "v1.0.9", "SF_FastMachines1.0.9.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r171_only_replaces_slimeglue_and_preserves_r170(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r171-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(171).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r170-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(170).read_bytes()
        self.assertEqual("b664bd3bd148a2c1633fb5303874341599353df0fd4eb12fe8482b9bbe118dba", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("b00fd05718e8d2aac6d1d405bfe6ffca08f76cfc47541d64278d65b363c1373d", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 171
        repo = "wickidcow/SF_SlimeGlue"
        tag, jar = "v1.0.7", "SF_SlimeGlue1.0.7.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r170_only_replaces_slimeglue_and_preserves_r169(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r170-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(170).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r169-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(169).read_bytes()
        self.assertEqual("de36620bbfde0c678090a049c306115c5cdab15933f507d325387bcba77a6774", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("2f0ac2e0d96f1c225c2f4fc1221838d332261207090f8428e5796ce19d889625", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 170
        repo = "wickidcow/SF_SlimeGlue"
        tag, jar = "v1.0.6", "SF_SlimeGlue1.0.6.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r169_only_replaces_finaltech_and_fastmachines_and_preserves_r168(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r169-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(169).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r168-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(168).read_bytes()
        self.assertEqual("b9cb92b61b20b0010cd3e7aca3fff236e8aad63acc22502c73bca9f16daeb67c", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("7d4831ff94621ea9884daff944dd8888aa1bcc7f9c7d5a679d018154ee9ca995", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 169
        for repo, tag, jar in (
            ("wickidcow/SF_FinalTECH", "v3.0.21", "SF_FinalTECH3.0.21.jar"),
            ("wickidcow/SF_FastMachines", "v1.0.8", "SF_FastMachines1.0.8.jar"),
        ):
            old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
            new = next(row for row in rows if row["repository"] == repo)
            self.assertEqual((tag, jar), (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r168_only_replaces_slimeglue_and_preserves_r167(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r168-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(168).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r167-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(167).read_bytes()
        self.assertEqual("cc338e6d0f68fcc3b36749acebf69d36d348bfb9035d31a0c31f343ebd7f614f", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("99818ce8d56ac56e671f836ea64d601d8335524884dfdab97a20d37a349047e1", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 168
        repo = "wickidcow/SF_SlimeGlue"
        tag, jar = "v1.0.5", "SF_SlimeGlue1.0.5.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r167_only_replaces_slimeglue_and_preserves_r166(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r167-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(167).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r166-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(166).read_bytes()
        self.assertEqual("8bc3cbbb3df6a4cb49e625782458b5f32eea93f078292d838cfd73ca211ddbe9", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("ea747b9355b2b18d7c598b155988f331cf0f55ab80fca991046be38b7d47d535", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 167
        repo = "wickidcow/SF_SlimeGlue"
        tag, jar = "v1.0.4", "SF_SlimeGlue1.0.4.jar"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual((tag, jar), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r166_only_replaces_finaltech_and_just_enough_guide_and_preserves_r165(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r166-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(166).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r165-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(165).read_bytes()
        self.assertEqual("026c669c80b39267dff6884ba3ff1cf800f0a4d4f113b968ade2c2dd9627758e", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("4b8a6685a47817f58b29e4c5ba424da07d743fd597558e7a3b61501f228f0869", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 166
        for repo, tag, jar in (
            ("wickidcow/SF_FinalTECH", "v3.0.20", "SF_FinalTECH3.0.20.jar"),
            ("wickidcow/SF_JustEnoughGuide", "v2.1.79", "SF_JustEnoughGuide2.1.79.jar"),
        ):
            old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
            new = next(row for row in rows if row["repository"] == repo)
            self.assertEqual((tag, jar), (new["tag"], new["jar"]))
            for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
                self.assertNotEqual(old[field], new[field])
            for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
                self.assertEqual(old[field], new[field])
            next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
            previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r165_only_replaces_finaltech_and_preserves_the_v86_bundle(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r165-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(165).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r164-addon-release-matrix.json").read_bytes()
        lock = official.lock_path(164).read_bytes()
        self.assertEqual("c21783cc97861b31857c1dc70a44fb4c47b37c62a175d9f09b0e47ff07dc5b0c", hashlib.sha256(matrix).hexdigest())
        self.assertEqual("e9f4c7418c8e4fb5d3d48a41935a5cdb26b0f17b380853130b960efb1e7f08c6", hashlib.sha256(lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        repo = "wickidcow/SF_FinalTECH"
        old = next(row for row in previous_lock["releases"] if row["repository"] == repo)
        new = next(row for row in rows if row["repository"] == repo)
        self.assertEqual(("v3.0.19", "SF_FinalTECH3.0.19.jar"), (new["tag"], new["jar"]))
        for field in ("source_commit", "source_tree", "release_id", "asset_id", "sha256"):
            self.assertNotEqual(old[field], new[field])
        for field in ("plugin_name", "main_class", "api_version", "folia_declared"):
            self.assertEqual(old[field], new[field])
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 165
        next(row for row in previous["addons"] if row["repository"] == repo)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(old)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r164_changes_only_networks_and_preserves_the_pair_through_r173(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r164-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(164).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r163-addon-release-matrix.json").read_bytes()
        self.assertEqual("3bae9923a4385f5b930340bdd27363278fee01dcdc85768e175f5900f3075c01",
                         hashlib.sha256(matrix).hexdigest())
        prior_lock = official.lock_path(163).read_bytes()
        self.assertEqual("2cff533716e72f516bbecb21bacdd3ea26114aaffa1bd79ea1d27da27b7f30cf",
                         hashlib.sha256(prior_lock).hexdigest())
        previous, previous_lock = json.loads(matrix), json.loads(prior_lock)
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        current = {row["repository"]: row for row in rows}
        new = current[r161.NETWORKS]
        prior = next(row for row in previous_lock["releases"] if row["repository"] == r161.NETWORKS)
        self.assertEqual(("v1.0.73", "SF_Networks1.0.73.jar"), (new["tag"], new["jar"]))
        for field in ("release_id", "asset_id", "source_commit", "source_tree", "sha256"):
            self.assertNotEqual(prior[field], new[field])
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 164
        next(row for row in previous["addons"] if row["repository"] == r161.NETWORKS)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(prior)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)
        historical = json.loads(official.lock_path(173).read_bytes())
        pins = {row["repository"]: row for row in historical["releases"]}
        for repo in (r161.NETWORKS, "wickidcow/SF_InfinityExpansion2"):
            self.assertEqual(r161.storage_pin(current[repo]), r161.storage_pin(pins[repo]))

    def test_r163_changes_only_the_guide_release_and_preserves_storage_jars(self):
        self.matrix = json.loads((official.ROOT / "scripts/fixtures/r163-addon-release-matrix.json").read_bytes())
        self.lock = json.loads(official.lock_path(163).read_bytes())
        matrix = (official.ROOT / "scripts/fixtures/r162-addon-release-matrix.json").read_bytes()
        self.assertEqual("82e757f10c8003c16bf0a3d37be1825e87bda85997b6e82a18617a9c72dac537",
                         hashlib.sha256(matrix).hexdigest())
        previous = json.loads(matrix)
        previous_lock = json.loads(official.lock_path(162).read_bytes())
        official.validate_local(previous, previous_lock, require_complete=True)
        rows = official.validate_local(self.matrix, self.lock, require_complete=True)
        guide = "wickidcow/SF_JustEnoughGuide"
        new = next(row for row in rows if row["repository"] == guide)
        prior = next(row for row in previous_lock["releases"] if row["repository"] == guide)
        self.assertEqual(("v2.1.78", "SF_JustEnoughGuide2.1.78.jar"), (new["tag"], new["jar"]))
        for field in ("release_id", "asset_id", "source_commit", "sha256"):
            self.assertNotEqual(prior[field], new[field])
        previous["bundle_revision"] = previous_lock["bundle_revision"] = 163
        next(row for row in previous["addons"] if row["repository"] == guide)["source_commit"] = new["source_commit"]
        previous_lock["releases"][previous_lock["releases"].index(prior)] = new
        self.assertEqual(previous, self.matrix)
        self.assertEqual(previous_lock, self.lock)

    def test_r161_native_selection_rejects_a_substituted_lock(self):
        with tempfile.TemporaryDirectory() as temp:
            lock_file = Path(temp) / "changed-lock.json"
            self.lock = json.loads(official.lock_path(161).read_bytes())
            with patch.object(official, "lock_path", return_value=lock_file):
                for repo in (r161.NETWORKS, r161.MAGIC):
                    row = next(item for item in self.lock["releases"] if item["repository"] == repo)
                    for field, value in (("source_tree", "0" * 40), ("source_commit", "2" * 40),
                                         ("release_id", row["release_id"] + 1), ("asset_id", row["asset_id"] + 1),
                                         ("release_target", "master"), ("asset", "wrong.jar"),
                                         ("sha256", "b" * 64), ("bytes", row["bytes"] + 1)):
                        with self.subTest(repo=repo, field=field), patch.dict(row, {field: value}):
                            lock_file.write_text(json.dumps(self.lock))
                            with self.assertRaises(ValueError):
                                r161.published_source(repo)

    def test_historical_and_current_lock_selection_rejects_cross_revision_and_unknown_inputs(self):
        matrices = {revision: json.loads((official.ROOT / f"scripts/fixtures/r{revision}-addon-release-matrix.json")
                                         .read_text()) for revision in (158, 159, 160, 161, 162, 163, 164, 165, 166, 167, 168, 169, 170, 171, 172, 173, 174, 175, 176, 177, 178, 179, 180, 181, 182, 183, 184)}
        matrices[185] = self.matrix
        for revision, matrix in matrices.items():
            self.assertEqual(f"r{revision}-official-addon-releases.json", official.lock_path(revision).name)
            for lock_revision in matrices:
                lock = json.loads(official.lock_path(lock_revision).read_text())
                with self.subTest(revision=revision, lock_revision=lock_revision):
                    if revision == lock_revision:
                        self.assertEqual(45, len(official.validate_local(matrix, lock, True)))
                    else:
                        with self.assertRaisesRegex(ValueError, "matching"):
                            official.validate_local(matrix, lock)
        for revision in (157, 186, 185.0, "185", 184.0, "184", 183.0, "183", 182.0, "182", 181.0, "181", 180.0, "180", 179.0, "179", 178.0, "178", 177.0, "177", 176.0, "176", 175.0, "175", 174.0, "174", 173.0, "173", 172.0, "172", 171.0, "171", 170.0, "170", 169.0, "169", 168.0, "168", 167.0, "167", 166.0, "166", 165.0, "165", 164.0, "164", 163.0, "163", 162.0, "162", 161.0, "161", 159.0, "159", 160.0, "160", True, None):
            with self.subTest(revision=revision):
                with self.assertRaisesRegex(ValueError, "reviewed"):
                    official.lock_path(revision)
                matrix, lock = deepcopy(self.matrix), deepcopy(self.lock)
                matrix["bundle_revision"] = lock["bundle_revision"] = revision
                with self.assertRaisesRegex(ValueError, "matching"):
                    official.validate_local(matrix, lock)

    def test_completing_tinker_alone_cannot_clear_support_release_blockers(self):
        matrix, lock = deepcopy(self.matrix), deepcopy(self.lock)
        pending = pending_updates_fixture()
        self.assertEqual(4, len(pending))
        remaining = [row for row in pending
                     if row["repository"] != "wickidcow/SF_SlimeTinkerIE2"]
        self.assertEqual(3, len(remaining))
        matrix["pending_addon_updates"] = remaining
        lock["pending_addon_updates"] = deepcopy(remaining)
        official.validate_local(matrix, lock)
        with self.assertRaisesRegex(ValueError, "incomplete") as error:
            official.validate_local(matrix, lock, require_complete=True)
        for row in remaining:
            self.assertIn(row["repository"], str(error.exception))

    def test_each_unfinished_successor_blocks_release_even_with_complete_official_bytes(self):
        for pending in pending_updates_fixture():
            with self.subTest(repository=pending["repository"]):
                matrix, lock = deepcopy(self.matrix), deepcopy(self.lock)
                matrix["pending_addon_updates"] = [pending]
                lock["pending_addon_updates"] = [deepcopy(pending)]
                official.validate_local(matrix, lock)
                with self.assertRaisesRegex(ValueError, "incomplete") as error:
                    official.validate_local(matrix, lock, require_complete=True)
                self.assertIn(pending["repository"], str(error.exception))

    def test_pending_lists_must_match_in_both_directions(self):
        for side in ("matrix", "lock"):
            with self.subTest(side=side):
                matrix, lock = deepcopy(self.matrix), deepcopy(self.lock)
                changed = matrix if side == "matrix" else lock
                changed["pending_addon_updates"] = pending_updates_fixture()
                with self.assertRaisesRegex(ValueError, "explicit and consistent"):
                    official.validate_local(matrix, lock, require_complete=True)

    def test_source_release_identity_and_pending_substitutions_fail_closed(self):
        mutations = [
            ("source_commit", "0" * 40), ("source_tree", "bad"), ("release_id", 0),
            ("asset_id", -1), ("bytes", True), ("sha256", "abc"),
            ("tag", "v0.0.0"), ("asset", "../unsafe.jar"), ("jar", "old.jar"),
            ("api_version", "26.3"), ("plugin_version", "1.0-SNAPSHOT"),
        ]
        for field, value in mutations:
            with self.subTest(field=field):
                changed = deepcopy(self.lock)
                changed["releases"][0][field] = value
                with self.assertRaises(ValueError):
                    official.validate_local(self.matrix, changed)
        for mode in ("missing", "duplicate", "pending", "revision"):
            with self.subTest(mode=mode):
                changed = deepcopy(self.lock)
                if mode == "missing": changed["releases"].pop()
                if mode == "duplicate": changed["releases"][1] = changed["releases"][0]
                if mode == "pending": changed["pending_addon_updates"] = pending_updates_fixture()
                if mode == "revision": changed["bundle_revision"] = 157
                with self.assertRaises(ValueError):
                    official.validate_local(self.matrix, changed)

    def test_exact_tag_and_tree_are_required_even_for_branch_named_release_target(self):
        row = next(row for row in self.lock["releases"] if row["release_target"] == "main")
        prefix = "https://api.github.com/repos/" + row["repository"]
        ref = {"object": {"sha": row["source_commit"], "type": "commit",
                          "url": prefix + "/git/commits/" + row["source_commit"]}}
        commit = {"sha": row["source_commit"], "tree": {"sha": row["source_tree"]}}
        release = {"id": row["release_id"], "tag_name": row["tag"], "target_commitish": "main",
                   "draft": False, "prerelease": False, "assets": [{"id": row["asset_id"],
                   "name": row["asset"], "size": row["bytes"], "digest": "sha256:" + row["sha256"],
                   "state": "uploaded", "browser_download_url": official.receipt(row)["url"]}]}
        def get_json(url):
            if "/git/ref/" in url: return ref
            if "/git/commits/" in url: return commit
            return release
        official.verify_remote_metadata(row, get_json)
        for target, key, value in ((ref["object"], "sha", "0" * 40), (commit["tree"], "sha", "0" * 40),
                                   (release, "id", 1), (release, "draft", True), (release, "prerelease", True),
                                   (release["assets"][0], "id", 1), (release["assets"][0], "digest", "sha256:" + "0" * 64)):
            original = target[key]
            target[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                official.verify_remote_metadata(row, get_json)
            target[key] = original

    def test_rehashed_incompatible_bytecode_and_descriptor_are_still_rejected(self):
        row = deepcopy(self.lock["releases"][0])
        blob = fake_jar(row, "too-new", major=69)
        row.update(bytes=len(blob), sha256=hashlib.sha256(blob).hexdigest())
        with self.assertRaisesRegex(ValueError, "Java 21"):
            official.verify_binary(blob, row)
        blob = fake_jar(row, "wrong-declaration")
        row.update(bytes=len(blob), sha256=hashlib.sha256(blob).hexdigest(), folia_declared=True)
        with self.assertRaisesRegex(ValueError, "Folia declaration"):
            official.verify_binary(blob, row)

    def test_workflow_keeps_pair_gates_and_checks_all_official_bytes_before_packaging(self):
        text = (official.ROOT / ".github/workflows/build-sfl-addons-compat-bundle.yml").read_text()
        source = text.index('export SOURCE_BUILD_SHA256=')
        pair = text.index('python3 tools/scripts/stage_published_pair.py --addon')
        stage = text.index('python3 -m scripts.stage_r158_official_addons --jars collected/jars --metadata collected/metadata\n')
        verify = text.index('python3 -m scripts.stage_r158_official_addons --jars collected/jars --metadata collected/metadata --verify-only')
        package = text.index('(cd bundle && zip -9 -q "../${BUNDLE_NAME}" ./*)')
        final = text.index('python3 scripts/verify_published_addon_bundle.py "$BUNDLE_NAME"')
        self.assertTrue(source < pair < stage < verify < package < final)
        release = (official.ROOT / ".github/workflows/reproducible-release.yml").read_text()
        self.assertIn('"dist/${CANONICAL_ADDON_BUNDLE}" --require-complete', release)
        self.assertIn('scripts.test_native_storage_probe_contracts', text)
        self.assertIn('scripts.test_black_market_probe_contracts', text)


class R158StagingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.jars, self.meta = self.root / "jars", self.root / "metadata"
        self.jars.mkdir(); self.meta.mkdir()
        self.matrix, self.lock = json.loads(official.MATRIX.read_text()), json.loads(official.LOCK.read_text())
        self.pair = deepcopy(staging.load_release_lock())
        self.raw = {}
        for pin in self.lock["releases"]:
            raw, compiled = fake_jar(pin, "official"), fake_jar(pin, "new-source-build")
            pin.update(bytes=len(raw), sha256=hashlib.sha256(raw).hexdigest())
            self.raw[pin["repository"]] = raw
            rec = {"repository": pin["repository"], "slug": pin["slug"], "commit": pin["source_commit"],
                   "version": pin["plugin_version"], "jar": pin["jar"], "artifact_base": pin["artifact_base"],
                   "sha256": hashlib.sha256(compiled).hexdigest(),
                   "distributable_api": "26.3.build.253-stable", "secondary_platforms": ["Folia", "Leaf"]}
            jar = self.jars / pin["jar"]
            jar.write_bytes(compiled)
            if pin["repository"] in official.PAIR_REPOSITORIES:
                key = "networks" if pin["slug"] == "networksexp" else "ie2"
                self.pair["addons"][key]["published_artifact"].update(bytes=len(raw), sha256=pin["sha256"])
                jar.write_bytes(raw)
                rec["source_build_sha256"] = rec["sha256"]
                rec["sha256"] = pin["sha256"]
                rec["published_artifact"] = {"repository": pin["repository"], "source": pin["source_commit"],
                    "url": official.receipt(pin)["url"], **validate_jar(jar, pin["plugin_name"], pin["plugin_version"])}
            (self.meta / (pin["slug"] + ".json")).write_text(json.dumps(rec))
        patcher = patch.object(staging, "load_release_lock", return_value=self.pair)
        patcher.start(); self.addCleanup(patcher.stop)

    def snapshot(self):
        return {str(p.relative_to(self.root)): p.read_bytes()
                for p in self.root.rglob("*") if p.is_file()}

    def stage(self):
        staging.stage(self.jars, self.meta, self.matrix, self.lock, self.raw)

    def manifest(self):
        return {"bundle_revision": self.matrix["bundle_revision"], "pending_addon_updates": deepcopy(self.lock["pending_addon_updates"]),
                "eligible_for_release": not self.lock["pending_addon_updates"],
                "addons": [json.loads(p.read_text()) for p in sorted(self.meta.glob("*.json"))]}

    def test_all45_exact_official_jars_and_independent_source_hashes_roundtrip(self):
        self.stage()
        staging.verify_staged(self.jars, self.meta, self.matrix, self.lock)
        for pin in self.lock["releases"]:
            rec = json.loads((self.meta / (pin["slug"] + ".json")).read_text())
            self.assertEqual(self.raw[pin["repository"]], (self.jars / pin["jar"]).read_bytes())
            self.assertEqual(official.receipt(pin), rec["published_artifact"])
            self.assertNotEqual(rec["sha256"], rec["source_build_sha256"])
        official.verify_records(self.manifest(), self.lock, lambda name: (self.jars / name).read_bytes(), True)

    def test_bad_last_official_binary_does_not_replace_any_source(self):
        before = self.snapshot()
        self.raw[self.lock["releases"][-1]["repository"]] += b"changed"
        with self.assertRaises(ValueError): self.stage()
        self.assertEqual(before, self.snapshot())

    def test_bad_last_source_receipt_does_not_replace_any_source(self):
        pin = self.lock["releases"][-1]
        path = self.meta / (pin["slug"] + ".json")
        rec = json.loads(path.read_text()); rec["commit"] = "0" * 40
        path.write_text(json.dumps(rec)); before = self.snapshot()
        with self.assertRaisesRegex(ValueError, "Source build identity"): self.stage()
        self.assertEqual(before, self.snapshot())

    def test_pair_source_checksum_and_independent_receipt_remain_mandatory(self):
        path = self.meta / "networksexp.json"
        rec = json.loads(path.read_text()); del rec["source_build_sha256"]
        path.write_text(json.dumps(rec)); before = self.snapshot()
        with self.assertRaisesRegex(ValueError, "storage-pair receipt"): self.stage()
        self.assertEqual(before, self.snapshot())

    def test_final_archive_gate_rejects_rebuilt_bytes_and_forged_provenance(self):
        self.stage(); manifest = self.manifest()
        read = lambda name: (self.jars / name).read_bytes()
        official.verify_records(manifest, self.lock, read)
        for field, value in (("source_build_sha256", ""), ("commit", "0" * 40),
                             ("published_artifact", {}), ("folia_declared", "false")):
            changed = deepcopy(manifest); changed["addons"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                official.verify_records(changed, self.lock, read)
        pin = self.lock["releases"][0]
        (self.jars / pin["jar"]).write_bytes(fake_jar(pin, "same-version-rebuilt"))
        with self.assertRaisesRegex(ValueError, "immutable pin"):
            official.verify_records(manifest, self.lock, read)

    def test_complete_zip_entrypoint_accepts_completed_lock_and_rejects_old_revision(self):
        self.stage()
        manifest = self.manifest()
        manifest["compatibility"] = self.matrix["compatibility"]
        lock = self.root / "test-lock.json"
        lock.write_text(json.dumps(self.lock))
        bundle = self.root / "candidate.zip"
        with zipfile.ZipFile(bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
            for jar in self.jars.glob("*.jar"):
                archive.write(jar, jar.name)
        with patch.object(official, "LOCK", lock):
            self.assertEqual(45, validate_bundle(bundle)["addon_count"])
            self.assertEqual(45, validate_bundle(bundle, require_complete=True)["addon_count"])
        manifest["bundle_revision"] = 155
        with zipfile.ZipFile(bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
            for jar in self.jars.glob("*.jar"):
                archive.write(jar, jar.name)
        with self.assertRaisesRegex(ValueError, "current source matrix"):
            validate_bundle(bundle, require_complete=True)

    def test_current_bundle_cannot_reuse_historical_release_lock_or_revision(self):
        self.stage()
        manifest = self.manifest()
        historical_lock = json.loads(official.lock_path(158).read_text())
        read = lambda name: (self.jars / name).read_bytes()
        with self.assertRaisesRegex(ValueError, "matching"):
            official.verify_records(manifest, historical_lock, read)
        manifest["bundle_revision"] = 158
        with self.assertRaisesRegex(ValueError, "matching"):
            official.verify_records(manifest, self.lock, read)
        manifest["compatibility"] = self.matrix["compatibility"]
        bundle = self.root / "relabeled-current.zip"
        with zipfile.ZipFile(bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
            for jar in self.jars.glob("*.jar"):
                archive.write(jar, jar.name)
        with patch.object(official, "lock_path", wraps=official.lock_path) as selected:
            with self.assertRaisesRegex(ValueError, "source/slug mismatch"):
                validate_bundle(bundle)
            selected.assert_called_once_with(158)

    def test_zip_entrypoint_rejects_unknown_and_non_integer_revisions(self):
        self.stage()
        manifest = self.manifest()
        manifest["compatibility"] = self.matrix["compatibility"]
        bundle = self.root / "invalid-revision.zip"
        for revision in (186, 185.0, "185", 184.0, "184", 183.0, "183", 182.0, "182", 181.0, "181", 180.0, "180", 179.0, "179", 178.0, "178", 177.0, "177", 176.0, "176", 175.0, "175", 174.0, "174", 173.0, "173", 172.0, "172", 171.0, "171", 170.0, "170", 169.0, "169", 168.0, "168", 167.0, "167", 166.0, "166", 165.0, "165", 164.0, "164", 163.0, "163", 162.0, "162", 161.0, "161", 158.5, 158.0, 159.0, "159", 160.0, "160", True, None):
            with self.subTest(revision=revision):
                manifest["bundle_revision"] = revision
                with zipfile.ZipFile(bundle, "w") as archive:
                    archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
                    for jar in self.jars.glob("*.jar"):
                        archive.write(jar, jar.name)
                with self.assertRaisesRegex(ValueError, "revision"):
                    validate_bundle(bundle)

    def test_zip_entrypoint_rejects_synthetic_pending_and_mismatched_snapshots(self):
        self.stage()
        original = self.manifest()
        original["compatibility"] = self.matrix["compatibility"]
        pending = pending_updates_fixture()
        lock = self.root / "test-lock.json"
        bundle = self.root / "candidate.zip"
        scenarios = (
            (pending, pending, False, True, "incomplete"),
            ([], pending, True, True, "explicit and consistent"),
            (pending, [], False, True, "explicit and consistent"),
            (pending, pending, True, False, "release-ineligible"),
            ([], [], False, True, "release-ineligible"),
        )
        for manifest_pending, lock_pending, eligible, require_complete, error in scenarios:
            with self.subTest(manifest_pending=len(manifest_pending), lock_pending=len(lock_pending),
                              eligible=eligible, require_complete=require_complete):
                manifest, changed_lock = deepcopy(original), deepcopy(self.lock)
                manifest["pending_addon_updates"] = deepcopy(manifest_pending)
                manifest["eligible_for_release"] = eligible
                changed_lock["pending_addon_updates"] = deepcopy(lock_pending)
                lock.write_text(json.dumps(changed_lock))
                with zipfile.ZipFile(bundle, "w") as archive:
                    archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
                    for jar in self.jars.glob("*.jar"):
                        archive.write(jar, jar.name)
                with patch.object(official, "LOCK", lock):
                    if manifest_pending == lock_pending and manifest_pending and not eligible:
                        self.assertEqual(45, validate_bundle(bundle)["addon_count"])
                    with self.assertRaisesRegex(ValueError, error):
                        validate_bundle(bundle, require_complete=require_complete)

    def test_prior_fluffy_targets_and_independent_pair_receipt_remain_required(self):
        self.stage()
        manifest = self.manifest()
        for repo, field, value in (("wickidcow/SF_FluffyMachines", "secondary_platforms", []),
                                   ("wickidcow/SF_FluffyMachines", "distributable_api", ""),
                                   ("wickidcow/SF_NetworksExp", "storage_pair_receipt", {}),
                                   ("wickidcow/SF_InfinityExpansion2", "storage_pair_receipt", {})):
            changed = deepcopy(manifest)
            next(row for row in changed["addons"] if row["repository"] == repo)[field] = value
            with self.subTest(repo=repo, field=field), self.assertRaises(ValueError):
                official.verify_records(changed, self.lock, lambda name: (self.jars / name).read_bytes())

    def test_extra_jar_is_rejected_before_any_source_replacement(self):
        (self.jars / "unexpected.jar").write_bytes(b"unexpected")
        before = self.snapshot()
        with self.assertRaisesRegex(ValueError, "set differs"):
            self.stage()
        self.assertEqual(before, self.snapshot())

    def test_symlink_and_extra_jar_refused(self):
        pin = self.lock["releases"][0]; jar = self.jars / pin["jar"]
        external = self.root / "external.jar"; external.write_bytes(jar.read_bytes())
        jar.unlink(); jar.symlink_to(external)
        with self.assertRaisesRegex(ValueError, "missing"): self.stage()
        jar.unlink(); jar.write_bytes(external.read_bytes()); external.unlink()
        self.stage(); (self.jars / "unexpected.jar").write_bytes(b"unexpected")
        with self.assertRaisesRegex(ValueError, "set differs"):
            staging.verify_staged(self.jars, self.meta, self.matrix, self.lock)


if __name__ == "__main__":
    unittest.main()
