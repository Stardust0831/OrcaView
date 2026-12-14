"""Scientific bounds for transient, nonuniform previews and device scratch."""
import gc
import os
from pathlib import Path
import unittest
from unittest.mock import patch

import numpy as np

from vendor.orcaview.device_budget import DeviceBudget
from vendor.orcaview.grid import Grid
from .basis import make_grid, MOEvaluator
from .molden import parse_molden
from .preview_grid import adapt_preview, PreviewGrid
from .surface import extract_both, extract_surface


class PreviewTests(unittest.TestCase):
    @patch.dict(os.environ, OV_ORBITAL_GPU="0")
    def test_node_values_phase_bounds_and_normals(self):
        folder = Path(__file__).resolve().parents[3] / "tests" / "data"
        for file in ("water.molden", "caffeine.molden"):
            with self.subTest(file=file):
                mol = parse_molden(folder / file)
                evaluator = MOEvaluator(mol)
                grid = make_grid(mol.coords, step=.26)
                preview = adapt_preview(grid, mol.coords)
                self.assertIsInstance(preview, PreviewGrid)
                self.assertLess(preview.size, grid.size)
                indices = np.ix_(*[np.rint((preview.axis(i) - grid.origin[i]) / grid.step).astype(int)
                                   for i in range(3)])
                idx = len(mol.orbitals) // 2
                full = evaluator.values_on_grid(idx, grid)
                coarse = evaluator.values_on_grid(idx, preview)
                np.testing.assert_allclose(coarse, full[indices], atol=1.e-6)
                expected = {s.sign: s for s in extract_both(full, grid, .05)}
                actual = extract_both(coarse, preview, .05)
                self.assertEqual({s.sign for s in actual}, set(expected))
                for surface in actual:
                    ref = expected[surface.sign].vertices
                    for f in (np.min, np.max):
                        np.testing.assert_allclose(f(surface.vertices, axis=0), f(ref, axis=0), atol=.001)
                    np.testing.assert_allclose(np.linalg.norm(surface.vert_normals, axis=1), 1, atol=1e-5)
                with self.assertRaises(ValueError):
                    evaluator.grid_integral(idx, preview)

    def test_far_gap_and_nonuniform_transform(self):
        coords = np.array([[-10., 0., 1.], [10., 0., 1.]])
        base = make_grid(coords, step=.25)
        grid = adapt_preview(base, coords)
        self.assertLess(grid.size, .7 * base.size)
        for i in range(3):
            np.testing.assert_array_equal(grid.axis(i)[[0, -1]], base.axis(i)[[0, -1]])
        points = np.array([[5.5, 3.1, 4.1], [10., 1.5, 12.3]])
        np.testing.assert_allclose(grid.index(grid.world(points)), points)
        x, y, z = np.meshgrid(*(grid.axis(i) for i in range(3)), indexing="ij")
        surface = extract_surface((x + .4 * y).astype(np.float32), grid, .1)
        np.testing.assert_allclose(surface.vertices @ [1, .4, 0], .1, atol=1.e-5)
        self.assertIs(base, adapt_preview(base, []))
        affine = Grid(base.origin, base.step, base.shape, np.eye(3))
        self.assertIs(affine, adapt_preview(affine, coords))

    def test_shared_scratch_limit_resize_and_collection(self):
        budget = DeviceBudget(100)
        a, b = DeviceBudget(), DeviceBudget()
        self.assertTrue(budget.claim(a, 55))
        self.assertFalse(budget.claim(b, 50))
        self.assertFalse(budget.claim(a, 101))
        self.assertEqual(budget.available, 45)
        self.assertTrue(budget.claim(a, 20))
        self.assertTrue(budget.claim(b, 80))
        budget.constrain(50)
        self.assertEqual(budget.available, 0)
        del b
        gc.collect()
        self.assertEqual(budget.available, 30)
        budget.release(a)
        self.assertEqual(budget.available, 50)
