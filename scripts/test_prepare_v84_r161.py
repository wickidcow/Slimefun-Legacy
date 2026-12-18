"""Offline tests. No GitHub requests, activation, or writes to the checkout."""
from __future__ import annotations

from copy import deepcopy
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

from scripts import prepare_v84_r161 as stage
from scripts import r158_official_addons as official


class PrepareR161Test(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name).resolve()
        self.out = self.directory / "review"
        # The one-time staging command still requires a pristine r160 checkout.
        # Rebuild that exact isolated baseline from history for these offline tests.
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name).resolve()
        archived = stage.ROOT / "scripts/fixtures/r160-addon-release-matrix.json"
        lock = (stage.ROOT / stage.LOCK).read_bytes()
        released = {r["repository"]: r for r in json.loads(lock)["releases"]}
        files = {stage.MATRIX: archived.read_bytes(), stage.LOCK: lock}
        for name in (stage.DISTRIBUTION, stage.NATIVE):
            storage = json.loads((stage.ROOT / name).read_bytes())
            storage["addons"]["networks"] = stage.storage_pin(released[stage.NETWORKS])
            if name == stage.NATIVE:
                historical = official.ROOT / "scripts/runtime/paired_addon_storage/fixture-lock.json"
                storage["fixture_sources"] = json.loads(historical.read_bytes())["fixture_sources"]
            storage["addons"]["ie2"] = stage.storage_pin(released["wickidcow/SF_InfinityExpansion2"])
            files[name] = (json.dumps(storage, indent=2, ensure_ascii=False) + "\n").encode()
        for name, data in files.items():
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_bytes(data)
        self.start_patch(patch.object(stage, "ROOT", root))
        self.originals = stage.baseline()
        self.matrix = json.loads(self.originals[stage.MATRIX])
        self.rows = json.loads(self.originals[stage.LOCK])["releases"]
        self.api = {}
        self.urls = {}
        self.downloads = []
        for index, old in enumerate(self.rows):
            repo = old["repository"]
            row = old.copy()
            if repo in stage.QUALIFIED:
                pin = stage.QUALIFIED[repo]
                ids = pin.published_ids or (1000 + index, 2000 + index)
                source = "a" * 40 if repo == stage.NETWORKS else pin.source
                row.update(tag="v" + pin.version, source_commit=source, source_tree=pin.tree,
                           release_target=source, release_id=ids[0], asset_id=ids[1],
                           asset=f"SF_{old['artifact_base']}{pin.version}.jar",
                           bytes=pin.size, sha256=pin.digest)
            prefix = f"https://api.github.com/repos/{repo}"
            tag, source = row["tag"], row["source_commit"]
            commit = f"{prefix}/git/commits/{source}"
            ref = f"{prefix}/git/ref/tags/{tag}"
            release = f"{prefix}/releases/tags/{tag}"
            self.urls[repo] = (ref, commit, release)
            self.api[ref] = {"object": {"sha": source, "type": "commit", "url": commit}}
            self.api[commit] = {"sha": source, "tree": {"sha": row["source_tree"]}}
            self.api[release] = {
                "id": row["release_id"], "target_commitish": row["release_target"],
                "tag_name": tag, "draft": False, "prerelease": False,
                "assets": [{"name": row["asset"], "id": row["asset_id"], "size": row["bytes"],
                            "digest": "sha256:" + row["sha256"], "state": "uploaded",
                            "browser_download_url": official.receipt(row)["url"]}],
            }
        # Exercise the real download/metadata path. The fixture has no public JAR files.
        self.start_patch(patch.object(official.urllib.request, "urlopen", side_effect=self.urlopen))
        self.real_verify = official.verify_binary
        self.binary = self.start_patch(patch.object(official, "verify_binary"))

    def start_patch(self, mock):
        self.addCleanup(mock.stop)
        return mock.start()

    def urlopen(self, request, timeout):
        url = request.full_url
        if url.startswith("https://github.com/"):
            self.downloads.append(url)
            return io.BytesIO(b"mock JAR")
        if url not in self.api:
            raise HTTPError(url, 404, "Not Found", {}, None)
        return io.BytesIO(json.dumps(self.api[url]).encode())

    def reject(self, reason):
        with self.assertRaisesRegex(ValueError, reason):
            stage.stage(self.out)
        self.assertFalse(self.out.exists())
        self.assertEqual(self.originals, stage.baseline())

    def test_exact_five_changes_and_two_linked_storage_locks(self):
        stage.stage(self.out)
        self.assertEqual(45, self.binary.call_count)
        self.assertEqual(45, len(set(self.downloads)))
        self.assertEqual(self.originals, stage.baseline())
        self.assertEqual(162, official.CURRENT_REVISION)
        self.assertIn(161, official.REVIEWED_REVISIONS)
        paths = {p.relative_to(self.out).as_posix() for p in self.out.rglob("*") if p.is_file()}
        archive = "scripts/fixtures/r160-addon-release-matrix.json"
        lock = "compatibility/r161-official-addon-releases.json"
        self.assertEqual({archive, lock, stage.MATRIX, stage.DISTRIBUTION, stage.NATIVE}, paths)
        self.assertEqual(self.originals[stage.MATRIX], (self.out / archive).read_bytes())
        proposed = json.loads((self.out / stage.MATRIX).read_bytes())
        releases = json.loads((self.out / lock).read_bytes())
        for before, after, key in [(self.matrix["addons"], proposed, "addons"),
                                   (self.rows, releases, "releases")]:
            self.assertEqual(161, after["bundle_revision"])
            self.assertEqual([], after["pending_addon_updates"])
            self.assertEqual([r["repository"] for r in before], [r["repository"] for r in after[key]])
            self.assertEqual(set(stage.QUALIFIED), {a["repository"] for a, b in
                                                    zip(before, after[key]) if a != b})
        by_repo = {r["repository"]: r for r in releases["releases"]}
        for row in proposed["addons"]:
            self.assertEqual(row["source_commit"], by_repo[row["repository"]]["source_commit"])
        self.assertEqual("a" * 40, by_repo[stage.NETWORKS]["source_commit"])
        for name in (stage.DISTRIBUTION, stage.NATIVE):
            expected = json.loads(self.originals[name])
            expected["addons"]["networks"] = stage.storage_pin(by_repo[stage.NETWORKS])
            self.assertEqual(expected, json.loads((self.out / name).read_bytes()))

    def test_either_missing_publication_stops_before_download(self):
        for repo in (stage.NETWORKS, stage.MAGIC):
            for url in self.urls[repo][::2]:
                with self.subTest(url=url), patch.dict(self.api):
                    del self.api[url]
                    self.reject("Missing official publication")
                    self.assertFalse(self.downloads)

    def test_changed_tag_source_or_tree_refused_even_for_matching_binary(self):
        for repo in (stage.NETWORKS, stage.MAGIC):
            ref, commit, _ = self.urls[repo]
            for data, key, value, match in [
                    (self.api[ref]["object"], "type", "tag", "tag source"),
                    (self.api[commit], "sha", "b" * 40, "source tree"),
                    (self.api[commit]["tree"], "sha", "c" * 40, "source tree")]:
                with self.subTest(repo=repo, key=key), patch.dict(data, {key: value}):
                    self.reject(match)

    def test_unpublished_or_wrong_asset_refused(self):
        release = self.api[self.urls[stage.MAGIC][2]]
        asset = release["assets"][0]
        for data, key, value, match in [
                (release, "draft", True, "release identity"),
                (release, "prerelease", True, "release identity"),
                (release, "id", True, "Invalid or reused"),
                (release, "tag_name", "v1.1.23", "release identity"),
                (release, "target_commitish", "master", "release identity"),
                (release, "assets", [asset, deepcopy(asset)], "one official asset"),
                (asset, "id", 0, "Invalid or reused"),
                (asset, "id", 829047848, "Invalid or reused"),
                (asset, "state", "new", "asset identity"),
                (asset, "digest", "sha256:" + "1" * 64, "asset identity"),
                (asset, "size", asset["size"] + 1, "asset identity"),
                (asset, "browser_download_url", "https://example.invalid/", "asset identity")]:
            with self.subTest(key=key, value=value), patch.dict(data, {key: value}):
                self.reject(match)

    def test_previously_verified_publication_cannot_change_id(self):
        for repo in ("wickidcow/SF_JustEnoughGuide", "wickidcow/WorldEditSlimefun"):
            with self.subTest(repo=repo), patch.dict(self.api[self.urls[repo][2]], {"id": 3333}):
                self.reject("release identity")

    def test_real_binary_check_rejects_substitution_despite_matching_metadata(self):
        self.binary.side_effect = self.real_verify
        self.reject("Official addon bytes differ")
        self.assertEqual(1, len(self.downloads))

    def test_last_binary_failure_leaves_no_partial_files(self):
        self.binary.side_effect = [None] * 44 + [ValueError("bad last JAR")]
        self.reject("bad last JAR")
        self.assertEqual([], list(self.directory.iterdir()))

    def test_publication_changes_during_downloads_leave_no_output(self):
        for repo in (stage.NETWORKS, stage.MAGIC):
            with self.subTest(repo=repo), patch.dict(self.api):
                self.binary.reset_mock()
                release = self.urls[repo][2]

                def replace_asset(data, row):
                    if self.binary.call_count == 45:
                        changed = deepcopy(self.api[release])
                        changed["assets"][0]["id"] += 100
                        self.api[release] = changed

                self.binary.side_effect = replace_asset
                self.reject("asset identity")
                self.assertEqual(45, self.binary.call_count)

    def test_changed_baseline_or_mismatched_native_lock_stops_before_download(self):
        for name in stage.BASELINE:
            with self.subTest(name=name), patch.dict(stage.BASELINE, {name: "0" * 64}):
                with self.assertRaisesRegex(ValueError, "Changed r160 baseline"):
                    stage.stage(self.out)
        native = json.loads(self.originals[stage.NATIVE])
        native["addons"]["ie2"]["version"] = "2.0.16"
        with patch.object(stage, "baseline", return_value=self.originals | {stage.NATIVE: json.dumps(native)}):
            with self.assertRaisesRegex(ValueError, "Inconsistent"):
                stage.stage(self.out)
        self.assertFalse(self.out.exists())
        self.assertFalse(self.downloads)

    def test_refuses_existing_checkout_and_symlink_outputs(self):
        link = self.directory / "link"
        link.symlink_to(self.directory, target_is_directory=True)
        for out in (self.directory, stage.ROOT / "r161-review", link / "review", link):
            with self.subTest(out=out), self.assertRaisesRegex(ValueError, "outside"):
                stage.stage(out)
        self.assertFalse(self.downloads)


if __name__ == "__main__":
    unittest.main()
