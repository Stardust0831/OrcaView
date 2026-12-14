"""CPU-only failure handling, plus numerical checks when an OpenCL GPU exists."""
import os
from pathlib import Path
import unittest
from unittest.mock import patch

import numpy as np

from . import gpu
from .basis import MOEvaluator, make_grid
from .molden import parse_molden, BOHR_TO_ANG
from .surface import extract_both


class GPUBackendTests(unittest.TestCase):
    @patch.dict(os.environ, OV_ORBITAL_GPU="0")
    def test_disabled_does_not_initialize(self):
        with patch.object(gpu, "_device") as device:
            self.assertIsNone(gpu.evaluate(None, None, (), 2))
            self.assertIsNone(gpu.surfaces(None, None, .1))
            device.assert_not_called()

    @patch.dict(os.environ, OV_ORBITAL_GPU="1")
    def test_over_budget_and_unsupported_fall_back(self):
        with patch.object(gpu, "_run_grid", side_effect=gpu.Unavailable()):
            self.assertIsNone(gpu.evaluate([], [], (5, 5, 5), 1))
        self.assertIsNone(gpu._run_grid([], [], (5, 5, 5), 9))

    @patch.dict(os.environ, OV_ORBITAL_GPU="1")
    def test_grid_and_phase_geometry(self):
        try:
            gpu._device()
        except gpu.Unavailable:
            self.skipTest("OpenCL GPU unavailable")
        folder = Path(__file__).resolve().parents[3] / "tests" / "data"
        for file in ["water_def2tzvpp.molden", "caffeine.molden"]:
            molecule = parse_molden(folder / file)
            evaluator = MOEvaluator(molecule)
            grid = make_grid(molecule.coords, quality="medium")
            axes = [grid.axis(i)/BOHR_TO_ANG for i in range(3)]
            indices = [2, 3, 4, 5]
            coef = np.column_stack([molecule.orbitals[i].coeffs for i in indices])
            tasks = evaluator._prepare_shell_tasks(coef, grid)
            values = gpu._run_grid(axes, tasks, grid.shape, len(indices))
            self.assertIsNotNone(values)
            with patch.dict(os.environ, OV_ORBITAL_GPU="0"):
                cpu = evaluator.values_on_grid_batch(indices, grid)
                reference = extract_both(cpu[4], grid, .05)
            np.testing.assert_allclose(values, np.stack(list(cpu.values())), atol=1.e-5, rtol=1.e-5)
            single = evaluator.values_on_grid(4, grid)
            np.testing.assert_allclose(single, cpu[4], atol=1.e-5, rtol=1.e-5)
            pair = gpu.surfaces(cpu[4], grid, .05)
            self.assertIsNotNone(pair)
            self.assertEqual(len(pair), len(reference))
            for mesh in pair:
                other = next(s for s in reference if s.sign == mesh["sign"])
                self.assertEqual(mesh["faces"].shape, other.faces.shape)
                self.assertEqual(mesh["vertices"].shape, other.vertices.shape)
                self.assertTrue(np.isfinite(mesh["vert_normals"]).all())
                np.testing.assert_allclose(mesh["vertices"].min(0), other.vertices.min(0), atol=1.e-4)
