from contextlib import nullcontext
from pathlib import Path
from threading import Event
import unittest
from unittest.mock import MagicMock, patch

from core.ssh_monitor import FilePending, SSHConfigurationError, SSHError, SSHProfile
from modules.job_runner.remote import RemoteOutput
from modules.job_runner.remote_ui import RemoteMonitorMixin


class MemoryFile:
    def __init__(self):
        self.data = b""
        self.mtime = 0
        self.cancelled = Event()

    def operation(self):
        return nullcontext(self)

    def open_output(self, path):
        if self.data is None:
            raise FilePending
        return 1, len(self.data), self.mtime

    def read(self, handle, offset, length):
        return self.data[offset:offset+length]

    def close_handle(self, handle):
        pass

    def cancel(self):
        self.cancelled.set()

    def close(self):
        pass


class RemoteTests(unittest.TestCase):
    def setUp(self):
        self.output = RemoteOutput(SSHProfile("example.invalid", "tester"), "~/dir/test.out")
        self.io = self.output.transport = MemoryFile()
        self.addCleanup(self.output.close)

    def test_chunked_and_rewritten(self):
        out = self.output
        out.CHUNK = 400
        self.io.data = b"0123456789" * 100
        self.assertTrue(out.pull()[1])
        self.assertEqual(out.local.stat().st_size, 400)
        self.assertTrue(out.pull()[1])
        self.assertFalse(out.pull()[1])
        self.io.data += b"end"
        out.pull()
        self.assertEqual(out.local.read_bytes(), self.io.data)
        self.io.data = self.io.data[:501] + b"X" + self.io.data[502:] + b"new"
        self.io.mtime += 1
        self.assertTrue(out.pull()[1])
        out.pull()
        out.pull()
        self.assertEqual(out.local.read_bytes(), self.io.data)
        self.io.data = b"short"
        out.pull()
        self.assertEqual(out.local.read_bytes(), b"short")

    def test_large_replacement_before_final_marker(self):
        self.io.data = b"A" * 150000
        out = self.output
        out.pull()
        self.io.data = (b"A" * 110000 + b"X" + b"A" * 39999 +
                        b"****ORCA TERMINATED NORMALLY****")
        out.pull()
        self.assertEqual(out.local.read_bytes(), self.io.data)

    def test_final_prefix_is_verified_without_repeating_pending_data(self):
        out=self.output
        out.CHUNK=75000
        self.io.data=b"A"*450000
        while out.pull()[1]:
            pass
        self.io.data+=b"B"*37000+b"FATAL ERROR"
        with patch.object(self.io,"read",wraps=self.io.read) as read:
            self.assertTrue(out.pull()[1])
            self.assertEqual(out.offset,450000)
            while out.pull()[1]:
                pass
            self.assertEqual(sum(c.args[1]==450000 for c in read.call_args_list),2)
        self.assertEqual(out.local.read_bytes(),self.io.data)
        self.io.data+=b"ORCA TERMINATED NORMALLY"
        self.assertTrue(out.pull()[1])
        self.io.data+=b"new data"
        while out.pull()[1]:
            pass
        self.assertEqual(out.local.read_bytes(),self.io.data)

    def test_pending_rewrite_same_mtime_and_size(self):
        out=self.output
        out.CHUNK=70000
        self.io.data=b"A"*210000
        while out.pull()[1]:
            pass
        self.io.data+=b"1"*500+b"ORCA TERMINATED NORMALLY"
        self.assertTrue(out.pull()[1])
        self.io.data=self.io.data.replace(b"1"*500,b"2"*500)
        while out.pull()[1]:
            pass
        self.assertEqual(out.local.read_bytes(),self.io.data)

    def test_missing_and_reappearing(self):
        self.io.data = b"old"
        self.output.pull()
        self.io.data = None
        self.output.pull()
        self.assertEqual(self.output.offset, 0)
        self.assertEqual(self.output.local.read_bytes(), b"")
        self.io.data = b"new"
        self.output.pull()
        self.assertEqual(self.output.local.read_bytes(), b"new")

    def test_lease_lifetime(self):
        self.io.data = b"example"
        self.output.pull()
        lease = self.output.lease()
        folder = Path(lease.name)
        self.output.close()
        self.assertTrue(self.output.local.is_file())
        del lease
        self.assertFalse(folder.exists())

    def test_cancel_in_flight(self):
        self.io.data = b"first"
        self.output.pull()
        self.io.data += b"appended"
        self.io.close_handle = lambda h: self.output.stop()
        with self.assertRaises(SSHError):
            self.output.pull()
        self.assertEqual(self.output.local.read_bytes(), b"first")

    def test_no_update_from_paused_read(self):
        ui = MagicMock(_closed=False, _reading=None, _remote_paused=False, remote=self.output)
        with patch("modules.job_runner.remote_ui.run_in_background") as run, \
                patch("modules.job_runner.remote_ui.isValid", return_value=True):
            RemoteMonitorMixin._remote_tick(ui)
            task = run.call_args
            self.assertTrue(task.kwargs["ssh"])
            RemoteMonitorMixin._toggle_remote(ui)
            task.kwargs["on_done"](("ok", False, True, {}), None)
        ui._render_snapshot.assert_not_called()
        ui._timer.start.assert_not_called()
        self.assertTrue(self.io.cancelled.is_set())

    def test_auth_error_no_auto_retry(self):
        ui = MagicMock(_closed=False, _reading=None, _remote_paused=False, remote=self.output)
        ui._toggle_remote.side_effect = lambda: RemoteMonitorMixin._toggle_remote(ui)
        with patch.object(self.output, "pull", side_effect=SSHConfigurationError("denied")), \
                patch("modules.job_runner.remote_ui.run_in_background") as run, \
                patch("modules.job_runner.remote_ui.isValid", return_value=True):
            RemoteMonitorMixin._remote_tick(ui)
            task = run.call_args
            task.kwargs["on_done"](task.args[0](), None)
        self.assertTrue(ui._remote_paused)
        ui._timer.start.assert_not_called()

class RemoteQueueTests(unittest.TestCase):
    def test_same_header_and_size_replaced(self):
        import tempfile
        import os
        from .parser import OutMonitor
        with tempfile.TemporaryDirectory() as td:
            p = Path(td, "job.out")
            old = b"x"*512 + b"\nFINAL SINGLE POINT ENERGY  -12.345\n****ORCA TERMINATED NORMALLY****\n"
            p.write_bytes(old)
            m = OutMonitor(p)
            self.assertTrue(m.read_new())
            self.assertTrue(m.snapshot()["terminated"])
            mt = p.stat().st_mtime_ns
            p.write_bytes(old.replace(b"12.345", b"13.456").replace(b"NORMALLY", b"        "))
            os.utime(p, ns=(mt, mt+2000000000))
            self.assertTrue(m.read_new())
            self.assertFalse(m.snapshot()["terminated"])
            self.assertEqual(m.snapshot()["energy"], -13.456)

    def test_scheduler_overrides_stale_completed_log(self):
        from core.cluster_jobs import Job, status_text
        from .ui import JobRunnerWindow
        monitor = MagicMock()
        for state in ("PENDING", "RUNNING", "TIMEOUT", "FAILED"):
            monitor._scheduler_job = Job("17", state, "water")
            JobRunnerWindow._update_header_footer(monitor, {"terminated": True}, {}, False)
            self.assertIn(status_text(state), monitor._lbl_status_pill.setText.call_args.args[0])

    def test_no_output_scheduler_failure_and_deferred_success(self):
        from PySide6.QtWidgets import QApplication
        from modules.job_runner import JobRunnerWindow
        from core.cluster import Cluster
        from core.cluster_jobs import Job, status_text
        from display.cluster_queue import session_for

        app = QApplication.instance() or QApplication([])
        p = SSHProfile("example.invalid", "tester")
        c = Cluster.preset(p, "Slurm")
        feed = session_for(c)
        remote = RemoteOutput(p, "/mock/job.out")
        with patch("modules.job_runner.remote_ui.run_in_background"), patch.object(feed, "refresh"):
            win = JobRunnerWindow(str(remote.local), remote=remote, auto_start=False)
            self.addCleanup(win.close)
            win.attach_queue(c, "22", lambda *_: None)
            for state in ("PENDING", "SUSPENDED", "RUNNING", "COMPLETED", "CANCELLED", "TIMEOUT"):
                feed.submitted(Job("22", state, "ov_orca_mock"))
                self.assertEqual(win._lbl_status_pill.text(), status_text(state))
            win._last_snap = {"terminated": True}
            feed.submitted(Job("22", "OUT_OF_MEMORY", "ov_orca_mock", code="137"))
            self.assertEqual(win._lbl_status_pill.text(), status_text("OUT_OF_MEMORY"))
            self.assertIn("137", win.remote_status.text())
            win._reading = None
            win.close()
            self.assertFalse(feed.timer.isActive())
