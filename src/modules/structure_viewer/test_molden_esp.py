"""Small isolated wavefunctions. No program discovery or live external processes."""

from __future__ import annotations

from dataclasses import replace
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np

from core.molden import parse_molden
from core.esp import BOHR
from . import molden_esp as evaluator
from .esp_field import Request, build, export


class MoldenFieldTests(unittest.TestCase):
    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        sample = Path(__file__).resolve().parents[3] / "tests/data/water_631g_star.molden"
        self.source = self.folder / "water sample.molden.input"
        self.source.write_bytes(sample.read_bytes())
        self.wave = parse_molden(self.source)
        self.req = Request(mode="molden", molden=str(self.source), net=0)

    def test_missing_mismatched_geometry_or_orbitals(self):
        m = self.wave
        inspect = evaluator.inspect_input
        with self.assertRaises(ValueError):
            inspect("", m.symbols, m.coords, self.req)
        with self.assertRaises(ValueError):
            inspect(self.source, m.symbols, m.coords + 0.04, self.req)
        with self.assertRaises(ValueError):
            inspect(self.source, m.symbols, m.coords, replace(self.req, orbitals=(("a", 0, 2.0, 2.0),)))
        with self.assertRaises(ValueError):
            inspect(self.source, m.symbols, m.coords, replace(self.req, molden_stamp=(0, 0)))

    def test_field_and_export_never_launch_a_program(self):
        from core.volume import parse_cube
        m = self.wave
        checked = []
        with patch("subprocess.Popen", side_effect=AssertionError("unexpected external program")):
            r = build(m.symbols, m.coords, "coarse", {}, None, self.req, checked=lambda: checked.append(1))
            self.assertEqual(checked, [1])
            self.assertEqual(r["role"], "molden")
            self.assertTrue(r["real_density"])
            self.assertIsNone(r["point_charges"])
            calc = r["molden_calc"]
            self.assertAlmostEqual(calc.field.integral, 10, places=6)
            np.testing.assert_allclose(r["esp_values"], calc.field.esp(r["vertices"]/BOHR), atol=1e-12)
            self.assertLess(r["esp_values"].min(), -0.01)
            self.assertGreater(r["esp_values"].max(), 0.01)
            out = self.folder / "esp.cube"
            export(r, out)
            cube = parse_cube(out)
            self.assertEqual(cube.shape, r["grid"].shape)
            idx = np.array([[3, 7, 11], [6, 4, 3]])
            v = calc.field.esp(r["grid"].world(idx)/BOHR)
            np.testing.assert_allclose(cube.datasets[0][tuple(idx.T)], v, atol=1.e-7)
            self.source.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                export(r, self.folder / "invalid.cube")
            self.assertFalse((self.folder / "invalid.cube").exists())

    def _single(self, pseudo="", coeff="1.0", orbitals=None):
        text = ("[Molden Format]\n[Atoms] AU\nH 1 1 0 0 0\n" + pseudo
                + "[GTO]\n1 0\ns 1 1.0\n0.65 1.0\n[MO]\n")
        for spin, occ in orbitals or [("Alpha", 1)]:
            text += f"Sym= 1\nEne= -0.5\nSpin= {spin}\nOccup= {occ}\n1 {coeff}\n"
        self.source.write_text(text)
        return evaluator.inspect_input(self.source, ["H"], np.zeros((1,3)), self.req)

    def test_exact_gaussian_near_nucleus_and_in_far_field(self):
        from math import erf
        g = self._single(orbitals=[("Alpha", .625), ("Beta", .375)]).field
        r = np.r_[.0001, .12, .6, 1., np.sqrt(65/1.3) + np.array([-1e-6, 0, 1e-6]), 100.]
        points = np.zeros((len(r),3))
        points[:, 0] = r
        expected = [(1 - erf(x * np.sqrt(1.3))) / x for x in r]
        np.testing.assert_allclose(g.esp(points), expected, atol=3.e-12, rtol=1.e-13)
        with self.assertRaises(ValueError):
            g.esp(np.zeros((1, 3)))
        rho = g.grid(np.zeros(3), .2, (8,8,8))
        self.assertAlmostEqual(rho[2,3,5], (1.3/np.pi)**1.5 * np.exp(-1.3*.04*38), places=7)

    def test_band_filter_keeps_disconnected_islands_and_surface_halo(self):
        # Two separated s functions. Neither centre is at the box centre.
        self.source.write_text(
            "[Molden Format]\n[Atoms] AU\nH 1 1 -8 0 0\nH 2 1 8 0 0\n"
            "[GTO]\n1 0\ns 1 1.0\n0.65 1.0\n\n2 0\ns 1 1.0\n0.65 1.0\n"
            "[MO]\nSym= 1\nEne= -0.5\nSpin= Alpha\nOccup= 1\n1 1\n2 0\n"
            "Sym= 1\nEne= -0.5\nSpin= Alpha\nOccup= 1\n1 0\n2 1\n")
        field = evaluator.inspect_input(self.source, ["H","H"], np.array([[-8,0,0],[8,0,0]])*BOHR, self.req).field
        args = (np.array([-16., -8., -8.]), .25, (128, 64, 64))
        full = field.grid(*args)
        band = field.grid(*args, threshold=.0005)
        mask = full >= .001
        self.assertTrue(mask[:64].any() and mask[64:].any())
        np.testing.assert_array_equal(mask, band >= .001)
        for axis in range(3):
            mask |= np.roll(mask, 1, axis) | np.roll(mask, -1, axis)
        np.testing.assert_allclose(full[mask], band[mask], atol=1.e-12)

    def test_normalization_charge_and_input_fail_closed(self):
        for kw in (dict(coeff="1.13"), dict(coeff="nan"), dict(pseudo="[Pseudo]\nH 1 3\n"),
                   dict(orbitals=[("Alpha", 1), ("Beta", 1)])):
            with self.subTest(kw=kw), self.assertRaises(ValueError):
                self._single(**kw)
        m = self.wave
        with self.assertRaises(ValueError):
            build(m.symbols, m.coords, "fine", {"nbo": [-.8,.4,.4]}, None, self.req)

    def test_orca_ecp_and_higher_angular_momenta(self):
        # H-like effective nucleus with a single normalized Cartesian primitive.
        coef = (2/np.pi)**.75
        for label, count, scale in (("s",1,1),("d",5,4),("f",7,8),("g",9,16/np.sqrt(3))):
            text = ("[Molden Format]\n[Title]\nORCA\n[Atoms] AU\nLi 1 3 0 0 0\n"
                    "[Pseudo]\nLi 1 1\n[GTO]\n1 0\n"
                    f"{label} 1 1.0\n1 {coef*scale:.16g}\n[5D]\n[7F]\n[9G]\n[MO]\n"
                    f"Sym= 1\nEne= -0.1\nSpin= Alpha\nOccup= 1\n{count} 1.0\n")
            self.source.write_text(text)
            c = evaluator.inspect_input(self.source, ["Li"], np.zeros((1,3)), self.req)
            self.assertEqual(c.net, 0)
            self.assertAlmostEqual(c.field.integral, 1, places=9)
            self.assertTrue(np.isfinite(c.field.esp([[.2,.4,.8]])).all())

    def test_light_and_heavy_shell_density_agrees_with_direct_ao_product(self):
        from vendor.orcaview.gaussian_field import _contract
        file = Path(__file__).resolve().parents[3] / "tests/data/water_def2tzvpp.molden"
        w = parse_molden(file, field_mode=True)
        c = evaluator.inspect_input(file, w.symbols, w.coords, replace(self.req, molden=str(file)))
        sh, D, primitives, powers = _contract(w)
        grid = c.field.grid(np.full(3, -1.), .21, (14,14,14))
        ids = np.array([[4,6,5], [6,1,0], [8,12,13]])
        basis = np.empty((len(ids), len(powers)))
        for atom, _, j, n, i, k in sh:
            a = primitives[i:i+k]
            r = ids*.21 - 1 - w.coords[atom]/BOHR
            radial = np.exp(-np.sum(r*r, axis=1)[:,None]*a[:,0]) @ a[:,1]
            basis[:,j:j+n] = radial[:,None]*np.prod(r[:,None,:]**powers[j:j+n], axis=2)
        np.testing.assert_allclose(grid[tuple(ids.T)], np.sum((basis @ D)*basis,axis=1), rtol=2e-6)
        # Even the fast mesh should land close to the requested density.
        surface = evaluator.build(w.symbols, w.coords, "coarse", replace(self.req, molden=str(file)))
        pts = surface["vertices"][::5] / BOHR
        basis = np.empty((len(pts), len(powers)))
        for atom, _, j, n, i, k in sh:
            a = primitives[i:i+k]
            delta = pts - w.coords[atom]/BOHR
            radial = np.exp(-np.sum(delta*delta, axis=1)[:,None]*a[:,0]) @ a[:,1]
            basis[:,j:j+n] = radial[:,None]*np.prod(delta[:,None,:]**powers[j:j+n], axis=2)
        errors = abs(np.sum((basis @ D)*basis,axis=1) - .001)
        self.assertLess(errors.mean(), 1.e-6)
        from core.cancellation import cancellation_scope, CancelledError
        cancelled = [False]
        with self.assertRaises(CancelledError), cancellation_scope(lambda: cancelled[0]):
            cancelled[0] = True
            c.field.grid(np.zeros(3), .2, (60,60,60))

    def test_cache_reuses_only_valid_layers(self):
        import os
        from .field_cache import cache, FieldCache
        cache.clear()
        self.addCleanup(cache.clear)
        m = self.wave
        r = evaluator.build(m.symbols, m.coords, "coarse", self.req)
        r["_mark"] = 7
        with patch.object(evaluator.GaussianField, "grid", side_effect=AssertionError), \
                patch.object(evaluator,"parse_molden",side_effect=AssertionError):
            with patch.object(evaluator.GaussianField, "esp", side_effect=AssertionError):
                other = evaluator.build(m.symbols, m.coords, "coarse", self.req)
            self.assertNotIn("_mark",other)
            self.assertIs(other["vertices"],r["vertices"])
            changed = evaluator.build(m.symbols,m.coords,"coarse",replace(self.req,level=.002))
            self.assertNotEqual(len(other["vertices"]),len(changed["vertices"]))
            with self.assertRaises(ValueError):
                evaluator.build(m.symbols,m.coords+0.2,"coarse",self.req)
            with self.assertRaises(ValueError):
                evaluator.build(m.symbols,m.coords,"coarse",replace(self.req,net=1))
        st=self.source.stat()
        data=self.source.read_bytes()
        self.source.write_bytes(data.replace(b"Occup= 2.",b"Occup= 1.",1))
        os.utime(self.source,ns=(st.st_atime_ns,st.st_mtime_ns))
        self.assertNotEqual(self.source.read_bytes(), data)
        with self.assertRaises(ValueError):
            evaluator.build(m.symbols,m.coords,"coarse",self.req)
        with self.assertRaises(ValueError):
            export(r,self.folder/"esp.cube")
        tiny=FieldCache(2300)
        for index in range(5):
            tiny.put(index,index,100)
        self.assertIsNone(tiny.get(2))
        self.assertEqual(tiny.get(4),4)
        self.assertLessEqual(tiny.bytes,tiny.limit)

    def test_cpu_reference_and_gpu_fallback(self):
        import os
        from vendor.orcaview import field_gpu
        m=self.wave
        p=np.random.default_rng(42).normal(size=(37,3))
        model=evaluator.inspect_input(self.source,m.symbols,m.coords,self.req)
        a=model.field.esp(p)
        with patch.dict(os.environ,OV_ESP_SCALAR="1"):
            ref=evaluator.inspect_input(self.source,m.symbols,m.coords,self.req)
            np.testing.assert_allclose(a,ref.field.esp(p),rtol=1.e-11,atol=1.e-11)
        with patch.object(field_gpu,"_runtime",return_value=None):
            v,status=field_gpu.checked_esp(model.field,p)
            self.assertEqual(status,"fallback")
            np.testing.assert_array_equal(a,v)
        with patch.object(field_gpu,"_runtime") as rt:
            rt.return_value.run.side_effect=lambda field,pts,out: out.fill(777.)
            v,status=field_gpu.checked_esp(model.field,p)
            self.assertEqual(status,"fallback")
            np.testing.assert_array_equal(a,v)
