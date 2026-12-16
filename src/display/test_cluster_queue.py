import unittest
from dataclasses import replace
from unittest.mock import patch

from PySide6.QtWidgets import QApplication

from core.cluster import Cluster, SSHProfile
from core.cluster_jobs import Job
from display.cluster_queue import QueueView, session_for
from display.settings_dialog import SettingsDialog
from display.ssh_profile import MonitorSourceDialog


class QueueTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    @classmethod
    def tearDownClass(cls):
        # close() 只隐藏不定时销毁；若不显式 deleteLater，解释器退出时 Qt 会在已销毁的
        # QApplication 上回收残留控件，Windows 下表现为退出码 0xC0000409（栈溢出/快速失败），
        # 使「测试全过但进程退出非零」。此处统一关闭并销毁顶层控件。
        for w in cls.app.topLevelWidgets():
            w.close()
            w.deleteLater()
        cls.app.processEvents()

    def setUp(self):
        # Isolate weakly shared sessions while Qt defers deletion of a previous view.
        self.p = SSHProfile("example.invalid", self._testMethodName)
        self.c = replace(Cluster.preset(self.p, "Slurm"), auto=True, orca="/apps/orca")

    def test_language_switch_reuses_queue_and_keeps_overridden_path(self):
        from core import i18n
        self.addCleanup(i18n.set_language, i18n.get_language(), persist=False)
        i18n.set_language("zh_CN", persist=False)
        view = QueueView(self.c)
        self.addCleanup(view.close)
        view.session.account = {"7": Job("7", "RUNNING", "orca", "/work", "/work/a.out", match="name")}
        view.render()
        view.output.setText("/work/edited.out")
        view.output.setModified(True)
        initial = view.table.item(0, 2).text()
        with patch("display.cluster_queue.run_in_background") as worker:
            i18n.set_language("en_US", persist=False)
            self.assertNotEqual(view.table.item(0, 2).text(), initial)
            self.assertNotRegex(view.table.item(0, 4).text(), "[一-鿿]")
            i18n.set_language("zh_CN", persist=False)
            self.assertEqual(view.table.item(0, 2).text(), initial)
            worker.assert_not_called()
        self.assertEqual(view.selected_id(), "7")
        self.assertEqual(view.output.text(), "/work/edited.out")

    def test_profile_site_change_and_named_restore(self):
        d = SettingsDialog()
        self.addCleanup(d.close)
        d.ssh_editor.set_data(self.p.payload())
        editor = d.cluster_editor
        editor.set_data(self.c.payload(), {})
        self.assertEqual(editor.value(), self.c)
        editor.names.setCurrentText("Test")
        editor._store()
        d.ssh_editor.host.setText("other.invalid")
        self.assertFalse(editor.value().kind)
        editor._select(0)
        self.assertEqual(editor.value(), self.c)
        d.retranslate_ui()
        self.assertEqual(d.cluster_editor.value(), self.c)

    def test_auto_queue_allows_switch_to_file_and_local(self):
        with patch.object(Cluster, "load", return_value=self.c):
            d = MonitorSourceDialog()
            self.addCleanup(d.close)
            d.editor.set_data(self.p.payload())
            self.assertEqual(d.tabs.currentIndex(), 2)
            self.assertTrue(d.output_row.isHidden())
            d.tabs.setCurrentIndex(1)
            self.assertFalse(d.output_row.isHidden())
            d.tabs.setCurrentIndex(0)
            self.assertTrue(d.cluster.isHidden())
            d.tabs.setCurrentIndex(2)
            d._submit()
            self.assertEqual(d.queue_config, self.c)
            self.assertIsNone(d.remote)

    def test_scope_switch_and_exact_live_history_views_share_one_poll(self):
        view = QueueView(self.c)
        self.addCleanup(view.close)
        feed = view.session
        jobs = {
            "1": Job("1", "RUNNING", "orca", "/work", "/work/a.out"),
            "2": Job("2", "PENDING", "sample", "/work", "", match=""),
            "3": Job("3", "FAILED", "orca", "/past", "/past/a.out", historical=True),
        }
        with patch("display.cluster_queue.run_in_background") as worker:
            feed.start(view)
            worker.call_args.kwargs["on_done"]((jobs, ""), None)
            self.assertEqual(view.table.rowCount(), 2)
            view.scope.setCurrentIndex(1)
            self.assertEqual(view.table.rowCount(), 3)
            self.assertEqual(set(feed.jobs), {"1", "3"})
            view.filter.setCurrentIndex(4)
            self.assertEqual(view.table.rowCount(), 2)
            view.table.setCurrentCell(1, 0)
            self.assertEqual(view.selected_id(), "2")
            self.assertEqual(view.output.text(), "")
            view.filter.setCurrentIndex(5)
            self.assertEqual(view.selected_id(), "3")
            worker.assert_called_once()
            feed.refresh()
            worker.call_args.kwargs["on_done"]((None, "error"), None)
            self.assertEqual(view.table.rowCount(), 1)
            self.assertIn("error", view.info.text())
            feed.refresh()
            worker.call_args.kwargs["on_done"](({}, ""), None)
            view.filter.setCurrentIndex(0)
            self.assertEqual(view.table.rowCount(), 0)
            self.assertEqual(feed.jobs["1"].state, "UNKNOWN")
            feed.stop(view)

    def test_array_paging_does_not_promote_generic_jobs_or_lose_new_submission(self):
        view = QueueView(self.c)
        self.addCleanup(view.close)
        feed = view.session
        with patch("display.cluster_queue.run_in_background") as worker:
            feed.start(view)
            feed.submitted(Job("999", "SUBMITTED", "ov_orca_x"))
            batch = {str(i): Job(str(i), "RUNNING", "other", match="") for i in range(305)}
            worker.call_args.kwargs["on_done"]((batch, ""), None)
            self.assertEqual(view.table.rowCount(), 1)
            view.scope.setCurrentIndex(1)
            self.assertEqual(view.table.rowCount(), 150)
            view.next_btn.click()
            view.next_btn.click()
            self.assertEqual(view.table.rowCount(), 6)
            self.assertEqual(view.selected_id(), "300")
            view.scope.setCurrentIndex(0)
            self.assertEqual(view.selected_id(), "999")
            feed.stop(view)

    def test_shared_fetch_preserves_selection_and_custom_path(self):
        view = QueueView(self.c)
        self.addCleanup(view.close)
        feed = session_for(self.c)
        self.assertIs(view.session, feed)
        job = Job("6", "RUNNING", "ov_orca_a", "/x", "/x/job.out")
        with patch("display.cluster_queue.run_in_background") as worker:
            feed.start(view)
            feed.refresh()
            worker.assert_called_once()
            worker.call_args.kwargs["on_done"](({"6": job}, ""), None)
            self.assertEqual(view.output.text(), "/x/job.out")
            view.output.setText("/x/my.log")
            view.output.setModified(True)
            feed.submitted(replace(job, state="TIMEOUT"))
            self.assertEqual(view.output.text(), "/x/my.log")
            opened = []
            view.open_output.connect(lambda *args: opened.append(args))
            view._open()
            self.assertEqual(opened, [(self.c, "/x/my.log", "6")])
            feed.stop(view)
            self.assertFalse(feed.timer.isActive())
