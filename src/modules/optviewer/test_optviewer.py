# -*- coding: utf-8 -*-
"""optviewer 自带测试（移植自独立工具的 tests/test_optviewer.py）。

运行：
    python -m modules.optviewer.test_optviewer
或：
    python modules/optviewer/test_optviewer.py
"""
from __future__ import annotations

import unittest

from .parse import parse_output

ORCA = """
                         Program Version 6.0.1  - RELEASE -
FINAL SINGLE POINT ENERGY     -100.000000000
----------------------|Geometry convergence|-------------------------
Item                value                   Tolerance       Converged
RMS gradient        0.0100                  0.0001          NO
MAX gradient        0.0200                  0.0003          NO
RMS step            0.0300                  0.0020          NO
MAX step            0.0400                  0.0040          NO

FINAL SINGLE POINT ENERGY     -100.010000000
----------------------|Geometry convergence|-------------------------
Item                value                   Tolerance       Converged
Energy change      -0.0100                  0.000005        NO
RMS gradient        0.00001                 0.0001          YES
MAX gradient        0.00002                 0.0003          YES
RMS step            0.00003                 0.0020          YES
MAX step            0.00004                 0.0040          YES
*** THE OPTIMIZATION HAS CONVERGED ***
 0: 0.00 cm**-1
 6: -12.30 cm**-1
****ORCA TERMINATED NORMALLY****
"""

GAUSSIAN = """
 Entering Gaussian System, Link 0=g16
 Gaussian 16: EM64L-G16RevC.01
 SCF Done:  E(RB3LYP) =  -40.1000000000     A.U.
         Item               Value     Threshold  Converged?
 Maximum Force            0.002000     0.000450     NO
 RMS     Force            0.001000     0.000300     NO
 Maximum Displacement     0.004000     0.001800     NO
 RMS     Displacement     0.003000     0.001200     NO
 SCF Done:  E(RB3LYP) =  -40.1010000000     A.U.
         Item               Value     Threshold  Converged?
 Maximum Force            0.000200     0.000450     YES
 RMS     Force            0.000100     0.000300     YES
 Maximum Displacement     0.000400     0.001800     YES
 RMS     Displacement     0.000300     0.001200     YES
 Optimization completed.
 Frequencies --   -20.00  100.00  200.00
 Normal termination of Gaussian 16
"""


IRC = """
                         Program Version 6.1.1  -   RELEASE   -
---------------------------------------------------------------
                       IRC PATH SUMMARY
---------------------------------------------------------------
Step        E(Eh)      dE(kcal/mol)  max(|G|)   RMS(G)
   1      -100.100000     -2.000000    0.010000  0.001000
   2      -100.110000     -1.000000    0.005000  0.000500
   3      -100.120000      0.000000    0.000045  0.000010    <= TS
   4      -100.115000     -0.500000    0.006000  0.000600
   5      -100.105000     -1.500000    0.008000  0.000800
***            THE IRC HAS CONVERGED          ***
****ORCA TERMINATED NORMALLY****
"""


class ParserTests(unittest.TestCase):
    def test_large_curve_windows_keep_energy_and_path_metadata(self):
        from core.optimization import orca_curve_text
        for sample in (ORCA, IRC, ORCA.replace("Geometry convergence","GEOMETRY CONVERGENCE"),
                       ORCA + "\nThe Calculated Surface using the 'Actual Energy'\n0.1 -100.0\n0.2 -101.0\n",
                       ORCA + "\nImage Dist.(Ang.) E(Eh)\n0 0.00 -200.0 1\n1 0.25 -199.0 2\n"):
            for enc in ("utf-8", "utf-16-le", "utf-16-be"):
                text = "Program Version 6.0.1\n" + "z" * 524247 + "\n" + sample
                compact = orca_curve_text(text.encode(enc), enc)
                self.assertEqual(parse_output(compact).to_dict(), parse_output(text).to_dict())
                self.assertLess(len(compact), 100000)

    def test_later_job_excludes_the_first_curve(self):
        from core.optimization import orca_curve_text
        text = ORCA + "\n$$$$ JOB NUMBER 2 $$$$\n" + IRC
        data = parse_output(orca_curve_text(text.encode(), split_jobs=True))
        self.assertEqual(data.kind, "irc")
        self.assertEqual(len(data.steps),5)
        self.assertEqual(data.frequencies,[])

    def test_orca(self):
        result = parse_output(ORCA, "a.out")
        self.assertEqual(result.program, "ORCA")
        self.assertEqual(len(result.steps), 2)
        self.assertAlmostEqual(result.steps[1].values["energy_change"], -0.01)
        self.assertTrue(result.converged)
        self.assertEqual(len(result.frequencies), 2)

    def test_gaussian(self):
        result = parse_output(GAUSSIAN, "a.log")
        self.assertEqual(result.program, "Gaussian")
        self.assertEqual(len(result.steps), 2)
        self.assertAlmostEqual(result.steps[1].values["energy_change"], -0.001)
        self.assertEqual(result.steps[1].values["max_gradient"], 0.0002)
        self.assertTrue(result.converged)
        self.assertEqual(result.version, "16 Rev C.01")

    def test_contract(self):
        d = parse_output(ORCA, "a.out").to_dict()
        self.assertEqual(d["schema_version"], 1)
        self.assertEqual(d["program"], "ORCA")
        self.assertEqual(len(d["steps"]), 2)

    def test_irc_summary(self):
        result = parse_output(IRC, "irc.out")
        self.assertEqual(result.kind, "irc")
        self.assertEqual(len(result.steps), 5)
        self.assertEqual(result.ts_index, 2)
        self.assertAlmostEqual(result.steps[2].energy, -100.12)
        self.assertTrue(result.converged)
        d = result.to_dict()
        self.assertEqual(d["kind"], "irc")
        self.assertEqual(d["ts_index"], 2)

    def test_memory_and_maxcore(self):
        sample = ORCA + (
            "\nNOTE: MaxCore=800 MB was set to SCF\n"
            "Maximum memory used throughout the entire LEANSCF-calculation: 299.6 MB\n"
            "Maximum memory used throughout the entire SCFHESS-calculation: 713.2 MB\n"
        )
        res = parse_output(sample, "mem.out")
        self.assertAlmostEqual(res.maxcore_mb, 800.0)
        self.assertEqual(len(res.memory_modules), 2)
        self.assertEqual(res.memory_modules[0]["module"], "LEANSCF")
        self.assertAlmostEqual(res.memory_modules[1]["mb"], 713.2)
        d = res.to_dict()
        self.assertAlmostEqual(d["maxcore_mb"], 800.0)
        self.assertEqual(len(d["memory_modules"]), 2)

    def test_ts_detection_not_fooled_by_credits_banner(self):
        normal_with_credits = (
            "FAccTs GmbH : IRC, NEB, NEB-TS, DLPNO-Multilevel, CI-OPT\n"
            "|  1> ! PBE0 D4 def2-SVP Opt Freq\n"
            + ORCA
        )
        res = parse_output(normal_with_credits, "opt.out")
        self.assertFalse(res.is_ts)
        self.assertEqual(res.kind, "opt")

        ts_sample = "|  1> ! PBE0 D4 def2-SVP OptTS Freq\n" + ORCA
        res_ts = parse_output(ts_sample, "ts.out")
        self.assertTrue(res_ts.is_ts)
        self.assertEqual(res_ts.kind, "ts")

    def test_all_axes_share_the_scale(self):
        from PySide6.QtWidgets import QApplication, QPushButton
        from modules.optviewer.ui import OptViewerWidget
        app = QApplication.instance() or QApplication([])
        panel = OptViewerWidget(parse_output(ORCA, "curve.out").to_dict())
        self.addCleanup(panel.close)
        buttons = {b.text(): b for b in panel._energy_switcher.findChildren(QPushButton)}
        for name, log in (("Linear", False), ("lg", True)):
            buttons[name].click()
            app.processEvents()
            self.assertEqual(panel.plot._use_log(), log)
            for plot in panel.criterion_plots.values():
                self.assertEqual(plot._y_val(1.), 0. if log else 1.)
                self.assertEqual(plot._y_val(100.), 2. if log else 100.)
                self.assertTrue(plot._y_val(0.) <= 0.)
                self.assertEqual(plot.clone_for_popout()[1].log, log)

    def test_narrow_sidebar_fit_micro_radius_and_no_bottom_hint(self):
        from PySide6.QtWidgets import QApplication
        from modules.optviewer.ui import OptViewerWidget

        app = QApplication.instance() or QApplication([])
        d = parse_output(ORCA, "A_Fp0004_COPT.out").to_dict()
        w = OptViewerWidget(d)
        w.resize(265, 560)
        w.show()
        app.processEvents()
        try:
            self.assertTrue(w.hint.isHidden())
            self.assertIn("border-radius: 4px", w._status_pill.styleSheet())
            vp_w = w.scroll.viewport().width()
            self.assertLessEqual(w._charts_container.width(), vp_w)
            self.assertLessEqual(w._card_energy.width(), vp_w)
            self.assertGreaterEqual(w._card_energy.plot_h if hasattr(w._card_energy, "plot_h") else w.plot.height(), 136)
        finally:
            w.close()


if __name__ == "__main__":
    unittest.main()
