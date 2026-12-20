# -*- coding: utf-8 -*-
from __future__ import annotations
import unittest
from unittest import mock

from . import OrcaProcess, ProcessManagerDialog, list_orca_processes


class ProcessManagerTests(unittest.TestCase):
    def test_list_returns_list(self):
        procs = list_orca_processes()
        self.assertIsInstance(procs, list)

    def test_one_in_flight_failure_retains_snapshot_and_late_close(self):
        from PySide6.QtWidgets import QApplication
        QApplication.instance() or QApplication([])
        with mock.patch("modules.process_manager.run_in_background") as run:
            dlg=ProcessManagerDialog(refresh_ms=60000)
            dlg.refresh()
            self.assertEqual(run.call_count,1)
            ready=run.call_args.kwargs["on_done"]
            rows=[OrcaProcess(31,"orca.exe",1,20.,1.)]
            ready(rows,None)
            dlg.table.selectRow(0)
            dlg.refresh()
            run.call_args.kwargs["on_done"](None,RuntimeError())
            self.assertEqual(dlg._procs,rows)
            self.assertEqual(dlg.table.item(0,0).text(),"31")
            dlg.refresh()
            run.call_args.kwargs["on_done"]([],None)
            self.assertEqual(dlg.table.rowCount(),0)
            dlg.refresh()
            dlg.close()
            run.call_args.kwargs["on_done"](rows,None)
            self.assertFalse(dlg._procs)

    def test_disk_read_write_rates_separated_in_dialog(self):
        from PySide6.QtWidgets import QApplication

        QApplication.instance() or QApplication([])
        sample_1 = [
            OrcaProcess(
                pid=4321, name="orca.exe", threads=8, memory_mb=512.0, cpu_seconds=10.0,
                disk_read_bytes=10 * 1024 * 1024, disk_write_bytes=4 * 1024 * 1024,
            )
        ]
        sample_2 = [
            OrcaProcess(
                pid=4321, name="orca.exe", threads=8, memory_mb=520.0, cpu_seconds=14.0,
                disk_read_bytes=30 * 1024 * 1024, disk_write_bytes=12 * 1024 * 1024,
            )
        ]
        with mock.patch("modules.process_manager.list_orca_processes", side_effect=[sample_1, sample_2]):
            with mock.patch("modules.process_manager.run_in_background"):
                dlg = ProcessManagerDialog(refresh_ms=60000)
                self.addCleanup(dlg.close)
                dlg.apply_sample(sample_1,100.0)
                dlg.apply_sample(sample_2,102.0)
                self.assertEqual(dlg.table.columnCount(), 12)
                self.assertAlmostEqual(float(dlg.table.item(0, 5).text()), 10.0, places=1)
                self.assertAlmostEqual(float(dlg.table.item(0, 6).text()), 4.0, places=1)
                self.assertAlmostEqual(float(dlg.table.item(0, 7).text()), 30.0, places=1)
                self.assertAlmostEqual(float(dlg.table.item(0, 8).text()), 12.0, places=1)
                self.assertEqual(len(dlg.disk_chart._t), 2)
                self.assertAlmostEqual(dlg.disk_chart._r_tot[-1], 30.0, places=1)
                self.assertAlmostEqual(dlg.disk_chart._w_tot[-1], 12.0, places=1)
                self.assertIn("读速", dlg.lbl_stat.text())
                self.assertIn("累计读", dlg.lbl_stat.text())
                self.assertIn("累计写", dlg.lbl_stat.text())


if __name__ == "__main__":
    unittest.main()
