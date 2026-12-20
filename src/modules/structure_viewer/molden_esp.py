"""Evaluate a Molden density and its electrostatic potential in process."""

from __future__ import annotations

from dataclasses import dataclass
import math
from .field_cache import cache, digest
from pathlib import Path

import numpy as np

from core import esp, wave
from core.cancellation import checkpoint
from core.elements import lookup
from core.i18n import tr
from core.molden import parse_molden, _detect_encoding
from vendor.orcaview.esp_surface import density_surface, potential
from vendor.orcaview.gaussian_field import GaussianField, accelerated
from vendor.orcaview.grid import make_grid


@dataclass(frozen=True)
class Calculation:
    path: str
    revision: tuple
    net: int
    electrons: float
    field: GaussianField
    fingerprint: bytes

    def verify(self):
        if _stamp(self.path) != self.revision or digest(self.path) != self.fingerprint:
            raise ValueError(wave.message("changed"))


def _effective_charges(path, m):
    """Read explicit ECP charges. Never infer a per-atom core from total charge."""
    error = tr("无法核对 Molden 电子数或净电荷。")
    z = np.array([a.atomic_number for a in m.atoms], dtype=float)
    seen = set()
    with open(path, encoding=_detect_encoding(Path(path)), errors="replace") as stream:
        pseudo = False
        for line in stream:
            text = line.strip()
            if text.startswith("["):
                name = text.split("]", 1)[0].lower()
                if name == "[mo":
                    break
                pseudo = name == "[pseudo"
            elif pseudo and text:
                try:
                    label, index, eff = text.split()[:3]
                    i = int(index) - 1
                    q = float(eff)
                    if (not 0 <= i < len(z) or i in seen or label.title() != m.atoms[i].symbol.title()
                            or not q.is_integer() or not 0 < q <= z[i]):
                        raise ValueError
                except (ValueError, OverflowError):
                    raise ValueError(error) from None
                z[i] = q
                seen.add(i)
    if any(not 0 < value <= lookup(atom.symbol)["z"] for atom, value in zip(m.atoms, z)):
        raise ValueError(error)
    return z


def _stamp(path):
    try:
        s = Path(path).stat()
    except OSError:
        raise ValueError(wave.message("changed")) from None
    return (s.st_size, s.st_mtime_ns)


def inspect_input(path, symbols, xyz, request, checked=None):
    if not path or not Path(path).is_file():
        raise ValueError(tr("未找到同名 Molden 文件，请手动选择。"))
    revision = _stamp(path)
    if request.molden_stamp and request.molden_stamp != revision:
        raise ValueError(wave.message("changed"))
    fingerprint = digest(path)
    key = (str(Path(path).resolve()), revision, fingerprint)
    inputs = cache.get(("wave", key))
    if inputs is None:
        m = parse_molden(path, field_mode=True)
        charges = _effective_charges(path, m)
        if _stamp(path) != revision or digest(path) != fingerprint:
            raise ValueError(wave.message("changed"))
        # Cost includes coefficient storage and lazy span metadata.
        cache.put(("wave", key), (m, charges), sum(
            (o.coeffs.nbytes if o.is_loaded else 0)+1280 for o in m.orbitals) + 1024*len(m.shells))
    else:
        m, charges = inputs
    if (
        m.symbols != list(symbols)
        or m.coords.shape != xyz.shape
        or not np.allclose(m.coords, xyz, atol=0.003, rtol=0)
    ):
        raise ValueError(tr("Molden 中的原子顺序或坐标与当前结构不符。"))
    if not m.complete or not m.orbitals or not m.shells:
        raise ValueError(tr("Molden 文件缺少完整的轨道、占据数或基组。"))
    channels = {"a": [], "b": []}
    for orbital in m.orbitals:
        spin = orbital.spin.strip().lower()
        if (
            spin not in ("alpha", "beta")
            or not math.isfinite(orbital.energy)
            or not 0 <= orbital.occupation <= 2.000001
        ):
            raise ValueError(tr("请核对 Molden 轨道占据数和自旋。"))
        channels[spin[0]].append(orbital)
    if channels["b"] and any(o.occupation > 1.000001 for o in m.orbitals):
        raise ValueError(tr("请核对 Molden 轨道占据数和自旋。"))
    if request.orbitals:
        seen = set()
        for ch, number, energy, occupation in request.orbitals:
            seen.add(ch)
            if not 0 <= number < len(channels[ch]):
                raise ValueError(wave.message("mismatch"))
            mo = channels[ch][number]
            if abs(mo.energy - energy) > 2.0e-5 or abs(mo.occupation - occupation) > 1.0e-4:
                raise ValueError(wave.message("mismatch"))
        if seen != {c for c, entries in channels.items() if entries}:
            raise ValueError(wave.message("mismatch"))
    electrons = math.fsum(o.occupation for o in m.orbitals)
    if electrons <= 0:
        raise ValueError(tr("请核对 Molden 轨道占据数和自旋。"))
    if _stamp(path) != revision:
        raise ValueError(wave.message("changed"))
    checkpoint()
    if checked:
        checked()
    q = charges.sum() - electrons
    if abs(round(q) - q) > 0.003 or request.net is not None and abs(request.net - q) > 0.003:
        raise ValueError(tr("净电荷与任务记录不符。"))
    field_key = ("model",key,accelerated())
    field = cache.get(field_key)
    if field is None:
        # The native representation has already contracted the density matrix
        # into Gaussian products. Retaining a second dense matrix wastes RAM.
        field = GaussianField(m,m.coords/esp.BOHR,charges)
        if _stamp(path)!=revision:
            raise ValueError(wave.message("changed"))
        cache.put(field_key, field, field.nbytes)
    calc = Calculation(str(path), revision, round(q), electrons, field, fingerprint)
    return calc


def build(symbols, xyz, quality, request, *, checked=None):
    from .esp_field import stamp

    calc = inspect_input(request.molden, symbols, xyz, request, checked)
    tier = esp.TIERS[quality]
    base = (calc.fingerprint, accelerated(), tuple(symbols), xyz.tobytes(), quality)
    for padding in (3.3, 5.0, 8.0):
        grid = make_grid(xyz, padding=padding, min_step=tier["min_step"], max_points=tier["max_points"])
        floor = min(0.0005,request.level)
        grid_key = (base, tuple(grid.origin), grid.step, grid.shape, floor)
        density = cache.get(("rho",grid_key))
        if density is None:
            density = calc.field.grid(grid.origin/esp.BOHR, grid.step/esp.BOHR, grid.shape, threshold=floor)
            density.setflags(write=False)
            cache.put(("rho",grid_key),density,density.nbytes)
        if all(np.max(density.take([0, -1], axis=i)) < request.level for i in range(3)):
            break
    surface_key = ("surface",grid_key,request.level,request.gpu)
    saved = cache.get(surface_key)
    if saved is None:
        result = density_surface(density, grid, request.level, refine=True)
        checkpoint()
        points = result["vertices"] / esp.BOHR
        if request.gpu:
            from vendor.orcaview.field_gpu import checked_esp
            values, backend = checked_esp(calc.field, points, adaptive=True)
        else:
            values = calc.field.esp(points)
            backend = "avx2" if accelerated() else "scalar"
        result["backend"] = backend
        potential(result, values)
        cache.put(surface_key,dict(result), sum(v.nbytes for v in result.values() if isinstance(v,np.ndarray)))
    else:
        result = dict(saved)
    result["scale_cache"] = dict(result.get("scale_cache",{}))
    calc.verify()
    result.update(
        role="molden", esp_source="Molden", request=request, net=calc.net,
        real_density=True, tool_version="", molden_calc=calc, field=None, quantum=None,
        point_charges=None, symbols=list(symbols), coords=xyz.copy(), source=calc.path,
        revisions=(stamp(calc.path),), step=grid.step, cube_path=None,
    )
    return result


def fill_grid(result, fill):
    calc = result["molden_calc"]
    calc.verify()
    fill(lambda points: calc.field.esp(points / esp.BOHR))
    calc.verify()
