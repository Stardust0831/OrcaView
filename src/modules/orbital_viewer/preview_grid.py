"""Rectilinear sampling for transient orbital previews only."""
from __future__ import annotations

import numpy as np

from vendor.orcaview.grid import Grid


class PreviewGrid(Grid):
    """Keep the original sampling near any atom, thin empty slabs along each axis."""

    def __init__(self, source, axes):
        super().__init__(source.origin, source.step, tuple(map(len, axes)))
        self._knots = axes

    def axis(self, i):
        return self._knots[i]

    def world(self, idx):
        p = np.asarray(idx, np.float64)
        return np.stack([np.interp(p[..., i], np.arange(len(axis)), axis)
                         for i, axis in enumerate(self._knots)], axis=-1)

    def index(self, world):
        p = np.asarray(world, np.float64)
        return np.stack([np.interp(p[..., i], axis, np.arange(len(axis)))
                         for i, axis in enumerate(self._knots)], axis=-1)

    def unit_grid(self):
        # All backends interpolate linearly on grid edges. Extract in index
        # space first, then apply the piecewise linear mapping exactly once.
        return Grid(np.zeros(3), 1., self.shape)

    def to_world(self, surface):
        if surface.is_empty:
            return surface
        indices = surface.vertices
        if surface.vert_normals is not None:
            # Transform gradients by the inverse transpose of the local scale.
            scale = np.column_stack([np.interp(indices[:, i], np.arange(len(axis)), np.gradient(axis))
                                     for i, axis in enumerate(self._knots)])
            normals = surface.vert_normals / scale
            normals /= np.maximum(np.linalg.norm(normals, axis=1, keepdims=True), 1.e-12)
            surface.vert_normals = normals.astype(np.float32)
            surface.normals = None
        surface.vertices = self.world(indices).astype(np.float32)
        return surface


def adapt_preview(grid, coords):
    """Retain source grid nodes and end points, never increase the point budget."""
    if grid.axes is not None or grid.step > .45 or not len(coords):
        return grid
    knots = []
    for i, centers in enumerate(np.asarray(coords, np.float64).T):
        axis = grid.axis(i)
        atoms = np.sort(centers)
        j = np.searchsorted(atoms, axis)
        dist = np.minimum(abs(axis - atoms[np.maximum(0, j - 1)]),
                          abs(axis - atoms[np.minimum(len(atoms) - 1, j)]))
        # Remove at most every other plane. Include a halo for gradients.
        keep = (dist <= 1.8 + grid.step) | (np.arange(len(axis)) % 2 == 0)
        keep[-1] = True
        knots.append(axis[keep])
    result = PreviewGrid(grid, knots)
    return result if result.size < grid.size * .95 else grid
