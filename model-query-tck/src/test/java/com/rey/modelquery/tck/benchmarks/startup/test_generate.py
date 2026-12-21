import unittest
from pathlib import Path

from generate import generate


class GeneratorTest(unittest.TestCase):
    def test_ac_qa_12_fixed_unit_and_repeated_workload(self):
        largest = generate(500)
        self.assertEqual(Path(__file__).with_name("StartupModels.java").read_text(encoding="utf-8"), largest)
        for n in (10, 100, 500):
            source = generate(n)
            self.assertEqual(source.split("static List<ModelQuery")[0], largest.split("static List<ModelQuery")[0])
            self.assertEqual(source.count("@Entity("), 20)
            self.assertEqual(source.count("record SaleView"), n)
            for i in range(n):
                self.assertEqual(source.count(f"case {i} -> QSaleView{i}.query()"), 1)
            for fragment, frequency in (
                (".STORE_JOIN", 2), (".REGION_JOIN", 1), (".child(", 2), (".customize(", 1),
                ("Enricher.of(", 1), (".where(", 2), (".orderBy(", 10),
            ):
                self.assertEqual(source.count(fragment), frequency * n // 10, fragment)

    def test_ac_qa_12_unsupported_size(self):
        with self.assertRaises(ValueError):
            generate(20)
