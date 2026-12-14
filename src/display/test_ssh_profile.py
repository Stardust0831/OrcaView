import unittest
from unittest.mock import patch

from PySide6.QtWidgets import QApplication, QDialog

from core import settings
from display.ssh_profile import MonitorSourceDialog


class SSHDialogTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def make(self):
        dialog = MonitorSourceDialog()
        self.addCleanup(dialog.close)
        dialog.editor.set_data({"host": "example.invalid", "user": "demo", "port": 2200})
        return dialog

    def test_local_default(self):
        dialog = self.make()
        self.assertTrue(dialog.cluster.isHidden())
        dialog._submit()
        self.assertEqual(dialog.result(), QDialog.DialogCode.Accepted)
        self.assertIsNone(dialog.remote)

    def test_ephemeral_by_default(self):
        dialog = self.make()
        dialog.tabs.setCurrentIndex(1)
        dialog.output.setText("~/jobs/a.out")
        with patch.object(settings, "set") as store:
            dialog._submit()
            store.assert_not_called()
        self.assertEqual(dialog.remote[1], "jobs/a.out")
        self.assertEqual(dialog.remote[0].port, 2200)

    def test_explicit_remember(self):
        dialog = self.make()
        dialog.tabs.setCurrentIndex(1)
        dialog.output.setText("~/jobs/a.out")
        dialog.remember.setChecked(True)
        with patch.object(settings, "set") as store:
            dialog.editor.key_path.setText("some pasted text")
            dialog._submit()
            store.assert_not_called()
            self.assertIsNone(dialog.remote)
            dialog.editor.key_path.clear()
            dialog._submit()
            store.assert_called_once_with("ssh_profile", dialog.editor.profile().payload())
            self.assertNotIn("jobs", str(store.call_args))

    def test_settings_can_retranslate_incomplete_entry(self):
        from display.settings_dialog import SettingsDialog
        dialog = SettingsDialog()
        self.addCleanup(dialog.close)
        self.assertIsNotNone(dialog.edit_nbo_path)
        dialog.ssh_editor.host.setText("in progress")
        dialog.retranslate_ui()
        self.assertEqual(dialog.ssh_editor.host.text(), "in progress")
