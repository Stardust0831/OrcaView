# -*- coding: utf-8 -*-
"""vendor.orcaview.grid —— 固定物理步长正交网格（density_viewer / orbital_viewer 共用）。

设计原则（2026-11-25 老板勘误）：
- 网格精细度必须按「物理步长（Å）」定义，而不是把整个分子硬塞进固定总点数！
- 这样小分子（水）和大分子（紫杉醇等）在相同档位下拥有完全一致的物理分辨率（Å/格点），
  不再出现大分子等值面严重粗糙的现象；仅保留极高的防内存溢出安全上限（4500 万格点）。
"""
from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np


@dataclass
class Grid:
    origin: np.ndarray
    step: float
    shape: tuple[int, int, int]
    axes: np.ndarray | None = None  # 可选 3×3 各向异性步长矩阵（行=各轴向量 Å，用于 .cube）

    @property
    def size(self) -> int:
        return self.shape[0] * self.shape[1] * self.shape[2]

    def axis(self, i: int) -> np.ndarray:
        st = float(self.axes[i, i]) if self.axes is not None else self.step
        return self.origin[i] + np.arange(self.shape[i]) * st

    def world(self, idx: np.ndarray) -> np.ndarray:
        """网格下标坐标 (N,3) → 世界坐标 Å（同时支持等距与 .cube 各向异性晶胞）。"""
        idx = np.asarray(idx, dtype=np.float64)
        if self.axes is not None:
            return self.origin + idx @ self.axes
        return self.origin + idx * self.step

    def index(self, world: np.ndarray) -> np.ndarray:
        """世界坐标 Å (N,3) → 网格连续下标（可做三线性插值）。"""
        delta = np.asarray(world, dtype=np.float64) - self.origin
        if self.axes is not None:
            return delta @ np.linalg.inv(self.axes)
        return delta / self.step


# Orbital spacing in Å. Bound the number of voxels before allocating a field.
GRID_QUALITY = {
    key: dict(step=step, min_step=step, max_points=limit, target_axis=0)
    for key, step, limit in (
        ("low", 0.16, 4_000_000),
        ("medium", 0.08, 18_000_000),
        ("high", 0.05, 36_000_000),
        ("ultra_high", 0.035, 64_000_000),
    )
}
_LEGACY_QUALITY = {"standard": "low", "fine": "medium", "ultra": "high", "extreme": "ultra_high"}


def orbital_quality(key: str) -> str:
    key = _LEGACY_QUALITY.get(key, key)
    return key if key in GRID_QUALITY else "medium"


def make_grid(atoms_xyz: np.ndarray, padding: float = 3.0,
              max_points: int | None = None, min_step: float = 0.18,
              target_axis: int = 0, quality: str | None = None,
              step: float | None = None) -> Grid:
    """按固定物理步长（Å）为分子包围盒 + 边距建网格；超体素软上限时按立方根平滑放大步长。"""
    if quality in GRID_QUALITY or quality in _LEGACY_QUALITY:
        q = GRID_QUALITY[orbital_quality(quality)]
        if step is None:
            step = float(q["step"])
        if max_points is None:
            max_points = int(q["max_points"])
        target_axis = int(q.get("target_axis", 0))
    else:
        if max_points is None:
            max_points = 400_000

    atoms_xyz = np.asarray(atoms_xyz, dtype=np.float64)
    if len(atoms_xyz) == 0:
        raise ValueError("没有原子，无法建立网格")
    lo = atoms_xyz.min(axis=0) - padding
    hi = atoms_xyz.max(axis=0) + padding
    extent = float((hi - lo).max())

    if step is None:
        if target_axis > 0:
            step = max(float(min_step), extent / float(target_axis))
        else:
            step = float(min_step)

    shape = tuple(max(2, int(math.ceil((hi[i] - lo[i]) / step)) + 1)
                  for i in range(3))
    raw_size = shape[0] * shape[1] * shape[2]
    if raw_size > max_points:
        step *= (raw_size / float(max_points)) ** (1.0 / 3.0)
        while True:
            shape = tuple(max(2, int(math.ceil((hi[i] - lo[i]) / step)) + 1)
                          for i in range(3))
            if shape[0] * shape[1] * shape[2] <= max_points:
                break
            step *= 1.03
    return Grid(origin=lo, step=float(step), shape=shape)
