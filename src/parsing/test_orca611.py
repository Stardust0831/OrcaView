"""Cross-check both ORCA readers against locally generated 6.1.1 results."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from parsing import parse_file
from parsing.orca_out import _parse_large


DATA = Path(__file__).resolve().parents[2] / "tests" / "data" / "orca611"


def _read(path):
    return parse_file(path, use_cache=False, write_json=False)


class ORCA611Tests(unittest.TestCase):
    def test_last_job_has_its_own_electronic_state(self):
        source = (DATA / "water_pair.out").read_bytes()
        start = source.index(b"|  9>")
        source = source[:start] + source[start:].replace(b"xyz 0 1", b"xyz 1 2")
        start = source.index(b"JOB NUMBER  2")
        source = source[:start] + source[start:].replace(
            b"Charge          ....    0", b"Charge          ....    1").replace(
            b"Mult            ....    1", b"Mult            ....    2")
        with TemporaryDirectory() as td:
            p = Path(td, "pair.out")
            p.write_bytes(source)
            for read in (_read, _parse_large):
                d = read(p)
                self.assertEqual((d["charge"], d["multiplicity"], d["route"]), (1, 2, "HF def2-SVP"))
                self.assertEqual(d["jobs"][0]["charge"], 0)
                self.assertIn("$new_job", d["input_echo"])
                self.assertEqual(d["final_energy"], d["jobs"][-1]["final_energy"])

    def results(self, name):
        for reader in (_read, _parse_large):
            result = reader(DATA / (name + ".out"))
            self.assertTrue(result["terminated_normally"])
            self.assertEqual(result["orca_version"], "6.1.1")
            yield result

    def test_nevpt2(self):
        for d in self.results("h2_nevpt2"):
            self.assertEqual(d["task"], "nevpt2")
            roots = d["nevpt2"]["roots"]
            self.assertEqual(len(roots), 2)
            self.assertAlmostEqual(roots[0]["energy_eh"], -1.15147882084744)
            self.assertAlmostEqual(roots[1]["energy_eh"], -0.66670380094548)

    def test_soc_and_single_phosphorescence_sublevel(self):
        for d in self.results("so2_soc"):
            self.assertEqual(len(d["uvvis_soc"]), 20)
            self.assertAlmostEqual(d["uvvis_soc"][0]["energy_ev"], 2.891394)
            self.assertIsNone(d["phosphorescence"])
        for d in self.results("so2_phosp"):
            self.assertEqual(d["task"], "phosphorescence")
            self.assertEqual(d["phosphorescence"]["rates_s"], [18.26715])
            self.assertIsNone(d["phosphorescence"]["average_rate_s"])

    def test_explicit_first_marker(self):
        for d in self.results("water_pair"):
            self.assertEqual([i["job"] for i in d["jobs"]], [1, 2])
            self.assertAlmostEqual(d["jobs"][0]["final_energy"], -74.963358634082)
            self.assertAlmostEqual(d["jobs"][1]["final_energy"], -75.960838760885)

    def test_trajectory(self):
        for d in self.results("water_md"):
            self.assertEqual(d["task"], "md")
            self.assertEqual(len(d["md_steps"]), 6)
            self.assertEqual(d["md_steps"][-1]["time_fs"], 2.5)

    def test_partial_live_read(self):
        with TemporaryDirectory() as td:
            file = Path(td, "active.out")
            source = (DATA / "water_pair.out").read_bytes()
            file.write_bytes(source[:source.rindex(b"FINAL SINGLE POINT ENERGY") + 10])
            for read in (_read, _parse_large):
                result = read(file)
                self.assertFalse(result["terminated_normally"])
                self.assertEqual(len(result["jobs"]), 2)
                self.assertIsNone(result["jobs"][-1]["final_energy"])
            file.write_bytes(source)
            self.assertTrue(_read(file)["terminated_normally"])
