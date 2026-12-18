"""Analytic spin-pair fixtures. No user calculation data required."""
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np
from PySide6.QtWidgets import QApplication

from .levels_widget import (EH_TO_EV, OrbitalEntry, OrbitalLevelListWidget,
                            format_orbital_energies_table, pair_open_shell_levels)
from .molden import Orbital
from .spin_matching import match_wavefunction


def inverted():
    # Cα and Cβ use the same nonorthogonal AO basis, opposite signs and
    # a permutation. Alpha 3 is occupied, its beta counterpart 8 is empty.
    a = [-12., -11., -10., -9., -8., -1., -.5, .5, 1.]
    b = [-12., -11., -9., -8., -1., -.5, .5, .8, 1.]
    perm = [0, 1, 3, 4, 5, 6, 7, 2, 8]
    basis = np.eye(len(a)) + np.triu(np.full((len(a), len(a)), .32), 1)
    orbitals, entries = [], []
    for spin, levels, occupied in (("Alpha", a, 5), ("Beta", b, 4)):
        for i, value in enumerate(levels):
            coeffs = basis[:, i] if spin == "Alpha" else -basis[:, perm[i]]
            idx = len(orbitals)
            occ = float(i < occupied)
            orbitals.append(Orbital(idx, "", value / EH_TO_EV, occ, spin,
                                    _loader=lambda c=coeffs: c))
            entries.append(OrbitalEntry(idx, i+1, value / EH_TO_EV, occ, spin))
    return SimpleNamespace(orbitals=orbitals, nbf=len(a), is_unrestricted=True), entries


class SpinMatchingTests(unittest.TestCase):
    def test_phases_ao_metric_and_low_somo(self):
        m, _ = inverted()
        result = match_wavefunction(m)
        self.assertEqual(set(result.unpaired), {2})
        self.assertAlmostEqual(result.unpaired[2], 1.)
        self.assertNotIn(2, result.partners)
        self.assertNotIn(16, result.partners)
        self.assertEqual(result.partners[3][0], 11)
        self.assertAlmostEqual(result.partners[3][1], 1.)
        self.assertTrue(all(not o.is_loaded for o in m.orbitals))

    def test_several_somos_and_reversed_spin(self):
        m, _ = inverted()
        m.orbitals[10].occupation = 0.
        self.assertEqual(set(match_wavefunction(m).unpaired), {1, 2})
        for o in m.orbitals:
            o.spin = "Beta" if o.spin == "Alpha" else "Alpha"
        self.assertEqual(set(match_wavefunction(m).unpaired), {1, 2})

    def test_mixed_and_broken_symmetry_states_do_not_assign_by_count(self):
        m, _ = inverted()
        p, q = m.orbitals[2:4]
        u, v = p.transient_coeffs(), q.transient_coeffs()
        p.coeffs, q.coeffs = (u + v) / np.sqrt(2), (u - v) / np.sqrt(2)
        self.assertFalse(match_wavefunction(m).unpaired)
        m, _ = inverted()
        m.orbitals[4].occupation = 0.
        self.assertFalse(match_wavefunction(m).unpaired)
        m.orbitals[5].occupation = 1.
        self.assertFalse(match_wavefunction(m).unpaired)

    def test_invalid_bases_and_fractional_occupations_fall_back(self):
        m, _ = inverted()
        m.orbitals[0].occupation = .5
        self.assertIsNone(match_wavefunction(m))
        m.orbitals[0].occupation = 1.
        m.orbitals[0].coeffs = np.zeros(m.nbf)
        self.assertIsNone(match_wavefunction(m))
        m.orbitals.pop()
        self.assertIsNone(match_wavefunction(m))

    def test_degenerate_and_missing_levels_are_unique_and_ordered(self):
        a = [OrbitalEntry(i, i+1, z / EH_TO_EV, 1.) for i, z in enumerate((-1., -1., -.99, 0.))]
        b = [OrbitalEntry(10+i, i+1, z / EH_TO_EV, 1., "Beta") for i, z in enumerate((-1., -1., 0.))]
        rows = pair_open_shell_levels(a[::-1], b)
        self.assertEqual([(x.index, y.index if y else None) for x, y in rows],
                         [(3, 12), (2, None), (1, 11), (0, 10)])
        b[-1].occupation = 0.
        self.assertFalse(any(x and y and x.index == 3 for x, y in pair_open_shell_levels(a, b)))

    def test_async_alignment_preserves_selection_jump_and_export(self):
        app = QApplication.instance() or QApplication([])
        m, entries = inverted()
        widget = OrbitalLevelListWidget()
        self.addCleanup(widget.close)
        calls = []
        widget.orbitalSelected.connect(calls.append)
        with patch("modules.orbital_viewer.levels_widget.run_in_background") as worker:
            widget.set_entries(entries, wavefunction=m)
        self.assertEqual(widget._summary["candidate_indices"], {2})
        self.assertFalse(widget.jump_to_expr("s"))
        self.assertEqual(widget.orbital_tag(2), "MO3a")
        self.assertTrue(widget.jump_to_expr("4b"))
        worker.call_args.kwargs["on_done"](match_wavefunction(m), None)
        app.processEvents()
        self.assertEqual(calls, [12])
        self.assertEqual(widget.current_orbital_index(), 12)
        self.assertEqual(widget._summary["somo_indices"], {2})
        self.assertEqual(widget._summary["homo_alpha"].index, 4)
        for expand in (False, True, False):
            widget.set_frontier_only(not expand)
            cell = widget._dual_cell_by_idx
            self.assertEqual(cell[4][0], cell[12][0])
            self.assertEqual(cell[3][0], cell[11][0])
            self.assertEqual(cell[5][0], cell[13][0])
            self.assertEqual(widget.table_dual.item(cell[2][0], 1).text(), "")
            self.assertIn("SOMO", widget.table_dual.item(cell[2][0], 0).text())
        widget.set_align_mode("index")
        self.assertEqual(cell[4][0], cell[13][0])
        widget.set_align_mode("auto")
        self.assertEqual(cell[4][0], cell[12][0])
        self.assertTrue(widget.jump_to_expr("s"))
        self.assertFalse(widget.jump_to_expr("sb"))
        self.assertEqual(calls, [12, 2])
        self.assertEqual(widget.orbital_tag(2), "MO3a_SOMO")
        self.assertEqual(format_orbital_energies_table(entries, widget._summary).count("SOMO"), 1)

    def test_deep_somo_survives_collapse_and_degenerate_candidates_are_suppressed(self):
        from .spin_matching import SpinMatch
        app = QApplication.instance() or QApplication([])
        widget = OrbitalLevelListWidget()
        self.addCleanup(widget.close)
        alpha = [OrbitalEntry(i, i+1, i - 30., float(i < 20)) for i in range(24)]
        beta = [OrbitalEntry(i+24, i+1, e.energy_eh, e.occupation, "Beta")
                for i, e in enumerate(alpha[:3] + alpha[4:])]
        widget.set_entries(alpha + beta)
        self.assertEqual(widget._summary["candidate_indices"], {3})
        alpha[3].energy_eh = alpha[2].energy_eh
        widget.set_entries(alpha + beta)
        self.assertFalse(widget._summary["candidate_indices"])
        alpha[3].energy_eh = -27.
        widget._spin_match = SpinMatch({}, {3: .99})
        widget._update_pairs()
        widget.set_frontier_only(True)
        self.assertIn(3, widget._dual_cell_by_idx)
        self.assertTrue(widget.jump_to_expr("s"))
        self.assertTrue(widget._frontier_only)
        app.processEvents()

    def test_late_callback_cannot_relabel_another_document(self):
        app = QApplication.instance() or QApplication([])
        m, entries = inverted()
        widget = OrbitalLevelListWidget()
        self.addCleanup(widget.close)
        with patch("modules.orbital_viewer.levels_widget.run_in_background") as worker:
            widget.set_entries(entries, wavefunction=m)
        widget.set_entries([OrbitalEntry(2, 3, -1., 2.)])
        self.assertTrue(worker.call_args.kwargs["token"].cancelled())
        worker.call_args.kwargs["on_done"](match_wavefunction(m), None)
        app.processEvents()
        self.assertFalse(widget._summary["somo_indices"])
        self.assertFalse(widget.is_unrestricted)
