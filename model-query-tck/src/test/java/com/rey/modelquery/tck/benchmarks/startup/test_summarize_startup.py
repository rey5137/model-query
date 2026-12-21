import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from summarize_startup import SIZES, classes, point, report, summary


def fork(t, w):
    return dict(t_ns=t * 1000000, w_ns=w * 1000000, executor_ns=1000)


def fixture(end=510, count=20):
    return {n: [fork(t, t - 1)] * count for n, t in zip(SIZES, (20, 110, end))}


class StartupTest(unittest.TestCase):
    def test_ac_qa_12_paired_negative_premium_and_dispersion(self):
        rows = [fork(10, 50), fork(100, 120), fork(110, 10)]
        data = point(rows, 10)
        self.assertEqual(data["p_ms"], -2)
        self.assertEqual(data["t_mad_ms"], 10)
        self.assertEqual(data["w_mad_ms"], 40)
        self.assertEqual(data["forks"], rows)

    def test_ac_qa_12_claims(self):
        groups = fixture()
        groups[10] = [fork(20, 1)] * 20
        groups[100] = [fork(110, 1)] * 20
        data = summary(groups, "7.4", draws=100)
        self.assertEqual((data["s1_ms"], data["s2_ms"], data["ratio"]), (1, 1, 1))
        self.assertEqual(data["t500_over_t100"], 510 / 110)
        self.assertEqual(data["ci95"], [1, 1])
        self.assertEqual((data["claim1"], data["claim2"]), ("pass", "pass"))
        groups = fixture(910)
        groups[10] = [fork(21, 1)] * 20
        self.assertEqual(summary(groups, "7.4", draws=100)["claim2"], "pass")
        groups[10] = [fork(22, 1)] * 20
        data = summary(groups, "7.4", draws=100)
        self.assertEqual(data["claim1"], "miss")
        self.assertEqual(data["claim2"], "miss at [10]")

    def test_ac_qa_12_boundary_and_repeat(self):
        groups = fixture(710, 40)
        self.assertIn("rerun once with 40 forks", summary(groups, "7.4", draws=100)["claim1"])
        self.assertIn("miss", summary(groups, "7.4", draws=100, rerun=True)["claim1"])
        with self.assertRaises(ValueError):
            summary(fixture(710), "7.4", draws=100, rerun=True)
        groups = fixture()
        groups[100] = groups[10]
        result = summary(groups, "7.4", draws=100)
        self.assertIsNone(result["ci95"])
        self.assertEqual(result["undefined_draws"], 100)
        self.assertEqual(result["claim1"], "inconclusive (undefined s1)")

    def test_ac_qa_12_undefined_threshold(self):
        from unittest.mock import patch

        for invalid in (1, 2):
            samples = []
            for i in range(40):
                samples.extend([[fork(t, 1)] for t in (20, 10 if i < invalid else 110, 510)])
            with patch("random.Random.choices", side_effect=samples):
                result = summary(fixture(), "7.4", draws=40)
            self.assertEqual(result["undefined_draws"], invalid)
            self.assertEqual(result["ci95"], [1, 1] if invalid == 1 else None)
            self.assertEqual(result["claim1"], "pass" if invalid == 1 else "inconclusive (undefined s1)")

    def test_ac_qa_12_paired_single_point(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            folder = root / "paired" / "7.4" / "h2" / "500"
            folder.mkdir(parents=True)
            (folder / "fork-1.json").write_text(json.dumps(fork(100, 50)))
            data = report(root, "paired", sizes=(500,))["results"]["7.4/h2"]
            self.assertEqual(set(data), {"points"})
            self.assertEqual(data["points"][500]["p_ms"], 0.1)

    def test_ac_qa_12_no_claim(self):
        for line, mode, count in [("6.6", "paired", 20), ("7.4", "second", 20), ("7.4", "paired", 2)]:
            data = summary(fixture(count=count), line, mode, draws=100)
            self.assertEqual(data["claim1"], "informational")
            self.assertEqual(data["claim2"], "informational")

    def test_ac_qa_12_report_and_missing_data(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(ValueError):
                report(root, "paired")
            for n in SIZES:
                folder = root / "paired" / "7.4" / "pg" / str(n)
                folder.mkdir(parents=True)
                (folder / "fork-1.json").write_text(json.dumps(fork(n, n + 1)))
            data = report(root, "paired")["results"]["7.4/pg"]
            self.assertEqual(data["points"][10]["forks"], [fork(10, 11)])
            with self.assertRaises(ValueError):
                point([], 10)

    def test_ac_qa_12_interpolated_upper_bound(self):
        from unittest.mock import patch

        # With s1 = 1, the last point yields 9,750 ratios of 1.4 and 250 of 5.4.
        samples = ([fork(t, 1)] * 23 for i in range(10000) for t in (20, 110, 670 if i < 9750 else 2270))
        with patch("random.Random.choices", side_effect=samples):
            data = summary(fixture(end=670, count=23), "7.4")
        self.assertIn("inconclusive", data["claim1"])
        self.assertEqual(data["ci95"], [1.4, 1.5])

    def test_ac_qa_12_exact_boundary_in_nanoseconds(self):
        groups = fixture()
        for n, t in zip(SIZES, (185000000, 368000003, 1588000023)):
            groups[n][0]["t_ns"] = t
        data = summary(groups, "7.4")
        self.assertEqual(data["ci95"], [1.5, 1.5])
        self.assertIn("inconclusive", data["claim1"])

    def test_ac_qa_12_size_order_and_invalid_sets(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for n, rows in fixture(710, 40).items():
                folder = root / "paired" / "7.4" / "h2" / str(n)
                folder.mkdir(parents=True)
                for i, row in enumerate(rows):
                    (folder / f"fork-{i}.json").write_text(json.dumps(row))
            data = report(root, "paired", True, (500, 100, 10))["results"]["7.4/h2"]
            self.assertEqual(data["ratio"], 1.5)
            self.assertEqual(data["claim1"], "miss (still inconclusive)")
            for sizes in ((), (10, 10), (20,)):
                with self.assertRaisesRegex(ValueError, "Invalid startup sizes"):
                    report(root, "paired", sizes=sizes)
            with self.assertRaisesRegex(ValueError, "all three sizes"):
                report(root, "paired", True, (10,))

    def test_ac_qa_12_cold_setup_at_every_size(self):
        prefix = "Initializing 'com/rey/modelquery/"
        startup = prefix + "tck/benchmarks/startup/"
        marker = startup + "StartupBenchmark$FirstAccess'\n"
        end = startup + "StartupWorkload$WarmAccess'\n"
        executor = prefix + "jpa/DefaultModelQueryExecutor'\n"
        vendor = prefix + "jpa/vendor/VendorResolver'\n"
        for n in SIZES:
            names = ["QLine", "QArea", "QBranch", "QLocatedBranch"] + [f"QSaleView{i}" for i in range(n)]
            log = "".join(startup + name + "'\n" for name in names)
            valid = marker + executor + vendor + log + end
            self.assertEqual(classes(valid, n)["top_level"], n + 4)
            for boundary in (marker, end):
                with self.assertRaisesRegex(ValueError, "boundary"):
                    classes(valid.replace(boundary, ""), n)
            for event in (executor, vendor):
                for suffix in ("", event):
                    with self.assertRaisesRegex(ValueError, "Missing .*initialisation"):
                        classes(valid.replace(event, "") + suffix, n)
            q = startup + "QLine'\n"
            for early, late in ((q, ""), ("", q)):
                with self.assertRaisesRegex(ValueError, "outside"):
                    classes(early + valid.replace(q, "") + late, n)
            with self.assertRaisesRegex(ValueError, "Unexpected Q"):
                classes(valid.replace(q, ""), n)
            for name in ("jpa/DefaultModelQueryExecutor", "jpa/ModelQueryExecutor", "jpa/EngineSwitches",
                         "jpa/ModelQueryConfig", "jpa/vendor/VendorResolver", "jpa/vendor/BuiltInProfile",
                         "jpa/vendor/ResolvedVendor", "hibernate/HibernateProviderSupport", "core/RenderOptions"):
                event = prefix + name + "'\n"
                with self.subTest(n=n, name=name):
                    self.assertEqual(classes(marker + event + executor + vendor + log + end, n)["root"], n)
                    with self.assertRaisesRegex(ValueError, "during setup"):
                        classes(event + valid, n)

    def test_ac_qa_12_rejects_invalid_script_reruns(self):
        script = Path(__file__).with_name("run-startup.sh")
        with tempfile.TemporaryDirectory() as tmp:
            for line, sizes, forks in (("6.6", "10,100,500", "40"), ("7.4", "10", "40"),
                                       ("7.4", "10,100,500", "20")):
                result = subprocess.run(["bash", script, "--rerun", tmp, line, "h2", sizes, forks],
                                        cwd=tmp, capture_output=True, text=True, timeout=5)
                self.assertEqual(result.returncode, 2)
                self.assertIn("Hibernate 7.4, all three sizes and 40 forks", result.stderr)

    def test_ac_qa_12_workflow_reruns_only_selected_databases(self):
        root = next(parent for parent in Path(__file__).resolve().parents if (parent / ".github").is_dir())
        workflow = (root / ".github/workflows/benchmarks.yml").read_text()
        start = workflow.index('          rerun="')
        loop = workflow[start:workflow.index("          done", start) + len("          done")]
        stub = 'bash() { echo "${!#} ${2#*/}"; }'
        for choice, selected in (("none", ()), ("h2", ("h2",)), ("pg", ("pg",)), ("both", ("h2", "pg"))):
            script = stub + "\n" + loop.replace("${{ inputs.startup_rerun }}", choice)
            output = subprocess.check_output(["bash", "-ec", script], env={"OUT": "/out"}, text=True)
            expected = [db + (" --rerun" if db in selected else " out/startup/" + db) for db in ("h2", "pg")]
            self.assertEqual(output.splitlines(), expected)

    def test_ac_qa_12_script_forwards_rerun_to_paired_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ("run-startup.sh", "summarize_startup.py", "generate.py",
                         "StartupModels.java", "test_generate.py"):
                shutil.copy(Path(__file__).with_name(name), root)
            # Replay completed forks through the script without launching Maven or rediscovering this test.
            wrapper = root / "mvnw"
            wrapper.write_text('#!/bin/bash\n[[ "$*" != *StartupRunner* || "$*" == *-Dstartup.forks=40* ]]\n')
            wrapper.chmod(0o700)
            prefix = "Initializing 'com/rey/modelquery/"
            startup = "tck/benchmarks/startup/"
            for n, rows in fixture(710, 40).items():
                folder = root / "paired" / "7.4" / "h2" / str(n)
                folder.mkdir(parents=True)
                for i, row in enumerate(rows):
                    (folder / f"fork-{i}.json").write_text(json.dumps(row))
                folder = root / "classes" / "7.4" / "h2" / str(n)
                folder.mkdir(parents=True)
                events = [startup + "StartupBenchmark$FirstAccess", "jpa/DefaultModelQueryExecutor",
                          "jpa/vendor/VendorResolver"]
                events.extend(startup + name for name in ("QLine", "QArea", "QBranch", "QLocatedBranch"))
                events.extend(startup + f"QSaleView{i}" for i in range(n))
                events.append(startup + "StartupWorkload$WarmAccess")
                (folder / "init.log").write_text("".join(prefix + event + "'\n" for event in events))
            subprocess.run(["bash", "run-startup.sh", "--rerun", tmp, "7.4", "h2"], cwd=tmp,
                           check=True, capture_output=True, timeout=15)
            data = json.loads((root / "paired.json").read_text())["results"]["7.4/h2"]
            self.assertEqual(data["claim1"], "miss (still inconclusive)")
