"""Native Qt integration for playback, SSH mirrors and cancellation."""
from pathlib import Path
import gc
import os
import tempfile
import time
import unittest
from unittest.mock import patch

import numpy as np
from PySide6.QtWidgets import QApplication

from app.main import MainWindow
from core import settings
from core.ssh_monitor import SSHProfile
from modules.job_runner import RemoteOutput, JobRunnerWindow


DATA = Path(__file__).resolve().parents[2] / "tests" / "data"


class ReleaseIntegration(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])
        if cls.app.platformName() in ("offscreen", "minimal"):
            raise unittest.SkipTest("Native GL required")

    def setUp(self):
        self.tmp = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ, LOCALAPPDATA=self.tmp))
        self.enterContext(patch.object(settings, "_PATH", None))

    def wait_for(self, ready, seconds=12):
        expires = time.monotonic() + seconds
        while time.monotonic() < expires:
            self.app.processEvents()
            if ready():
                return
            time.sleep(.01)
        self.fail("timed out")

    def test_single_mode_and_legacy_match(self):
        from modules.structure_viewer.viewer import StructureCanvas
        canvas = StructureCanvas()
        self.addCleanup(canvas.close)
        canvas.size = (480, 320)
        canvas.show()
        self.app.processEvents()
        if not canvas._instance_support:
            self.skipTest("GL instancing unavailable")
        centers = 3.3 * np.indices((4, 4, 2)).reshape(3, -1).T
        xyz = (centers[:, None, :] + np.array([[0., 0., 0.], [.96, 0., 0.], [-.24, .93, 0.]])).reshape(-1, 3)
        delta = np.random.default_rng(4).normal(size=xyz.shape) * .1
        canvas.set_animation_mode(True)
        canvas.load_structure(["O", "H", "H"] * len(centers), xyz, "high")
        base = canvas.render()
        for phase in (.5, -.2, 1.):
            canvas.set_coords(xyz + delta * phase, motion=(xyz, delta, phase))
            frame = canvas.render()
            self.assertTrue(canvas._instanced)
        self.assertGreater(np.abs(base.astype(float) - frame).mean(), .1)
        canvas._instance_support = False
        canvas._rebuild_meshes()
        expected = canvas.render()
        self.assertLess(np.abs(expected.astype(float) - frame).mean(), .5)

    def test_remote_tab_does_not_cache_or_keep_mirror(self):
        import parsing
        w = MainWindow()
        self.addCleanup(w.close)
        w.show()
        remote = RemoteOutput(SSHProfile("example.invalid", "demo"), "data/run.out")
        remote.local.write_bytes((DATA / "orca611" / "water_pair.out").read_bytes())
        monitor = JobRunnerWindow(str(remote.local), parent=w, remote=remote,
                                  on_open_result=w.open_file, auto_start=False)
        self.addCleanup(monitor.close)
        w._track_child_window(monitor, delete_on_close=False)
        with patch.object(parsing, "parse_file", wraps=parsing.parse_file) as parse:
            monitor._open_in_main_viewer()
            doc = w._doc_by_path(None)
            self.assertEqual(doc["title"], "SSH · run.out")
            self.wait_for(lambda: doc.get("loaded") and not doc.get("loading_results"))
            self.assertFalse(parse.call_args.kwargs["write_json"])
            self.assertFalse(parse.call_args.kwargs["use_cache"])
        monitor.close()
        self.assertTrue(remote.local.exists())
        w._close_doc(w._active)
        gc.collect()
        self.wait_for(lambda: not remote.local.exists())

    def test_cancel_deferred_load(self):
        w = MainWindow()
        self.addCleanup(w.close)
        w.show()
        with patch("app.document_loading.run_in_background") as run:
            w.open_file(str(DATA / "water.molden"))
            token = run.call_args.kwargs["token"]
            self.assertFalse(token.cancelled())
            w._v2_overlay.cancel.click()
            self.assertTrue(token.cancelled())
            self.assertEqual(w._docs, [])

    def test_local_existing_wavefunction_does_not_launch(self):
        w = MainWindow()
        self.addCleanup(w.close)
        p = Path(self.tmp, "example.inp")
        p.write_text("! sp\n", encoding="ascii")
        p.with_suffix(".gbw").write_bytes(b"existing")
        with patch.object(w, "_choose_monitor_source", return_value=True), \
                patch("PySide6.QtWidgets.QFileDialog.getOpenFileName", return_value=(str(p), "")), \
                patch.object(w, "_show_job_monitor") as monitor:
            w._launch_and_monitor_orca()
        monitor.assert_called_once_with(str(p.resolve().with_suffix(".out")))
