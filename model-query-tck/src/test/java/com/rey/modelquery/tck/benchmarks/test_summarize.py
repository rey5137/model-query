import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import summarize

RELEASE_ROUTES = (
    "full_a_jdbcParentAndLines", "full_b_parentOnlyNoPlan", "full_c_parentPlanNoChild",
    "full_d_planWithLines", "full_e_handComposedFlat", "full_f_jdbcLibraryShape",
    "page_a_jdbcParentAndLines", "page_b_parentOnlyNoPlan", "page_d_planWithLines",
    "page_e_handComposedFlat", "page_f_jdbcLibraryShape",
)
INFORMATIONAL = "full_h_jpaProjectionTwoQueries"


def record(route):
    return {
        "benchmark": f"benchmarks.FetchPlanBenchmark.{route}",
        "jvmArgs": ["-Dbenchmarks.hibernate.version=7.4.11.Final"],
        "mode": "avgt",
        "threads": 1,
        "forks": 2,
        "warmupIterations": 3,
        "warmupTime": "5 s",
        "warmupBatchSize": 1,
        "measurementIterations": 2,
        "measurementTime": "5 s",
        "measurementBatchSize": 1,
        "primaryMetric": {"scoreUnit": "ms/op", "rawData": [[10, 11], [12, 13]]},
        "secondaryMetrics": {"gc.alloc.rate.norm": {"scoreUnit": "B/op", "rawData": [[100, 101], [102, 103]]}},
    }


class SummarizeTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.baseline = Path(scratch.name) / "performance-7.4.11.Final-final-fix-7.4.json"
        self.current = Path(scratch.name) / "current.json"
        self.informational = Path(scratch.name) / "informational.json"
        self.release = [record(route) for route in RELEASE_ROUTES]
        self.write_release_baseline(self.release)
        self.current.write_text(json.dumps(self.release))

    def write_release_baseline(self, rows):
        self.baseline.write_text(json.dumps([dict(row, jvmArgs=[]) for row in rows]))

    def compare_reports(self, *args):
        return subprocess.run(
            [sys.executable, "-B", summarize.__file__, str(self.baseline), str(self.current), *args],
            capture_output=True, text=True, timeout=10,
        )

    def test_compares_both_metrics_at_one_sided_999_bounds(self):
        baseline = {"full_read": ((), ([10, 11, 12], [100, 101, 102]))}
        table, passed = summarize.compare(baseline, baseline)
        self.assertTrue(passed)
        self.assertIn("| full_read | time (ms/op) | 11 | 11 | 1.000000× | [-5.85688, 5.85688] | yes |", table)
        self.assertIn("| full_read | allocation (B/op) | 101 | 101 |", table)

    def test_allocation_passes_within_two_percent_even_when_its_bound_excludes_zero(self):
        baseline = {"page_read": ((), ([10, 11, 12], [100, 100]))}
        current = {"page_read": ((), ([10, 11, 12], [101.5, 101.5]))}
        table, passed = summarize.compare(baseline, current)
        self.assertTrue(passed)
        self.assertIn("| page_read | allocation (B/op) | 100 | 101.5 | 1.015000× | [1.5, 1.5] | yes |", table)

    def test_allocation_fails_beyond_two_percent(self):
        baseline = {"page_read": ((), ([10, 11, 12], [100, 100]))}
        current = {"page_read": ((), ([10, 11, 12], [103, 103]))}
        _, passed = summarize.compare(baseline, current)
        self.assertFalse(passed)

    def test_fails_if_either_bound_excludes_zero(self):
        baseline = {"page_read": ((), ([10, 10], [100, 100]))}
        current = {"page_read": ((), ([20, 20], [90, 90]))}
        table, passed = summarize.compare(baseline, current)
        self.assertFalse(passed)
        self.assertIn("[10, 10] | no |", table)
        self.assertIn("[-10, -10] | no |", table)

    def test_rejects_a_partial_release_baseline(self):
        self.write_release_baseline(self.release[:1])
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("missing release routes", result.stderr)
        self.assertIn(RELEASE_ROUTES[-1], result.stderr)

    def test_missing_current_routes_fail(self):
        self.current.write_text(json.dumps(self.release[:-1]))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("missing release routes", result.stderr)

    def test_rejects_unknown_current_routes(self):
        self.current.write_text(json.dumps(self.release + [record("full_x_unclassified")]))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("unexpected or repeated benchmark", result.stderr)

    def test_informational_route_with_missing_allocation_cannot_fail_the_gate(self):
        info = dict(record(INFORMATIONAL), secondaryMetrics={})
        self.current.write_text(json.dumps(self.release + [info]))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 0, result.stderr)

        self.informational.write_text(json.dumps([info]))
        result = self.compare_reports("--informational", str(self.informational))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"| {INFORMATIONAL} | 11.5 | unavailable |", result.stdout)
        self.assertIn("| page_g_jpaEntitiesJoinFetch | missing | missing |", result.stdout)

    def test_unreadable_informational_report_does_not_fail_the_gate(self):
        result = self.compare_reports("--informational", str(self.informational))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Informational report unavailable", result.stdout)

    def test_requires_the_target_hibernate_version_in_current_samples(self):
        for jvm_args in ([], ["-Dbenchmarks.hibernate.version=6.6.58.Final"]):
            with self.subTest(jvm_args=jvm_args):
                current = [dict(row, jvmArgs=jvm_args) for row in self.release]
                self.current.write_text(json.dumps(current))
                result = self.compare_reports()
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn("expected Hibernate 7.4.11.Final", result.stderr)

    def test_only_the_archived_release_baseline_can_omit_the_hibernate_version(self):
        renamed = self.baseline.with_name("baseline.json")
        self.baseline.rename(renamed)
        self.baseline = renamed
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("expected Hibernate 7.4.11.Final, found no recorded version", result.stderr)

    def test_requires_matching_jmh_batch_sizes(self):
        for key in ("warmupBatchSize", "measurementBatchSize"):
            with self.subTest(key=key):
                current = [dict(row, **{key: 100}) for row in self.release]
                self.current.write_text(json.dumps(current))
                result = self.compare_reports()
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn("different JMH settings", result.stderr)

    def test_compares_all_release_routes(self):
        result = self.compare_reports()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.count("| yes |"), 22)

    def test_requires_raw_samples_for_every_fork_and_iteration(self):
        self.release[0]["primaryMetric"]["rawData"].pop()
        self.current.write_text(json.dumps(self.release))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("incomplete or unexpected ms/op samples", result.stderr)


if __name__ == "__main__":
    unittest.main()
