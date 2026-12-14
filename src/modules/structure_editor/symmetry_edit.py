"""将分子编辑器的成键和空键数据与文档提供的点群会话一起提交。"""
from __future__ import annotations

import numpy as np

from core.i18n import tr


def geometry(struct):
    return ([a.symbol for a in struct.atoms],
            np.asarray([a.position for a in struct.atoms], dtype=float).reshape(-1, 3))


def align_completion_to_mirror(frame, struct, anchor, center):
    """仅绕新键旋转自动生成的氢及空键，使最近的一个方向落入保留该键的镜面。"""
    if frame is None or anchor is None:
        return
    origin = np.asarray(struct.atoms[center].position)
    axis = origin - struct.atoms[anchor].position
    axis /= max(1e-12, np.linalg.norm(axis))
    offsets = [np.asarray(a.position) - origin for a in struct.atoms[center + 1:]]
    directions = offsets + [np.asarray(d) for i, d, _ in struct.bond_sites if i == center]
    if not directions:
        return
    angles = []
    for op in frame.ops:
        if abs(np.trace(op) - 1) > 1e-7 or np.linalg.det(op) >= 0:
            continue
        if (np.linalg.norm(op @ axis - axis) > 1e-6
                or np.linalg.norm(op @ (origin - frame.com) - (origin - frame.com)) > 1e-6):
            continue
        normal = np.linalg.eigh(op)[1][:, 0]
        tangent = np.cross(normal, axis)
        for d in directions:
            x, y = float(d @ tangent), float(d @ normal)
            if np.hypot(x, y) > 1e-8:
                angles.append((np.arctan2(-y, x) + np.pi / 2) % np.pi - np.pi / 2)
    if not angles:
        return
    angle = min(angles, key=abs)
    c = np.cos(angle)
    rotation = (c * np.eye(3) + (1 - c) * np.outer(axis, axis)
                + np.sin(angle) * np.cross(axis, np.eye(3)).T)
    for i, offset in enumerate(offsets, start=center + 1):
        struct.set_position(i, *(origin + rotation @ offset))
    struct.bond_sites = [(i, tuple(rotation @ d) if i == center else d, order)
                         for i, d, order in struct.bond_sites]


def _expand_fragment(session, before, struct, survivors, added):
    """以原子身份区分保留、移除和新增。每份副本都按同一个操作接回母体。"""
    frame = session.frame
    base = len(survivors)
    if added != list(range(base, struct.n_atoms)):
        raise ValueError(tr("无法确定新增片段的连接位置。"))
    syms, pts = geometry(struct)
    copies, mappings = session.fragment_images(syms[base:], pts[base:], pts[:base])
    old_to_new = {old: new for new, old in enumerate(survivors)}
    template = struct.substructure(added)
    links = [(i, j - base, order) for i, j, order in struct.bond_overrides() if i < base <= j]
    # 显式断键也保留，防止距离推断使片段错误成键。
    for i, j, order in struct.bond_overrides():
        if i >= base and order == 0:
            template.remove_bond(i - base, j - base)

    if len(added) == 1:
        struct.set_position(base, *copies[0])
    template_bonds = template.bonds()
    signatures = {}
    for op, perm, mapping in zip(frame.ops, frame.perms, mappings):
        if any(int(perm[i]) not in old_to_new for i in survivors):
            raise ValueError(tr("删除范围未覆盖等价原子。"))
        offset = int(mapping.min())
        mapped_links = [(old_to_new[int(perm[survivors[i]])], base + int(mapping[j]), order)
                        for i, j, order in links]
        bonds = {(*sorted((int(mapping[b.i]), int(mapping[b.j]))), b.order)
                 for b in template_bonds}
        sites = {(int(mapping[i]), tuple(np.round(op @ d, 6)), order)
                 for i, d, order in template.bond_sites}
        signature = (bonds, frozenset(link for link in mapped_links if link[2] > 0), sites)
        if offset in signatures:
            if signatures[offset] != signature:
                raise ValueError(tr("该位置的对称操作与片段成键或空键方向不相容，请降低约束。"))
            continue
        signatures[offset] = signature
        if offset == 0:
            continue
        image = template.copy()
        for i, xyz in enumerate(copies[offset:offset + len(added)]):
            image.set_position(i, *xyz)
        image.bond_sites = [(i, tuple(op @ d), order) for i, d, order in template.bond_sites]
        struct.merge(image, infer_cross_bonds=False)
        for i, j, order in mapped_links:
            struct.set_bond_order(i, j, order)

    # 在等价锚点上同步消耗已使用的空键，不触碰其他方向。
    if before.bond_sites:
        remaining = set(struct.bond_sites)
        consumed = [(i, d, order) for i, d, order in before.bond_sites
                    if i in old_to_new and (old_to_new[i], d, order) not in remaining]
        used = [(old_to_new[int(perm[i])], op @ d, order) for i, d, order in consumed
                for op, perm in zip(frame.ops, frame.perms)]
        struct.bond_sites = [(i, d, order) for i, d, order in struct.bond_sites
                             if not any(i == j and order == other and np.dot(d, u) > 1 - 1e-6
                                        for j, u, other in used)]


def apply_edit(session, before, original_atoms, struct):
    """普通移动保持既有等价关系，拓扑变化只允许在原参考系中重建置换。"""
    if not struct.n_atoms:
        session.release()
        return
    original = {id(atom): i for i, atom in enumerate(original_atoms)}
    survivors = [original[id(a)] for a in struct.atoms if id(a) in original]
    added = [i for i, a in enumerate(struct.atoms) if id(a) not in original]
    old_syms, old_pts = geometry(before)
    if not old_syms:
        raise ValueError(tr("没有可用的点群参考结构，请先解除约束。"))
    if len(survivors) == len(original_atoms) and not added:
        syms, coords = geometry(struct)
        if syms == old_syms and survivors == list(range(len(old_syms))):
            constrained = session.constrain_coords(old_syms, old_pts, coords)
            for idx, xyz in enumerate(constrained):
                struct.set_position(idx, *xyz)
            return
    if session.ensure_frame(old_syms, old_pts) is None:
        raise ValueError(tr("当前结构不满足约束，请先对称化或解除约束。"))
    # 整体重建的操作（如改元素、全分子补氢）已生成完整结果，只验证，不复制整个分子。
    if survivors and added:
        _expand_fragment(session, before, struct, survivors, added)
    session.remap_topology(*geometry(struct))
