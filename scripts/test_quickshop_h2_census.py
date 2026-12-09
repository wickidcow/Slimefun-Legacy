"""Actual JDBC fixture controls; never open an operator/retained source store.

Set QUICKSHOP_H2_TEST_JAR, QUICKSHOP_H2_TEST_JAVA_HOME,
QUICKSHOP_H2_TEST_TEMPLATE_ZIP and QUICKSHOP_H2_TEST_WORK explicitly to run
the actual fixture suite. With no fixture environment it is explicitly skipped.
The factory only creates bounded synthetic copies of the pinned empty template.
"""
import contextlib
import hashlib
import io
import json
import os
import stat
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

import quickshop_h2_census as producer
from quickshop_census import census
from quickshop_h2_projection import validate_projection

TEMPLATE_SHA256 = "ef831800368dacaf31d92259a8dbb65850d681e86476db2ed6de81ee5e9187e8"
FACTORY = Path(__file__).parent / "quickshop-h2-fixture" / "QuickShopH2FixtureFactory.java"


class FixtureBoundaryTest(unittest.TestCase):
    def test_operational_entry_refuses_without_opening_any_input(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual(producer.main(), 2)
        report = json.loads(output.getvalue())
        self.assertEqual(report["reason"], "NO_QUALIFIED_PROCESS_ISOLATION_PROFILE")
        self.assertEqual(report["total_coverage"], "UNVERIFIED")
        self.assertFalse(report["epoch_verified"])
        self.assertFalse(report["migration_verified"])

    def test_duplicate_child_receipt_keys_are_refused(self):
        with self.assertRaises(producer.FixtureRefusal):
            json.loads('{"status":1,"status":2}', object_pairs_hook=producer._object)


class JDBCFixtureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        names = ("QUICKSHOP_H2_TEST_JAR", "QUICKSHOP_H2_TEST_JAVA_HOME",
                 "QUICKSHOP_H2_TEST_TEMPLATE_ZIP", "QUICKSHOP_H2_TEST_WORK")
        values = [os.environ.get(name) for name in names]
        if not any(values):
            raise unittest.SkipTest("actual JDBC fixtures require explicit pinned fixture inputs")
        if not all(values):
            raise AssertionError("incomplete JDBC fixture environment")
        cls.driver, cls.java_home, cls.template, cls.work = map(Path, values)
        if producer._digest(cls.driver, producer.H2_BYTES) != {
                "bytes": producer.H2_BYTES, "sha256": producer.H2_SHA256}:
            raise AssertionError("wrong H2 test driver")
        if producer._digest(cls.template, 61560) != {"bytes": 61560, "sha256": TEMPLATE_SHA256}:
            raise AssertionError("wrong stopped empty template")
        cls.work.mkdir(mode=0o700, exist_ok=False)
        cls.environment = {"LANG": "C.UTF-8", "LC_ALL": "C.UTF-8", "PATH": str(cls.java_home / "bin")}
        cls.classes = cls.work / "factory-classes"
        cls.classes.mkdir(mode=0o700)
        command = [str(cls.java_home / "bin/javac"), "-J-Xmx128m", "-J-XX:ActiveProcessorCount=2",
                   "-J-XX:-UsePerfData", "--release", "21", "-Xlint:all", "-Werror", "-encoding", "UTF-8",
                   "-d", str(cls.classes), str(FACTORY)]
        result = producer._run_bounded(command, cls.work, cls.environment, 30.0)
        producer._process_receipt(cls.work, "factory-compile", result)
        if result["reason"] or result["exit_code"] != 0:
            raise AssertionError("synthetic factory did not compile")
        cls.input_pins = {str(path): producer._digest(path, 4 * 1024 * 1024)
                          for path in (cls.driver, cls.template, FACTORY, producer.SOURCE)}
        cls.fixtures = {}
        cls.observations = []
        cls.sequence = 0

    @classmethod
    def tearDownClass(cls):
        if not hasattr(cls, "input_pins"):
            return
        final = {name: producer._digest(Path(name), 4 * 1024 * 1024) for name in cls.input_pins}
        if final != cls.input_pins:
            raise AssertionError("qualification inputs changed")
        producer._json(cls.work / "fixture-observations.json", {
            "status": "OUTCOMES_RECORDED_SEE_UNIT_TEST_VERDICT", "inputs": cls.input_pins,
            "inputs_unchanged": True, "observations": cls.observations,
            "scope": "TRUSTED_STOPPED_FIXTURE_ONLY", "os_isolation_guarantee": False,
            "epoch_verified": False, "migration_verified": False, "total_coverage": "UNVERIFIED"})

    @classmethod
    def fixture(cls, scenario):
        if scenario in cls.fixtures:
            return cls.fixtures[scenario]
        source_dir = cls.work / (scenario + "-source")
        command = [str(cls.java_home / "bin/java"), "-Xmx128m", "-XX:ActiveProcessorCount=2", "-XX:-UsePerfData",
                   "-cp", str(cls.classes) + os.pathsep + str(cls.driver),
                   "QuickShopH2FixtureFactory", str(cls.template), scenario, str(source_dir)]
        result = producer._run_bounded(command, cls.work, cls.environment, 30.0)
        producer._process_receipt(cls.work, "factory-" + scenario, result)
        if result["reason"] or result["exit_code"] != 0:
            raise AssertionError("synthetic fixture creation refused: " + scenario)
        source = source_dir / "shops.mv.db"
        copy_dir = cls.work / (scenario + "-copy")
        copy_dir.mkdir(mode=0o700)
        archive = copy_dir / "snapshot.zip"
        entry = zipfile.ZipInfo("shops.mv.db", date_time=(2026, 12, 9, 0, 0, 0))
        entry.compress_type = zipfile.ZIP_STORED
        entry.create_system = 3
        entry.external_attr = (stat.S_IFREG | 0o400) << 16
        with zipfile.ZipFile(archive, "x", compression=zipfile.ZIP_STORED) as zipped:
            zipped.writestr(entry, source.read_bytes())
        os.chmod(archive, 0o400)
        source_hash = producer._digest(source, producer.MAX_STORE)["sha256"]
        archive_hash = producer._digest(archive, producer.MAX_STORE + 12288)["sha256"]
        cls.fixtures[scenario] = (source, archive, source_hash, archive_hash)
        return cls.fixtures[scenario]

    def run_case(self, scenario, *, wall_seconds=30.0, pin_override=False, expect_input_verification=True):
        source, archive, source_hash, archive_hash = self.fixture(scenario)
        type(self).sequence += 1
        work = self.work / ("reader-%02d-" % self.sequence + scenario)
        result = producer.produce_fixture(source, archive, source_hash,
                                          "0" * 64 if pin_override else archive_hash,
                                          self.driver, self.java_home, work, wall_seconds=wall_seconds)
        type(self).observations.append({"scenario": scenario, "test": self.id(), "work": work.name,
                                       "status": result["status"], "reason": result.get("reason"),
                                       "reader_reason": result.get("reader", {}).get("reason")})
        self.assertFalse(result["epoch_verified"])
        self.assertFalse(result["migration_verified"])
        self.assertFalse(result["os_isolation_guarantee"])
        self.assertEqual(result["total_coverage"], "UNVERIFIED")
        self.assertEqual(result["operational_acceptance"], "REFUSED_UNQUALIFIED_ISOLATION")
        self.assertEqual(producer._digest(source, producer.MAX_STORE)["sha256"], source_hash)
        self.assertEqual(producer._digest(archive, producer.MAX_STORE + 12288)["sha256"], archive_hash)
        if not pin_override and expect_input_verification:
            self.assertTrue(result["input_bytes_unchanged"])
        return result, work

    def assert_refused(self, scenario, reason=None):
        result, work = self.run_case(scenario)
        self.assertEqual(result["status"], "FIXTURE_PRODUCER_REFUSED", scenario)
        self.assertNotIn("snapshot_denominator", result)
        self.assertFalse((work / "child/projection.json").exists())
        self.assertTrue(result["reader_process"]["process_terminated"])
        if reason:
            self.assertEqual(result["reader"]["reason"], reason, scenario)
        return result

    def test_actual_nonempty_union_shared_pointer_and_integer_precision(self):
        result, work = self.run_case("nonempty")
        self.assertEqual(result["status"], "FIXTURE_PRODUCER_PASS")
        raw = (work / "child/projection.json").read_bytes()
        persisted = validate_projection(raw, hashlib.sha256(raw).hexdigest())
        mapped, unmapped, shared = persisted
        self.assertEqual(set(mapped), {1, 2, 3, 2147483647})
        self.assertEqual(unmapped, {4})
        self.assertEqual(shared, {1, 2, 4})
        doc = json.loads(raw)
        self.assertIn(["2147483647", "2147483647"], doc["parents"])
        self.assertTrue(all(isinstance(value, str) for row in doc["parents"] for value in row))
        self.assertEqual(result["snapshot_denominator"], {
            "persisted_mapped": 4, "persisted_unmapped_parents": 1, "persisted_id_union": 5,
            "persisted_shared_pointer_parents": 3, "persisted_shared_pointer_unmapped": 1})
        # Only a separately synthetic runtime model is compared; producer output never claims epoch alignment.
        counts = census({"version": "6.3.0.4", "registered": ["1", "4", "99"], "loaded": ["1"]}, persisted)
        self.assertEqual(counts["persisted_id_union"], 5)
        self.assertEqual(counts["persisted_unmapped_registered"], 1)
        self.assertEqual(counts["registered_not_persisted"], 1)

    def test_missing_mapped_and_unmapped_relationships_refuse(self):
        for scenario in ("missing_parent", "missing_data", "missing_unmapped_data"):
            with self.subTest(scenario=scenario):
                self.assert_refused(scenario, "MISSING_PARENT_OR_DATA_ROW")

    def test_duplicate_mapping_refuses(self):
        self.assert_refused("duplicate_mapping", "DUPLICATE_MAPPING")

    def test_nonpositive_id_and_invalid_provider_refuse(self):
        self.assert_refused("invalid_id", "INVALID_ID")
        self.assert_refused("invalid_provider", "INVALID_KEY")

    def test_wrong_or_missing_schema_version_refuses_without_observed_21(self):
        for scenario in ("wrong_version", "missing_version"):
            with self.subTest(scenario=scenario):
                result = self.assert_refused(scenario)
                self.assertNotIn("schema_version", result["reader"])

    def test_exact_catalog_column_primary_and_index_shape(self):
        for scenario in ("unknown_column", "unknown_table", "wrong_primary_key", "missing_index", "extra_constraint"):
            with self.subTest(scenario=scenario):
                self.assert_refused(scenario)

    def test_bigint_schema_and_above_double_precision_id_are_refused(self):
        self.assert_refused("bigint_precision", "COLUMN_PROFILE")

    def test_actual_parent_row_bound(self):
        self.assert_refused("parent_bound", "PARENT_ROW_BOUND")

    def test_actual_mapped_row_bound(self):
        self.assert_refused("mapped_bound", "MAPPED_ROW_BOUND")

    def test_actual_output_byte_bound(self):
        self.assert_refused("output_bound", "OUTPUT_BOUND")

    def test_actual_reader_watchdog_terminates_child_and_preserves_snapshot(self):
        result, work = self.run_case("nonempty", wall_seconds=0.001)
        self.assertEqual(result["status"], "FIXTURE_PRODUCER_REFUSED")
        self.assertEqual(result["reason"], "PROCESS_TIMEOUT")
        self.assertTrue(result["reader_process"]["process_terminated"])
        self.assertNotEqual(result["reader_process"]["exit_code"], 0)
        self.assertFalse((work / "child/projection.json").exists())

    def test_wrong_snapshot_pin_refuses_before_compile_or_jdbc(self):
        result, _ = self.run_case("nonempty", pin_override=True)
        self.assertEqual(result["status"], "FIXTURE_PRODUCER_REFUSED")
        self.assertNotIn("compile", result)
        self.assertNotIn("reader_process", result)

    def test_late_snapshot_refusal_discards_denominator_after_actual_reader_success(self):
        verify = producer.verify_snapshot
        calls = 0

        def refuse_post_run(*args):
            nonlocal calls
            calls += 1
            if calls == 3:
                raise ValueError("simulated unavailable final identity confirmation")
            return verify(*args)

        with patch.object(producer, "verify_snapshot", side_effect=refuse_post_run):
            result, _ = self.run_case("nonempty", expect_input_verification=False)
        self.assertEqual(result["reader"]["status"], "FIXTURE_PRODUCER_PASS")
        self.assertEqual(result["status"], "FIXTURE_PRODUCER_REFUSED")
        self.assertEqual(result["reason"], "POST_RUN_IDENTITY_REFUSED")
        self.assertNotIn("snapshot_denominator", result)
        self.assertNotIn("projection", result)
        self.assertNotIn("independent_projection_validation", result)


if __name__ == "__main__":
    unittest.main()
