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
        "jvmArgs": [summarize.HIBERNATE_ARG + summarize.HIBERNATE_VERSION, summarize.REFERENCE_ARG],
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
        self.baseline = Path(scratch.name) / "reference.json"
        self.current = Path(scratch.name) / "current.json"
        self.informational = Path(scratch.name) / "informational.json"
        self.release = [record(route) for route in RELEASE_ROUTES]
        self.write_release_baseline(self.release)
        self.current.write_text(json.dumps(self.release))

    def write_release_baseline(self, rows, time_samples=((40, 41), (42, 43)),
                               preflight_route=summarize.DEFAULT_TIME_ROUTE):
        arguments = [summarize.REFERENCE_ARG + "CHILD_KEY_WITHOUT_JOIN"]
        if preflight_route is not None:
            arguments.append(summarize.PREFLIGHT_ROUTE_ARG + preflight_route)
        self.baseline.write_text(json.dumps([
            dict(row, jvmArgs=[row["jvmArgs"][0], *arguments],
                 primaryMetric={"scoreUnit": "ms/op", "rawData": time_samples})
            for row in rows
        ]))

    def compare_reports(self, *args):
        return subprocess.run(
            [sys.executable, "-B", summarize.__file__, str(self.baseline), str(self.current), *args],
            capture_output=True, text=True, timeout=10,
        )

    def test_noisy_time_difference_is_inconclusive_at_one_sided_999_confidence(self):
        baseline = {"full_read": ((), ([10, 11, 12], [100, 101, 102]))}
        current = {"full_read": ((), ([9, 10, 11], [100, 101, 102]))}
        table, passed = summarize.compare(baseline, current, "full_read", 1.0)
        self.assertFalse(passed)
        self.assertIn("| [-4.85688, 6.85688] | inconclusive (rerun) |", table)

    def test_lower_bound_must_support_the_declared_speedup(self):
        baseline = {"page_read": ((), ([19.9, 20, 20.1], [100, 100]))}
        current = {"page_read": ((), ([9.9, 10, 10.1], [100, 100]))}
        _, passed = summarize.compare(baseline, current, "page_read", 1.5)
        self.assertTrue(passed)
        table, passed = summarize.compare(baseline, current, "page_read", 2.0)
        self.assertFalse(passed)
        self.assertIn("inconclusive (rerun)", table)
        table, passed = summarize.compare(baseline, current, "page_read", 3.0)
        self.assertFalse(passed)
        self.assertIn("fail (claim falls outside the bound)", table)

    def test_allocation_allows_reductions_and_at_most_two_percent_more(self):
        baseline = {"page_read": ((), ([20, 20], [100, 100]))}
        for alloc, expected in ((70, True), (101.5, True), (102, True), (102.5, False)):
            with self.subTest(alloc=alloc):
                current = {"page_read": ((), ([10, 10], [alloc, alloc]))}
                table, passed = summarize.compare(baseline, current, "page_read", 1.0)
                self.assertEqual(passed, expected)
                self.assertEqual("more than 2% above reference" not in table, expected)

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

    def test_informational_report_alone_lists_the_correlated_route(self):
        self.informational.write_text(json.dumps([record("page_p_salesWithPromotions")]))
        result = subprocess.run(
            [sys.executable, "-B", summarize.__file__, "--informational", str(self.informational)],
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("| page_p_salesWithPromotions | 11.5 | 101.5 |", result.stdout)
        self.assertIn("| page_g_jpaEntitiesJoinFetch | missing | missing |", result.stdout)

    def test_one_report_without_informational_is_a_usage_error(self):
        result = subprocess.run([sys.executable, "-B", summarize.__file__, str(self.baseline)],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 2, result.stdout)
        self.assertIn("--informational alone", result.stderr)

    def test_correlated_route_in_a_release_report_is_ignored(self):
        self.current.write_text(json.dumps(self.release + [record("page_p_salesWithPromotions")]))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 0, result.stderr)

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

    def test_both_sides_must_record_the_expected_switch_configuration(self):
        self.baseline.write_text(self.current.read_text())
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("expected recorded reference switches", result.stderr)
        self.write_release_baseline(self.release)
        self.current.write_text(self.baseline.read_text())
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("expected recorded optimised switches", result.stderr)

    def test_accepts_a_hibernate_version_override_for_both_sides(self):
        hibernate = "7.4.12.Final"
        rows = [dict(row, jvmArgs=[summarize.HIBERNATE_ARG + hibernate, summarize.REFERENCE_ARG])
                for row in self.release]
        self.write_release_baseline(rows)
        self.current.write_text(json.dumps(rows))
        result = self.compare_reports("--hibernate", hibernate)
        self.assertEqual(result.returncode, 0, result.stderr)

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
        self.assertEqual(result.stdout.count("| pass |"), 12)
        self.assertEqual(result.stdout.count("| info only |"), 10)

    def test_cli_fails_when_the_claim_is_inconclusive(self):
        self.write_release_baseline(self.release, time_samples=((10, 11), (12, 13)))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("inconclusive (rerun)", result.stdout)

    def test_cli_applies_the_time_claim_to_the_selected_route(self):
        route = "page_d_planWithLines"
        for row in self.release:
            if row["benchmark"].endswith("." + route):
                row["primaryMetric"]["rawData"] = [[40, 41], [42, 43]]
        self.current.write_text(json.dumps(self.release))
        self.assertEqual(self.compare_reports().returncode, 0)
        self.write_release_baseline(self.release, preflight_route=route)
        result = self.compare_reports("--time-route", route)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn(f"Time claim for `{route}`", result.stdout)
        self.assertIn("inconclusive (rerun)", result.stdout)

    def test_ac_qa_09_rejects_a_time_route_different_from_the_preflight_route(self):
        route = "page_b_parentOnlyNoPlan"
        result = self.compare_reports("--time-route", route)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn(f"expected preflight route {route}, found {summarize.DEFAULT_TIME_ROUTE}", result.stderr)

    def test_ac_qa_09_rejects_a_reference_report_without_a_preflight_route(self):
        self.write_release_baseline(self.release, preflight_route=None)
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("found no recorded route", result.stderr)

    def test_ac_qa_09_rejects_conflicting_preflight_routes_in_the_reference_report(self):
        rows = json.loads(self.baseline.read_text())
        rows[-1]["jvmArgs"].append(summarize.PREFLIGHT_ROUTE_ARG + "page_d_planWithLines")
        self.baseline.write_text(json.dumps(rows))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn(f"found {summarize.DEFAULT_TIME_ROUTE}, page_d_planWithLines", result.stderr)

    def test_requires_raw_samples_for_every_fork_and_iteration(self):
        self.release[0]["primaryMetric"]["rawData"].pop()
        self.current.write_text(json.dumps(self.release))
        result = self.compare_reports()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("incomplete or unexpected ms/op samples", result.stderr)

    def test_key_join_route_requires_the_matching_proof_legs(self):
        route = "key_join_page"
        reference = record("page")
        reference["benchmark"] = "benchmarks.KeyJoinBenchmark.page"
        reference["params"] = {"form": "GUARDED"}
        self.write_release_baseline([reference], preflight_route=route)
        baseline = json.loads(self.baseline.read_text())
        baseline[0]["jvmArgs"][1] = summarize.REFERENCE_ARG + "KEY_JOIN_PROOF"
        fixture = dict(zip(summarize.KEY_JOIN_FIXTURE_ARGS, ("postgresql", "17.7", "50", "false")))
        fixture_arguments = [arg + value for arg, value in fixture.items()]
        baseline[0]["jvmArgs"].extend(fixture_arguments)
        self.baseline.write_text(json.dumps(baseline))

        candidate = dict(reference, params={"form": "PROVED"}, jvmArgs=[
            *reference["jvmArgs"], summarize.PREFLIGHT_ROUTE_ARG + route, *fixture_arguments,
        ])
        self.current.write_text(json.dumps([candidate]))
        result = self.compare_reports("--time-route", route)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"Time claim for `{route}`", result.stdout)

        self.current.write_text(json.dumps([dict(candidate, params={"form": "GUARDED"})]))
        result = self.compare_reports("--time-route", route)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("expected key-join form PROVED", result.stderr)

        for arg, different in zip(fixture, ("mysql", "17.8", "500", "true")):
            with self.subTest(setting=arg):
                args = [arg + different if value.startswith(arg) else value for value in candidate["jvmArgs"]]
                self.current.write_text(json.dumps([dict(candidate, jvmArgs=args)]))
                result = self.compare_reports("--time-route", route)
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn("runs used different key-join fixtures", result.stderr)

        self.current.write_text(json.dumps([dict(candidate, jvmArgs=candidate["jvmArgs"][:-1])]))
        result = self.compare_reports("--time-route", route)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("expected one key-join fixture setting -Dbenchmarks.keyjoin.anchorIndex=", result.stderr)


if __name__ == "__main__":
    unittest.main()
