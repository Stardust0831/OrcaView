# -*- coding: utf-8 -*-
"""modules.symmetry_analyzer.constraint —— 点群对称性约束与对称轨道联动数学引擎。

提供对标 GaussView 6 Point Group Symmetry 的纯 NumPy 群论计算能力（零 UI、零跨模块依赖）：
- `symmetry_elements_summary(pg)`：返回群阶与对称元素摘要；
- `build_symmetry_frame(symbols, coords, target_pg, tolerance)`：构建包含对称中心、主轴、
  群操作矩阵、原子置换与等价轨道划分的 `SymmetryFrame`；
- `constrain_coords_edit(frame, old_coords, new_coords, moved_indices)`：基于稳定子陪集投影
  （Stabilizer-Coset Pullback）精确保持目标点群，同时忠实保留用户编辑幅度并联动等价原子；
- `orbit_closure(frame, indices)`：返回选中原子在目标点群下的完整等价轨道闭包（用于改元素/删原子）；
- `symmetry_images_for_additions(...)`：为新放置的原子/基团生成去重后的完整对称等价副本；
- `SymmetryConstraintSession`：面向主窗口与编辑器的无跨模块依赖状态控制器。
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass

import numpy as np

from core.i18n import tr


_SUB_MAP = str.maketrans("0123456789vhdi∞", "₀₁₂₃₄₅₆₇₈₉ᵥₕ_ᵢ∞")


def _sub(text: str) -> str:
    return text.replace("d", "ᵈ").translate(_SUB_MAP).replace("ᵈ", "d")


def symmetry_elements_summary(pg: str) -> str:
    """返回简洁规范的点群阶数与主要对称元素摘要。"""
    if not pg or pg in ("—", "…"):
        return ""
    if pg == "C1":
        return tr("h = 1 · 无对称约束")
    if pg == "Ci":
        return "h = 2 · E, i"
    if pg == "Cs":
        return "h = 2 · E, σ"
    if pg == "Kh":
        return tr("∞ · 球对称")
    if pg in ("C∞v", "Cinfv"):
        return "∞ · C∞, ∞σv"
    if pg in ("D∞h", "Dinfh"):
        return "∞ · C∞, ∞C2, i, σh"
    if pg in ("T", "Th", "O", "I", "Ih"):
        return {
            "T": "h = 12 · E, 8C3, 3C2",
            "Th": "h = 24 · E, 8C3, 3C2, i, 3σ",
            "O": "h = 24 · E, 8C3, 6C4, 9C2",
            "I": "h = 60 · E, 24C5, 20C3, 15C2",
            "Ih": "h = 120 · 24C5, 20C3, 15C2, i, 15σ",
        }[pg]
    if pg == "Td":
        return "h = 24 · E, 8C3, 3C2, 6S4, 6σd"
    if pg == "Oh":
        return "h = 48 · E, 8C3, 6C4, 9C2, i, 9σ"
    ms = re.fullmatch(r"S(\d+)", pg)
    if ms:
        n = int(ms.group(1))
        return f"h = {n} · E, S{n}"
    m = re.fullmatch(r"([CD])(\d+)([vhd]?)", pg)
    if not m:
        return pg
    fam, n_str, suf = m.group(1), m.group(2), m.group(3)
    n = int(n_str)
    if fam == "C":
        if suf == "":
            return f"h = {n} · E, C{n}"
        if suf == "v":
            return f"h = {2 * n} · E, C{n}, {n}σv"
        if suf == "h":
            inv = ", i" if n % 2 == 0 else ""
            return f"h = {2 * n} · E, C{n}, σh{inv}"
    else:
        if suf == "":
            return f"h = {2 * n} · E, C{n}, {n}C2"
        if suf == "h":
            inv = ", i" if n % 2 == 0 else ""
            return f"h = {4 * n} · E, C{n}, {n}C2, σh, {n}σv{inv}"
        if suf == "d":
            inv = ", i" if n % 2 == 1 else ""
            return f"h = {4 * n} · E, C{n}, {n}C2, {n}σd{inv}"
    return pg


@dataclass
class SymmetryFrame:
    """分子在特定点群下的精确对称参考架与等价原子轨道。"""

    point_group: str
    com: np.ndarray
    principal_axis: np.ndarray
    secondary_axis: np.ndarray
    ops: list[np.ndarray]
    perms: list[np.ndarray]
    orbits: list[list[int]]
    atom_orbit: list[int]
    tolerance: float


def _build_orbits(n_atoms: int, perms: list[np.ndarray]) -> tuple[list[list[int]], list[int]]:
    visited = [False] * n_atoms
    orbits: list[list[int]] = []
    atom_orbit = [-1] * n_atoms
    for i in range(n_atoms):
        if visited[i]:
            continue
        orbit_set = {int(p[i]) for p in perms}
        orbit_list = sorted(orbit_set)
        oid = len(orbits)
        orbits.append(orbit_list)
        for idx in orbit_list:
            visited[idx] = True
            atom_orbit[idx] = oid
    return orbits, atom_orbit


def frame_from_fit(parent, target_pg, fit) -> SymmetryFrame:
    orbits, atom_orbit = _build_orbits(len(fit.positions), fit.perms)
    return SymmetryFrame(target_pg, parent.com.copy(), fit.axis.copy(), fit.secondary.copy(),
                         fit.ops, fit.perms, orbits, atom_orbit, parent.tolerance)


def build_symmetry_frame(
    symbols: list[str],
    coords: np.ndarray,
    target_pg: str,
    tolerance: float = 0.05,
) -> SymmetryFrame | None:
    """只按用户选定的容差建架。较松的候选不能直接用于编辑。"""
    from . import _fit_target, detect_point_group

    pts = np.asarray(coords, dtype=np.float64).reshape(-1, 3)
    if len(pts) != len(symbols) or not np.isfinite(pts).all():
        return None
    if target_pg == "C1":
        n = len(pts)
        return SymmetryFrame("C1", pts.mean(axis=0) if n else np.zeros(3), np.eye(3)[2], np.eye(3)[0],
                             [np.eye(3)], [np.arange(n)], [[i] for i in range(n)], list(range(n)), tolerance)
    if not len(symbols):
        return None
    parent = detect_point_group(symbols, pts, tolerance=tolerance)
    fit = _fit_target(symbols, pts, parent, target_pg)
    return frame_from_fit(parent, target_pg, fit) if fit is not None else None


def _matches_frame(frame, symbols, pts, tolerance):
    """保留既有空间轴及等价关系。原子数相同也必须逐项验证。"""
    if frame is None or len(symbols) != len(frame.atom_orbit) or not symbols:
        return False
    rel = np.asarray(pts) - frame.com
    if rel.shape != (len(symbols), 3) or not np.isfinite(rel).all():
        return False
    labels = np.asarray(symbols)
    for op, perm in zip(frame.ops, frame.perms):
        if not np.array_equal(labels[perm], labels):
            return False
        if np.linalg.norm(rel @ op.T - rel[perm], axis=1).max() > max(1e-9, tolerance):
            return False
    return True


def _remap_frame(frame, symbols, pts):
    """仅重建同一空间参考系中的原子置换，防止拓扑变化时跳到另一根等价轴。"""
    from . import _element_groups, _is_linear, _projection

    if not symbols or not np.isfinite(pts).all():
        return None
    rel = np.asarray(pts) - frame.com
    perms = []
    projected = _projection(_element_groups(symbols), rel, frame.ops, 1e-6, permutations_out=perms)
    if projected is None:
        return None
    if frame.point_group in ("C∞v", "D∞h") and not _is_linear(rel, frame.principal_axis, 1e-6):
        return None
    orbits, atom_orbit = _build_orbits(len(pts), perms)
    return SymmetryFrame(frame.point_group, frame.com, frame.principal_axis, frame.secondary_axis,
                         frame.ops, perms, orbits, atom_orbit, frame.tolerance)


def _detect_rigid_transform(
    old: np.ndarray,
    new: np.ndarray,
    *,
    tol: float = 1e-6,
) -> tuple[np.ndarray, np.ndarray, np.ndarray] | None:
    """若 `new` 是 `old` 的精确刚体变换（x' = R (x - c_old) + c_new，det(R)=+1），返回 (R, c_old, c_new)。"""
    n = len(old)
    if n < 2:
        return None
    c_old = old.mean(axis=0)
    c_new = new.mean(axis=0)
    P = old - c_old
    Q = new - c_new
    # 纯平移快速通道
    if float(np.linalg.norm(P - Q, axis=1).max()) < tol:
        return np.eye(3, dtype=np.float64), c_old, c_new

    # 校验成对距离尺度是否保持（必要条件，O(n) 检查到重心半径）
    r_old = np.linalg.norm(P, axis=1)
    r_new = np.linalg.norm(Q, axis=1)
    if float(np.max(np.abs(r_old - r_new))) > tol:
        return None

    # 线性/双原子构型（矩阵秩 = 1）：构造将旧主方向旋至新主方向的最小旋转
    if n == 2 or float(np.linalg.matrix_rank(P, tol=1e-7)) < 2:
        idx = int(np.argmax(r_old))
        if r_old[idx] < 1e-9 or r_new[idx] < 1e-9:
            return None
        u = P[idx] / r_old[idx]
        v = Q[idx] / r_new[idx]
        c = float(np.clip(np.dot(u, v), -1.0, 1.0))
        if c > 1.0 - 1e-12:
            R = np.eye(3, dtype=np.float64)
        elif c < -1.0 + 1e-12:
            ref = np.eye(3, dtype=np.float64)[int(np.abs(u).argmin())]
            axis = np.cross(u, ref)
            axis = axis / max(1e-12, float(np.linalg.norm(axis)))
            R = 2.0 * np.outer(axis, axis) - np.eye(3, dtype=np.float64)
        else:
            axis = np.cross(u, v)
            s = float(np.linalg.norm(axis))
            k = axis / s
            K = np.array([
                [0.0, -k[2], k[1]],
                [k[2], 0.0, -k[0]],
                [-k[1], k[0], 0.0],
            ], dtype=np.float64)
            R = np.eye(3, dtype=np.float64) + s * K + (1.0 - c) * (K @ K)
    else:
        H = P.T @ Q
        U, _S, Vt = np.linalg.svd(H)
        d = 1.0 if float(np.linalg.det(Vt.T @ U.T)) >= 0.0 else -1.0
        R = Vt.T @ np.diag([1.0, 1.0, d]) @ U.T

    err = float(np.linalg.norm((P @ R.T + c_new) - new, axis=1).max())
    if err < tol:
        return R, c_old, c_new
    return None


def constrain_coords_edit(
    frame: SymmetryFrame,
    old_coords: np.ndarray,
    new_coords: np.ndarray,
    moved_indices: list[int] | None = None,
) -> np.ndarray:
    """在编辑坐标时精确保持 `frame.point_group` 对称性，并按等价轨道联动其他原子。

    数学原理（稳定子陪集回拉）：
    - 对包含已移动原子的每个轨道 O，选取代表原子 r ∈ M_O；
    - 对所有已移动成员 i ∈ M_O 及所有满足 π_g(r) = i 的群操作 g，计算回拉平均
      p_r = mean(R_g^T (x'_i - c))，天然落在 Stab(r) 不变子空间内，且不向未移动伴侣衰减；
    - 再通过 x*_j = c + mean_{π_g(r)=j}(R_g p_r) 传播至整个轨道，严格满足群不变性。
    """
    old = np.asarray(old_coords, dtype=np.float64).reshape(-1, 3)
    new = np.asarray(new_coords, dtype=np.float64).reshape(-1, 3)
    n = len(new)
    if frame.point_group in ("C1", "Kh") or n == 0 or n != len(frame.atom_orbit) or len(old) != n:
        return new.copy()

    if not np.isfinite(new).all():
        raise ValueError(tr("约束将导致原子重叠或破坏对称性，已取消编辑。"))
    deltas = new - old
    norms = np.linalg.norm(deltas, axis=1)
    if moved_indices is not None and len(moved_indices) > 0:
        moved = {int(i) for i in moved_indices if 0 <= int(i) < n}
    else:
        moved = {int(i) for i in np.flatnonzero(norms > 1e-9)}
    if not moved:
        return new.copy()

    # 若所有原子做精确刚体平移/旋转，整体随动并同步旋转对称参考架（R·op·R^T），绝不强拉回旧轴
    # 绕原子或固定轴旋转时，轴上的原子位移为零，仍可能是整个分子的刚体运动。
    if n > 1 and (len(moved) == n or (moved_indices is None and len(moved) >= 2)):
        rigid = _detect_rigid_transform(old, new)
        if rigid is not None:
            R, c_old, c_new = rigid
            frame.com = R @ (frame.com - c_old) + c_new
            u = R @ frame.principal_axis
            un = float(np.linalg.norm(u))
            if un > 1e-12:
                frame.principal_axis = u / un
            v = R @ frame.secondary_axis
            vn = float(np.linalg.norm(v))
            if vn > 1e-12:
                frame.secondary_axis = v / vn
            if not np.allclose(R, np.eye(3), atol=1e-12):
                frame.ops = [R @ op @ R.T for op in frame.ops]
            return new.copy()

    com = frame.com
    out = old.copy()

    # 线性点群（C∞v / D∞h）直接投影到主轴 u
    if frame.point_group in ("C∞v", "D∞h"):
        u = frame.principal_axis
        for orbit in frame.orbits:
            m_o = [i for i in orbit if i in moved]
            if not m_o:
                continue
            if frame.point_group == "C∞v" or len(orbit) == 1:
                for i in orbit:
                    rel_i = (new[i] if i in moved else old[i]) - com
                    if frame.point_group == "D∞h" and len(orbit) == 1:
                        out[i] = com.copy()
                    else:
                        out[i] = com + float(rel_i @ u) * u
            else:
                # D∞h 成对原子 (a, b) 满足 rel_b = -rel_a，沿主轴精确反演
                r = m_o[0]
                h_vals = []
                for i in m_o:
                    sign = 1.0 if i == r else -1.0
                    h_vals.append(sign * float((new[i] - com) @ u))
                h = float(np.mean(h_vals))
                if abs(h) < 1e-4:
                    raise ValueError(tr("约束将导致原子重叠或破坏对称性，已取消编辑。"))
                for i in orbit:
                    sign = 1.0 if i == r else -1.0
                    out[i] = com + (sign * h) * u
        return out

    ops = frame.ops
    perms = frame.perms

    for orbit in frame.orbits:
        m_o = [i for i in orbit if i in moved]
        if not m_o:
            continue
        ref = m_o[0]
        pull_sum = np.zeros(3, dtype=np.float64)
        pull_cnt = 0
        m_set = set(m_o)
        for op, perm in zip(ops, perms):
            img = int(perm[ref])
            if img in m_set:
                pull_sum += op.T @ (new[img] - com)
                pull_cnt += 1
        if pull_cnt == 0:
            continue
        p_ref = pull_sum / pull_cnt

        proposed: dict[int, np.ndarray] = {}
        for j in orbit:
            acc = np.zeros(3, dtype=np.float64)
            cnt = 0
            for op, perm in zip(ops, perms):
                if int(perm[ref]) == j:
                    acc += op @ p_ref
                    cnt += 1
            if cnt > 0:
                proposed[j] = com + acc / cnt

        # 防止把原本不同的轨道原子挤压重合到同一点
        if len(proposed) > 1:
            pts_o = np.array(list(proposed.values()), dtype=np.float64)
            diffs = pts_o[:, None, :] - pts_o[None, :, :]
            dists = np.linalg.norm(diffs, axis=2)
            np.fill_diagonal(dists, np.inf)
            if float(dists.min()) < 1e-4:
                raise ValueError(tr("约束将导致原子重叠或破坏对称性，已取消编辑。"))

        for j, pos in proposed.items():
            out[j] = pos

    return out


def orbit_closure(frame: SymmetryFrame | None, indices: list[int]) -> list[int]:
    """返回指定原子索引在 `frame` 下的完整对称等价轨道并集（升序去重）。"""
    clean = sorted({int(i) for i in indices})
    if frame is None or frame.point_group in ("C1", "Kh"):
        return clean
    n = len(frame.atom_orbit)
    expanded: set[int] = set()
    for idx in clean:
        if 0 <= idx < n:
            oid = frame.atom_orbit[idx]
            expanded.update(frame.orbits[oid])
        else:
            expanded.add(idx)
    return sorted(expanded)


def fragment_images(frame, new_symbols, new_coords, existing_coords, min_dist=0.4):
    """每个操作映射一个完整片段。相同位置允许整组重合，禁止跳过单个原子。"""
    from . import _element_groups, _match_operation, has_collisions

    pts = np.asarray(new_coords, dtype=float).reshape(-1, 3)
    if len(pts) != len(new_symbols) or not np.isfinite(pts).all() or has_collisions(pts, min_dist):
        raise ValueError(tr("新增片段坐标无效或存在重叠原子。"))
    if not len(pts) or frame is None or frame.point_group in ("C1", "Kh"):
        return pts.copy(), [np.arange(len(pts))]
    rel = pts - frame.com
    if len(rel) == 1:
        # 只允许孤立点小幅吸附。靠近镜面、转轴时同时修正种子位置。
        images = np.asarray(frame.ops) @ rel[0]
        near = np.linalg.norm(images - rel[0], axis=1) < min_dist
        snapped = images[near].mean(axis=0)
        if np.linalg.norm(snapped - rel[0]) <= min(0.1, 2 * frame.tolerance):
            rel[0] = snapped
    if frame.point_group in ("C∞v", "D∞h"):
        if np.linalg.norm(np.cross(rel, frame.principal_axis), axis=1).max() > 1e-7:
            raise ValueError(tr("线性点群仅允许沿分子轴添加原子，请先降低或解除约束。"))

    existing = np.asarray(existing_coords, dtype=float).reshape(-1, 3)
    groups = _element_groups(new_symbols)
    copies, mappings = [], []
    for op in frame.ops:
        for k, previous in enumerate(copies):
            # 当前操作相对于已放置副本的操作。逐元素双射保证整组重合。
            relative_op = previous.T @ op
            perm = _match_operation(groups, rel, relative_op, 1e-6)
            if perm is not None:
                mappings.append(k * len(pts) + perm)
                break
        else:
            mappings.append(len(copies) * len(pts) + np.arange(len(pts)))
            copies.append(op)
    result = np.vstack([rel @ op.T + frame.com for op in copies])
    if has_collisions(np.vstack((existing, result)), min_dist):
        raise ValueError(tr("片段与 {pg} 不相容或原子重叠，请改用裸原子或降低约束。", pg=frame.point_group))
    return result, mappings


def symmetry_images_for_additions(
    frame: SymmetryFrame | None,
    new_symbols: list[str],
    new_coords: np.ndarray,
    existing_coords: np.ndarray,
    *,
    min_dist: float = 0.4,
) -> tuple[list[str], np.ndarray]:
    """为不含键数据的调用方返回完整的对称等价片段。"""
    pts, _ = fragment_images(frame, new_symbols, new_coords, existing_coords, min_dist)
    return list(new_symbols) * (len(pts) // max(1, len(new_symbols))), pts


class SymmetryConstraintSession:
    """文档级点群对称性与分子编辑约束会话（由主窗口桥接注入编辑器，零跨模块 import）。"""

    def __init__(self):
        self.enabled: bool = False
        self.current_pg: str = "C1"
        self.constrained_pg: str = ""
        self.scope: str = "none"              # "none" | "all"
        self.always_track: bool = False
        self.rebond_after_symmetrize: bool = False
        self.tolerance: float = 0.05
        self.frame: SymmetryFrame | None = None

    def is_constraining(self) -> bool:
        return (
            self.enabled
            and self.scope == "all"
            and bool(self.constrained_pg)
            and self.constrained_pg != "C1"
        )

    def matches_frame(self, symbols, coords):
        return (self.frame is not None and self.frame.point_group == self.constrained_pg
                and _matches_frame(self.frame, symbols, coords, min(self.tolerance, 1e-6)))

    def refresh_frame(self, symbols: list[str], coords: np.ndarray) -> SymmetryFrame | None:
        if not self.is_constraining():
            self.frame = None
            return None
        if self.matches_frame(symbols, coords):
            return self.frame
        self.frame = build_symmetry_frame(symbols, coords, self.constrained_pg, tolerance=self.tolerance)
        if not _matches_frame(self.frame, symbols, coords, 1e-6):
            self.frame = None
        return self.frame

    def ensure_frame(self, symbols: list[str], coords: np.ndarray) -> SymmetryFrame | None:
        return self.refresh_frame(symbols, coords)

    def fragment_images(self, new_symbols, new_coords, existing_coords):
        return fragment_images(self.frame, new_symbols, new_coords, existing_coords)

    def remap_topology(self, symbols, coords):
        frame = _remap_frame(self.frame, symbols, coords)
        if frame is None:
            raise ValueError(tr("编辑结果与当前点群不相容，请降低或解除约束。"))
        self.frame = frame

    def release(self):
        self.constrained_pg = "C1"
        self.scope = "none"
        self.frame = None

    def preview_coords(self, symbols, old_coords, new_coords):
        """拖动中的每帧都从初始姿态计算，不累计旋转，也不修改实际约束。"""
        from copy import copy

        if not self.matches_frame(symbols, old_coords):
            return old_coords
        trial = copy(self)
        trial.frame = copy(self.frame)
        try:
            return trial.constrain_coords(symbols, old_coords, new_coords)
        except ValueError:
            return old_coords

    def constrain_coords(
        self,
        symbols: list[str],
        old_coords: np.ndarray,
        new_coords: np.ndarray,
        moved_indices: list[int] | None = None,
    ) -> np.ndarray:
        frame = self.ensure_frame(symbols, old_coords)
        if frame is None:
            if self.is_constraining():
                raise ValueError(tr("当前结构不满足约束，请先对称化或解除约束。"))
            return np.asarray(new_coords, dtype=np.float64).copy()
        from . import has_collisions

        out = constrain_coords_edit(frame, old_coords, new_coords, moved_indices=moved_indices)
        if not _matches_frame(frame, symbols, out, 1e-6) or has_collisions(out):
            raise ValueError(tr("约束将导致原子重叠或破坏对称性，已取消编辑。"))
        return out

    def expand_indices(self, symbols: list[str], coords: np.ndarray, indices: list[int]) -> list[int]:
        frame = self.ensure_frame(symbols, coords)
        return orbit_closure(frame, indices)

    def expand_addition(
        self,
        symbols: list[str],
        coords: np.ndarray,
        new_symbols: list[str],
        new_coords: np.ndarray,
    ) -> tuple[list[str], np.ndarray]:
        frame = self.ensure_frame(symbols, coords)
        return symmetry_images_for_additions(frame, new_symbols, new_coords, coords)

    def status_text(self) -> str:
        """GaussView 风格状态栏简明点群与约束状态指示。"""
        if not self.enabled or not self.current_pg:
            return ""
        cur = self.current_pg
        if not self.is_constraining():
            return tr("点群 {pg}（无约束）", pg=cur)
        if self.constrained_pg == cur:
            return tr("点群 {pg}（已约束）", pg=cur)
        return tr("点群 {pg} / 约束 {target}", pg=cur, target=self.constrained_pg)

    def orca_symmetry_keyword(self) -> str:
        """向 ORCA 输入生成器提供联动对称性建议。"""
        if not self.enabled:
            return ""
        if self.is_constraining():
            return "UseSym"
        return ""
