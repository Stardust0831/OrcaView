# -*- coding: utf-8 -*-
"""molecule_info 单元测试：化学式/分子量、冗余内坐标与键长编辑。"""
from __future__ import annotations

import unittest

import numpy as np

from . import bond_length, build_redundant_internals, molecule_summary, set_bond_length


class MoleculeInfoTests(unittest.TestCase):
    def test_redundant_internals_and_edit(self):
        syms = ["O", "H", "H"]
        coords = np.array([[0.0, 0.0, 0.0], [0.96, 0.0, 0.0], [-0.24, 0.93, 0.0]])
        ric = build_redundant_internals(syms, coords)
        self.assertEqual(len(ric["bonds"]), 2)
        self.assertEqual(len(ric["angles"]), 1)
        new_c = set_bond_length(coords, 0, 1, 1.20)
        self.assertAlmostEqual(bond_length(new_c, 0, 1), 1.20, places=5)

    def test_overview_fields_and_computed_bonds_have_separate_views(self):
        from PySide6.QtWidgets import QApplication, QTableWidget
        from . import MoleculeInfoWidget, StructureOverview
        app = QApplication.instance() or QApplication([])
        doc = {"geometry": [{"symbol": "H", "x": 0.0, "y": 0, "z": 0},
                            {"symbol": "H", "x": 0.74, "y": 0, "z": 0}],
               "charge": 0, "multiplicity": 1, "final_energy": -1.175432,
               "bond_orders": [{"i": 0, "j": 1, "order": 0.997}]}
        overview = StructureOverview(doc)
        self.assertEqual(overview.values["电子总数"].text(), "2")
        self.assertEqual(overview.values["能量"].text(), "-1.175432 Eh")
        self.assertFalse(overview.findChildren(QTableWidget))
        overview.set_document(dict(doc, charge=None))
        self.assertEqual(overview.values["电子总数"].text(), "未指定")
        bonds = MoleculeInfoWidget(doc, section="bonds")
        self.assertEqual(bonds.tbl_bo.item(0, 3).text(), "0.997")
        self.assertEqual(bonds.tbl_ric.rowCount(), 0)
        overview.close()
        bonds.close()

    def test_language_change_keeps_property_values_and_relabels_in_place(self):
        from PySide6.QtWidgets import QApplication, QLabel
        from core import i18n
        from . import StructureOverview

        app = QApplication.instance() or QApplication([])
        self.addCleanup(i18n.set_language, i18n.get_language(), persist=False)
        i18n.set_language("zh_CN", persist=False)
        overview = StructureOverview({"geometry": [{"symbol": "He", "x": 0, "y": 0, "z": 0}],
                                      "source_name": "显示全部", "route": "NoAutoStart"})
        self.addCleanup(overview.close)
        overview.values["点群"].setText("Kh")
        i18n.set_language("en_US", persist=False)
        self.assertIn("Point group", [label.text() for label in overview.findChildren(QLabel)])
        self.assertEqual(overview.values["点群"].text(), "Kh")
        self.assertEqual(overview.values["文件"].text(), "显示全部")
        self.assertEqual(overview.values["关键词"].text(), "NoAutoStart")
        i18n.set_language("zh_CN", persist=False)
        self.assertEqual(overview.values["分子式"].text(), "He")
        app.processEvents()

    def test_overview_composition_and_echo(self):
        from PySide6.QtWidgets import QApplication
        from . import StructureOverview
        app = QApplication.instance() or QApplication([])
        overview = StructureOverview(dict(
            geometry=[dict(symbol=k, x=i, y=0, z=0) for i, k in enumerate(["O", "H", "H", "H"])],
            charge=1, final_energy=-1., input_echo="! PBE0 def2-SVP # note\n ! Freq\n%pal nprocs 2 end",
            route="inferred",
        ))
        self.addCleanup(overview.close)
        self.assertEqual(overview.values["分子式"].text(), "H<sub>3</sub>O<sup>+</sup>")
        self.assertEqual(overview.values["原子总数"].text(), "4")
        self.assertNotIn("元素计数", overview.values)
        self.assertEqual(overview.values["关键词"].text(), "PBE0 def2-SVP Freq")
        self.assertIn("能量", overview.values)
        self.assertIn("分子量", overview.values)
        app.processEvents()

    def test_summary(self):
        doc = {"geometry": [{"symbol": "O", "x": 0, "y": 0, "z": 0},
                            {"symbol": "H", "x": 0.96, "y": 0, "z": 0},
                            {"symbol": "H", "x": -0.24, "y": 0.93, "z": 0}],
               "final_energy": -76.4}
        s = molecule_summary(doc)
        self.assertEqual(s["formula"], "H2O")
        self.assertAlmostEqual(s["molecular_weight"], 18.015, places=2)


if __name__ == "__main__":
    unittest.main()
