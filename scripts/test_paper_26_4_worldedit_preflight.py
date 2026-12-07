"""Offline provider-admission controls; no actual download or world required."""
import json
import unittest
from unittest.mock import patch

from scripts import paper_26_4_worldedit_preflight as subject


class WorldEdit264AdmissionTest(unittest.TestCase):
    project = {"slug": "worldedit", "source_url": "https://github.com/EngineHub/WorldEdit",
               "id": "worldeditID"}

    def candidate(self, games=None, loaders=None):
        return {"id": "Version1", "project_id": self.project["id"],
                "game_versions": ["26.4-rc-1"] if games is None else games,
                "loaders": ["paper"] if loaders is None else loaders,
                "version_type": "beta", "date_published": "2026-12-06T00:00:00Z",
                "version_number": "7.4.7-beta",
                "files": [{"primary": True, "filename": "worldedit-bukkit-7.4.7-beta.jar",
                           "size": 8, "hashes": {"sha512": "a" * 128},
                           "url": "https://cdn.modrinth.com/data/a/versions/b/worldedit.jar"}]}

    def responses(self, versions):
        return [json.dumps(self.project).encode(), json.dumps(versions).encode()]

    def test_empty_or_old_or_wrong_loader_is_not_tested(self):
        for versions in ([], [self.candidate(games=["26.3"])],
                         [self.candidate(loaders=["fabric"])]):
            evidence = {}
            with self.subTest(versions=versions), patch.object(
                subject.worldedit, "request_bytes", side_effect=self.responses(versions)
            ) as request:
                self.assertIsNone(subject.discover_provider("26.4-rc-1", evidence))
                self.assertEqual(request.call_count, 2)
                self.assertEqual(evidence["native_test"], "NOT_EXECUTED")
                self.assertEqual(evidence["status"], "NO_EXPLICITLY_SUPPORTED_PROVIDER")

    def test_exact_candidate_requires_validated_raw_artifact(self):
        evidence = {}
        data = b"fake-jar"
        with patch.object(subject.worldedit, "request_bytes",
                          side_effect=self.responses([self.candidate()]) + [data]) as request, \
             patch.object(subject.worldedit, "validate_jar",
                          return_value={"name": "WorldEdit", "descriptor_version": "7.4.7-beta",
                                        "sha256": subject.digest(data)}) as verify:
            provider = subject.discover_provider("26.4-rc-1", evidence)
            self.assertEqual(request.call_count, 3)
            verify.assert_called_once()
        self.assertEqual(provider["bytes"], data)
        self.assertEqual(evidence["native_test"], "NOT_EXECUTED")
        self.assertEqual(evidence["provider"]["version_id"], "Version1")

    def test_failed_checksum_never_falls_back(self):
        with patch.object(subject.worldedit, "request_bytes",
                          side_effect=self.responses([self.candidate()]) + [b"bad"]) as request, \
             patch.object(subject.worldedit, "validate_jar",
                          side_effect=ValueError("checksum mismatch")):
            with self.assertRaisesRegex(ValueError, "checksum mismatch"):
                subject.discover_provider("26.4-rc-1", {})
        self.assertEqual(request.call_count, 3)

    def test_wrong_project_or_malformed_response_fails(self):
        wrong = {**self.project, "source_url": "https://github.com/other/worldedit"}
        with patch.object(subject.worldedit, "request_bytes",
                          return_value=json.dumps(wrong).encode()):
            with self.assertRaises(ValueError):
                subject.discover_provider("26.4-rc-1", {})
        with patch.object(subject.worldedit, "request_bytes",
                          side_effect=self.responses({"not": "a list"})):
            with self.assertRaises(ValueError):
                subject.discover_provider("26.4-rc-1", {})

    def test_no_unreviewed_version_family(self):
        with patch.object(subject.worldedit, "request_bytes") as request:
            with self.assertRaises(RuntimeError):
                subject.discover_provider("26.4", {})
            request.assert_not_called()


if __name__ == "__main__":
    unittest.main()
