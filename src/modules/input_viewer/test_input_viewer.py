# -*- coding: utf-8 -*-
"""modules.input_viewer —— 输入文件还原纯逻辑测试。"""
import unittest

from modules.input_viewer import reconstruct_input


class TestReconstructInput(unittest.TestCase):
    def test_echo_present(self):
        doc = {"input_echo": "! B3LYP def2-SVP Opt\n* xyz 0 1\n O 0 0 0\n*\n"}
        self.assertEqual(reconstruct_input(doc), "! B3LYP def2-SVP Opt\n* xyz 0 1\n O 0 0 0\n*")

    def test_save_as_cancel_and_transfer(self):
        from pathlib import Path
        from unittest.mock import patch
        import tempfile
        from PySide6.QtWidgets import QApplication, QFileDialog
        from modules.input_viewer import build_widget
        app = QApplication.instance() or QApplication([])
        content = "! HF STO-3G\n* xyz 0 1\nHe 0 0 0\n*"
        panel = build_widget({"input_echo": content})
        self.addCleanup(panel.close)
        seen = []
        panel.edit_requested.connect(seen.append)
        panel.btn_edit.click()
        self.assertEqual(seen, [content])
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "还原 input"
            with patch.object(QFileDialog, "getSaveFileName", return_value=("", "")):
                panel.btn_save.click()
            self.assertEqual(list(Path(folder).iterdir()), [])
            with patch.object(QFileDialog, "getSaveFileName", return_value=(str(target), "")):
                panel.btn_save.click()
            self.assertEqual(target.with_suffix(".inp").read_text(encoding="utf-8"), content + "\n")
        panel.set_document({})
        self.assertFalse(panel.btn_copy.isEnabled() or panel.btn_edit.isEnabled() or panel.btn_save.isEnabled())
        app.processEvents()

    def test_echo_missing(self):
        self.assertIsNone(reconstruct_input({}))
        self.assertIsNone(reconstruct_input({"input_echo": ""}))
        self.assertIsNone(reconstruct_input({"input_echo": "   \n  "}))

    def test_echo_non_string(self):
        self.assertIsNone(reconstruct_input({"input_echo": 123}))


if __name__ == "__main__":
    unittest.main()
