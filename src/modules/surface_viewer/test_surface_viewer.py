# -*- coding: utf-8 -*-
from __future__ import annotations
import unittest
from PySide6.QtWidgets import QApplication
from . import build_widget


class SurfaceViewerTests(unittest.TestCase):
    def test_surface_control(self):
        QApplication.instance() or QApplication([])
        w = build_widget()
        seen = []
        w.config_changed.connect(seen.append)
        w.combo_kind.setCurrentIndex(1)
        self.assertTrue(seen and seen[-1].kind == "esp")
        # 独立混搭材质 / 色带 / ±vmax / 极值点 / 骨架
        w.combo_style.setCurrentIndex(w.combo_style.findData("wireframe"))
        self.assertEqual(seen[-1].style, "wireframe")
        w.combo_cmap.setCurrentIndex(w.combo_cmap.findData("turbo"))
        self.assertEqual(seen[-1].colormap, "turbo")
        self.assertFalse(w.fields.bounds.isHidden())
        self.assertEqual(w.fields.values()[2], (-.03, .03))
        w.fields.low.setValue(-.042)
        w.fields.unit.setCurrentText("V")
        self.assertAlmostEqual(w.fields.values()[2][0], -.042, places=6)
        w.chk_extrema.setChecked(True)
        self.assertTrue(seen[-1].show_extrema)
        w.combo_style.setCurrentIndex(w.combo_style.findData("esp_spectrum"))
        self.assertEqual(seen[-1].kind, "esp")
        self.assertEqual(seen[-1].style, "esp_spectrum")
        self.assertEqual(seen[-1].colormap, "turbo")
        self.assertTrue(w.chk_atoms.isChecked())
        for key in ("esp_glass","scientific","wireframe","raw","esp_spectrum"):
            w.combo_style.setCurrentIndex(w.combo_style.findData(key))
            self.assertEqual(seen[-1].colormap, "turbo")
        w.combo_cmap.setCurrentIndex(w.combo_cmap.findData("rdbu"))
        w.combo_style.setCurrentIndex(w.combo_style.findData("esp_glass"))
        self.assertEqual(seen[-1].colormap, "rdbu")
        self.assertAlmostEqual(w.fields.values()[2][0], -.042, places=6)
        w.fields.advanced.click()
        self.assertFalse(w.more.isHidden())
        w.fields.advanced.click()
        self.assertTrue(w.more.isHidden())
        # 透明出图信号
        exports = []
        w.export_image_requested.connect(exports.append)
        w.btn_export_png.click()
        self.assertEqual(exports, [False])

    def test_molden_and_charge_controls_do_not_change_the_model_silently(self):
        from core import i18n
        from unittest.mock import patch
        from PySide6.QtWidgets import QFileDialog
        QApplication.instance() or QApplication([])
        self.addCleanup(i18n.set_language,i18n.get_language(),persist=False)
        w=build_widget()
        self.addCleanup(w.close)
        fields=w.fields
        w.combo_kind.setCurrentIndex(w.combo_kind.findData("esp"))
        fields.configure({"nbo":[-.8,.4,.4]},0,molden="example.molden.input",origin="companion")
        self.assertEqual(fields.values()[0]["molden"],"example.molden.input")
        fields.set_notice("ready")
        self.assertIn("Molden",fields.notice.text())
        with patch.object(QFileDialog,"getOpenFileName",return_value=("","")):
            fields.select_molden.click()
            self.assertEqual(fields.values()[0]["molden"],"example.molden.input")
        self.assertEqual(fields.range.currentData(),"fixed")
        self.assertTrue(w.more.isHidden())
        fields.low.setValue(-.02)
        self.assertEqual(fields.range.currentData(),"fixed")
        fields.source.setCurrentIndex(fields.source.findData("charges"))
        self.assertEqual(fields.values()[0]["mode"],"nbo")
        i18n.set_language("en_US",persist=False)
        self.assertEqual(fields.values()[0]["mode"],"nbo")
        fields.source.setCurrentIndex(fields.source.findData("molden"))
        self.assertEqual(fields.values()[0]["molden"],"example.molden.input")

    def test_english_live_switch(self):
        QApplication.instance() or QApplication([])
        from PySide6.QtWidgets import QCheckBox, QComboBox, QLabel, QPushButton
        from core import i18n
        w = build_widget()
        self.addCleanup(w.close)
        try:
            i18n.set_language("en_US", persist=False)
            texts = []
            for cls in (QLabel, QPushButton, QCheckBox):
                texts.extend(obj.text() for obj in w.findChildren(cls) if obj.text())
            for combo in w.findChildren(QComboBox):
                for i in range(combo.count()):
                    texts.append(combo.itemText(i))
            for t in texts:
                self.assertNotRegex(t, r"[\u4e00-\u9fff]")
        finally:
            i18n.set_language("zh_CN", persist=False)


if __name__ == "__main__":
    unittest.main()
