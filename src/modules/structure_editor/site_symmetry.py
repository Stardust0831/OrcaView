"""Rigid template symmetry for the compact site menu. Never renumber the molecule."""
from __future__ import annotations

from functools import lru_cache

import numpy as np

from . import fragment_attach as fa


# Allow small rounding / minimization errors in the template, independently of
# the point-group tool. Failed fits cost a menu item, never a valid attachment.
_TOL = 0.025


def _frame(a, b):
    unit = a / np.linalg.norm(a)
    normal = np.cross(unit, b)
    length = np.linalg.norm(normal)
    if length < _TOL:
        return None
    normal /= length
    return np.stack((unit, np.cross(normal, unit), normal))


@lru_cache(maxsize=128)
def _permutations(symbols, coordinates, bonds):
    """Map two independent centered vectors, then verify every atom and bond."""
    xyz = np.asarray(coordinates, dtype=float)
    xyz -= xyz.mean(axis=0)
    n = len(xyz)
    radii = np.linalg.norm(xyz, axis=1)
    if not np.isfinite(radii).all() or radii.max() < _TOL:
        return ()
    adj = np.zeros((n, n))
    for i, j, order in bonds:
        adj[i, j] = adj[j, i] = order
    labels = np.asarray(symbols)
    compatible = ((labels[:, None] == labels[None, :])
                  & (np.abs(radii[:, None] - radii[None, :]) <= _TOL))
    seen = set()

    def verify(points):
        diff = points[:, None, :] - xyz[None, :, :]
        dist2 = np.einsum("ijk,ijk->ij", diff, diff)
        index = np.argmin(dist2, axis=1)
        rows = np.arange(n)
        if (not compatible[rows, index].all() or dist2[rows, index].max() > _TOL ** 2
                or len(set(index)) != n or not np.array_equal(adj, adj[np.ix_(index, index)])):
            return
        seen.add(tuple(map(int, index)))

    a = radii.argmax()
    b = np.linalg.norm(np.cross(xyz[a], xyz), axis=1).argmax()
    basis = _frame(xyz[a], xyz[b])
    if basis is None:
        verify(-xyz)
    else:
        # Choose both handednesses. A graph match alone would conflate the
        # axial and equatorial hydrogens of a chair.
        local = xyz @ basis.T
        span = np.linalg.norm(xyz[a] - xyz[b])
        for i in np.flatnonzero(compatible[a]):
            for j in np.flatnonzero(compatible[b]):
                if i == j or abs(np.linalg.norm(xyz[i] - xyz[j]) - span) > 2 * _TOL:
                    continue
                target = _frame(xyz[i], xyz[j])
                if target is not None:
                    verify(local @ target)
                    target[2] *= -1
                    verify(local @ target)
    return tuple(sorted(seen))


def representative_sites(st, options, default):
    """Choose one original JSON site per orbit, retaining the exact confirmed site."""
    if len(options) < 2 or st.n_atoms > 96:
        return options
    permutations = _permutations(
        tuple(a.symbol for a in st.atoms), tuple(tuple(a.position) for a in st.atoms),
        tuple((b.i, b.j, b.order) for b in st.bonds()),
    )
    rings = fa.planar_rings(st)

    def signature(site):
        i, h = site
        if i == "ring":
            return ("ring", *sorted(rings[h]))
        # The unqualified heavy atom already requests one particular H in
        # build_attachment. Do not offer that same substitution twice.
        return ("atom", i, fa.resolve_hydrogen(st, fa.FragmentSite(i, h)))

    groups = {}
    for site in options:
        kind, *indices = signature(site)
        orbit = tuple(indices)
        for permutation in permutations:
            mapped = tuple(permutation[i] for i in indices)
            orbit = min(orbit, tuple(sorted(mapped)) if kind == "ring" else mapped)
        key = kind, orbit
        if key not in groups or site == default:
            groups[key] = site
    return list(groups.values())


def chair_hydrogen_labels(st):
    """Identify the two C–H directions for the unsubstituted six-carbon chair."""
    if st.n_atoms != 18:
        return {}
    carbons = [i for i in range(st.n_atoms) if st.symbol(i) == "C"]
    if len(carbons) != 6 or any(sorted(st.symbol(j) for j in st.neighbors(i)) != ["C", "C", "H", "H"]
                                 for i in carbons):
        return {}
    xyz = np.array([a.position for a in st.atoms])
    ring = xyz[carbons] - xyz[carbons].mean(axis=0)
    normal = np.linalg.svd(ring, full_matrices=False)[2][-1]
    heights = dict(zip(carbons, ring @ normal))
    if min(map(abs, heights.values())) < 0.1:
        return {}
    labels = {}
    for i in carbons:
        directions = []
        for j in st.neighbors(i):
            if j in carbons:
                if heights[i] * heights[j] >= 0:
                    return {}
                continue
            vector = xyz[j] - xyz[i]
            angle = abs(vector @ normal) / max(np.linalg.norm(vector), 1e-9)
            directions.append((angle, j))
        (side, h1), (axis, h2) = sorted(directions)
        if axis < .9 or side > .55:
            return {}
        labels[h1], labels[h2] = "equatorial", "axial"
    return labels
