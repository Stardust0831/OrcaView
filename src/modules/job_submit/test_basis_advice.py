"""Offline basis selection and execution checks."""
import unittest
from unittest.mock import Mock, patch
from PySide6.QtWidgets import QMessageBox
from core import i18n
from . import build_dialog, basis_advice as basis
from .builder import build_bang_line
from .test_job_submit import STRUCT, _get_app


class BasisChecks(unittest.TestCase):
    def test_coverage_and_per_atom_priority(self):
        elements = ["Ag", "Ag", "O", "H"]
        overrides = [{"basis": "def2-SVP", "atom_index": 0, "ecp": "def2-ECP"}]
        groups = basis.effective(elements, overrides)
        problems, _ = basis.issues("6-31G*", groups, "6.1")
        self.assertEqual(sum(problems.values()), 1)
        self.assertIn("Ag", basis.explanation(problems))
        overrides += [{"basis": "def2-TZVP", "element": "Ag", "ecp": "def2-ECP"}]
        groups = basis.effective(elements, overrides)
        self.assertFalse(basis.issues("6-31G*", groups, "6.1")[0])
        self.assertTrue(basis.issues("unknown", groups, "6.1")[1])
        count, primitives = basis.size_info("def2-SVP", groups)
        self.assertGreater(count, 70)
        self.assertGreater(primitives, count)
        self.assertEqual(basis.size_info("def2-TZVP", basis.effective(["C"] * 36, [])), (1116, 1656))
        self.assertEqual(basis.size_info("unknown", groups), (None, None))
        self.assertEqual(basis.size_info("def2-SVP", basis.effective(["O", "H", "H"], []))[0], 24)

    def test_auxiliary_respects_manual_and_autoaux(self):
        cfg = dict(method="PBE0", basis="def2-TZVP", ri_approx="RIJCOSX")
        self.assertEqual(build_bang_line(cfg).count("def2/J"), 1)
        self.assertEqual(build_bang_line(dict(cfg, extra_keywords="def2/J")).count("def2/J"), 1)
        self.assertNotIn("def2/J", build_bang_line(dict(cfg, autoaux=True)))
        self.assertNotIn("def2/J", build_bang_line(dict(cfg, def2j=True, aux_basis="custom/J")))
        self.assertNotIn("def2/J", build_bang_line(dict(cfg, aux_auto=False)))

    def test_text_checks_skip_ambiguous_and_handle_inline(self):
        data = '! PBE0 6-31G*\n* xyz 0 1\nAg 0 0 0\nAg 0 0 1 NewGTO "def2-SVP" end\n*\n'
        self.assertIn("Ag × 1", basis.input_issues(data)[1])
        self.assertFalse(basis.input_issues('%basis\nNewGTO Ag "def2-SVP" end\nend\n' + data))
        self.assertFalse(basis.input_issues(data.replace("6-31G*", "custom")))
        self.assertEqual(basis.input_issues(data.replace("6-31G*", "def2-SVP") + "$new_job\n" + data)[0], 2)

    def test_clickable_conflict_draft_version_and_language(self):
        _get_app()
        self.addCleanup(i18n.set_language, i18n.get_language(), persist=False)
        d = build_dialog(None, dict(STRUCT, symbols=["Ag", "Ag", "C"]), run_requested=Mock())
        self.addCleanup(d.close)
        d._select_basis_by_name("6-31G*")
        d._on_basis_changed()
        self.assertIn("Ag × 2", d.basis_advice.warning.text())
        self.assertTrue(d.basis_combo.model().item(d.basis_combo.currentIndex()).isEnabled())
        self.assertTrue(d._validate_all_jobs(check_basis=False))
        with patch.object(QMessageBox, "warning") as warn:
            self.assertFalse(d._validate_all_jobs())
            warn.assert_called_once()
        d._select_basis_by_name("MP-SVP")
        d.orca_version_combo.setCurrentIndex(d.orca_version_combo.findData("6.1"))
        i18n.set_language("en_US", persist=False)
        self.assertEqual(d.basis_combo.currentData(), "MP-SVP")
        self.assertIn("Primitives", d.basis_advice.counts.text())
        self.assertNotIn("ECP", d.basis_advice.counts.text())
        self.assertIn("Unsupported", d.basis_advice.warning.text())
        d.basis_advice.search.click()
        d.basis_advice.query.setText("6-31G*")
        self.assertGreater(d.basis_advice.results.count(), 0)
        self.assertIn("No coverage", d.basis_advice.results.item(0).text())
