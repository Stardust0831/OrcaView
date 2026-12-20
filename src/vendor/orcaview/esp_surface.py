"""Projection from density grid indices to Cartesian Å and ESP sample points."""

from __future__ import annotations

import numpy as np
from core import esp
from core.i18n import tr
from core.cancellation import checkpoint
from .grid import Grid
from .isosurface import extract_surface, trilinear
from .colormap import map_esp_range, get_esp_lut, esp_palette


def cube_grid(cube):
    axes = cube.axes * cube.scale
    return Grid(
        origin=cube.origin * cube.scale, step=float(np.linalg.norm(axes[0])), shape=cube.shape, axes=axes
    )


def samples(data, grid, points):
    index = grid.index(points)
    if np.any(index < -1.0e-5) or np.any(index > np.asarray(grid.shape) - 1 + 1.0e-5):
        raise ValueError(tr("电势网格没有覆盖整个表面。"))
    return trilinear(data, grid, points)


def _refine_density_edges(data, points, level):
    """Locate density crossings inside the original marching-cubes edges.

    The outer electron density is nearly exponential. Interpolate log rho
    with a local six-node polynomial, only for positive, monotone stencils.
    Bracket every update and retain linear crossings near extrema or faces.
    """
    result = np.asarray(points, dtype=float).copy()
    if level <= 0:
        return result
    for start in range(0, len(result), 32768):
        checkpoint()
        pts = result[start:start+32768]
        residual = abs(pts - np.rint(pts))
        axis = residual.argmax(axis=1)
        eligible = ((residual > 1.e-6).sum(axis=1) == 1)
        for d in range(3):
            idx = np.flatnonzero(eligible & (axis == d) & (pts[:,d] >= 2)
                                 & (pts[:,d] < data.shape[d]-3))
            if not len(idx):
                continue
            nodes = np.rint(pts[idx]).astype(np.intp)
            base = np.floor(pts[idx,d]).astype(np.intp)
            y = np.empty((6, len(idx)))
            for k in range(6):
                nodes[:,d] = base + k - 2
                y[k] = data[tuple(nodes.T)]
            slope = np.diff(y,axis=0)
            valid = ((y > 0).all(axis=0) & ((slope > 0).all(axis=0) | (slope < 0).all(axis=0))
                     & ((y[2]-level)*(y[3]-level) <= 0))
            if not valid.any():
                continue
            idx, base = idx[valid], base[valid]
            coeff = np.log(y[:,valid]/level)
            x = -coeff[2] / (coeff[3]-coeff[2])
            for n in range(1,6):
                coeff[n:] = np.diff(coeff[n-1:], axis=0)/n
            for _ in range(3):
                v, dv = coeff[-1], 0.
                for k in range(4,-1,-1):
                    dv = dv*(x+2-k) + v
                    v = v*(x+2-k) + coeff[k]
                x = x - v/np.where(abs(dv)>1.e-12,dv,np.inf)
            good = (x>0) & (x<1) & (abs(v)<1.e-5)
            pts[idx[good], d] = base[good] + x[good]
    return result


def density_surface(data, grid, level, *, refine=False):
    """Extract in unit index space. Apply inverse transpose to gradients."""
    if min(grid.shape) < 2 or not np.isfinite(data).all():
        raise ValueError(tr("电子密度网格无效。"))
    if any(np.max(data.take([0, -1], axis=axis)) >= level for axis in range(3)):
        raise ValueError(tr("等值面被网格边界截断，请扩大网格。"))
    unit = Grid(origin=np.zeros(3), step=1.0, shape=grid.shape)
    r = extract_surface(data, unit, level, sign=1)
    if not len(r["faces"]):
        raise ValueError(tr("没有该密度等值面，请核对阈值和单位。"))
    xyz = r["vertices"]
    if refine:
        xyz = _refine_density_edges(data, xyz, level)
    v = grid.world(xyz)
    axes = grid.axes if grid.axes is not None else np.eye(3) * grid.step
    normals = r.get("vert_normals")
    if normals is None:
        parts = []
        for i in range(3):
            checkpoint()
            parts.append(-trilinear(np.gradient(data, axis=i), unit, xyz))
        normals = np.column_stack(parts)
    normals = np.asarray(normals, dtype=float) @ np.linalg.inv(axes).T
    normals /= np.maximum(1.0e-14, np.linalg.norm(normals, axis=1)[:, None])
    faces = r["faces"].copy()
    tri = v[faces]
    reverse = (
        np.einsum(
            "ij,ij->i", np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0]), normals[faces].sum(axis=1)
        )
        < 0
    )
    faces[reverse] = faces[reverse][:, [0, 2, 1]]
    normals = normals.astype("f4")
    r.update(
        vertices=v,
        faces=faces,
        vertex_normals=normals,
        vert_normals=normals,
        normals=normals[faces].reshape(-1, 3),
        density_level=level,
        grid=grid,
    )
    return r


def potential(result, values):
    values = np.asarray(values, dtype=np.float64)
    if len(values) != len(result["vertices"]):
        raise ValueError(tr("电势为空或含无效值。"))
    weights = esp.areas(result["vertices"], result["faces"])
    result.update(esp_values=values, weights=weights, scale_cache={})
    result["colors"] = recolor(result)
    return result


def recolor(result, mode="smart", limits=None, cmap="bwr"):
    key = (mode, tuple(limits or ()))
    cache = result.setdefault("scale_cache", {})
    values = result["esp_values"]
    if key not in cache:
        cache[key] = esp.scale(values, result.get("weights"), mode, limits)
    s = cache[key]
    result.update(scale=s, esp_vmax=max(abs(s.high), abs(s.low)), legend_lut=esp_palette(s, cmap))
    raw = np.full_like(values, (s.minimum + s.maximum) / 2.0) if s.flat else values
    return map_esp_range(raw, s.low, s.high, get_esp_lut(cmap)).astype("f4")


def extrema(result, count=6):
    values = result["esp_values"]
    faces = result["faces"]
    selected = []
    for sign in (1, -1):
        v = values * sign
        best = np.full(len(v), -np.inf)
        for i in range(3):
            for j in (1, 2):
                np.maximum.at(best, faces[:, i], v[faces[:, (i + j) % 3]])
        ids = np.flatnonzero(v > best)
        selected.extend(ids[np.argsort(-v[ids])][:count].tolist())
    return selected


def _promolecular_density_field(grid, coords, radii):
    """光滑前分子电子密度场：单原子在 r=rvdw 处等于 0.001 a.u.，成键处自然融合无硬棱。"""
    axes = [grid.axis(axis) for axis in range(3)]
    decay = 0.28  # Å，控制密度衰减斜率，贴近真实 DFT ρ=0.001 e/bohr³ 轮廓
    pad = 2.2  # Å，超越 rvdw+2.2 Å 处贡献 < 4e-7，可安全截断加速
    field = np.zeros(grid.shape, dtype=np.float32)
    for center, radius in zip(coords, radii):
        checkpoint()
        cutoff = float(radius) + pad
        indices = [
            slice(
                np.searchsorted(values, coord - cutoff), np.searchsorted(values, coord + cutoff, side="right")
            )
            for values, coord in zip(axes, center)
        ]
        if any(seg.start >= seg.stop for seg in indices):
            continue
        x, y, z = np.ix_(*(values[segment] - coord for values, segment, coord in zip(axes, indices, center)))
        r = np.sqrt(x * x + y * y + z * z)
        # 截断指数防止核中心溢出 float32
        expo = np.clip((radius - r) / decay, -30.0, 12.0)
        contrib = (0.001 * np.exp(expo)).astype(np.float32)
        field[tuple(indices)] += contrib
    return field


def approximate_shell(symbols, xyz, quality="fine"):
    from core.elements import lookup
    from .grid import make_grid
    from core.esp import TIERS

    cfg = TIERS[quality]
    radii = np.asarray([lookup(s)["rvdw"] for s in symbols])
    grid = make_grid(
        xyz,
        padding=float(radii.max()) + 3.0,
        min_step=cfg["min_step"],
        max_points=cfg["max_points"],
        target_axis=cfg["target_axis"],
    )
    return density_surface(_promolecular_density_field(grid, xyz, radii), grid, esp.ISO)
