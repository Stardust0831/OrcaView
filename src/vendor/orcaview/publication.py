"""Independent CPU rendering of a snapshot, with the viewer's world-space camera."""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor, wait, FIRST_COMPLETED
from dataclasses import dataclass
import ctypes as ct
from functools import lru_cache
import os
from pathlib import Path
import time

import numpy as np
from core.cancellation import checkpoint
from core.i18n import tr
from core import esp


@dataclass
class Scene:
    parts: list
    camera: np.ndarray
    plane: np.ndarray
    background: tuple
    legend: tuple | None = None


def _norm(x):
    return x / max(1.0e-12, np.linalg.norm(x))


def capture(canvas, width, height, background=None):
    """Take references to CPU copies only. Do not access the GL context from a worker."""
    from PySide6.QtGui import QColor
    from .lighting import SURFACE_STYLE_PRESETS
    from .camera import screen_axes_world

    view = canvas.view
    transform = view.scene.transform
    center = np.asarray(view.camera.center, dtype=float)
    q = transform.map([*center, 1.0])
    depth = q[2] / q[3]
    cw, ch = canvas.size
    ratio = width / height
    w, h = min(cw, ch * ratio), min(ch, cw / ratio)
    x, y = (cw - w) * 0.5, (ch - h) * 0.5

    def to_world(x, y):
        p = transform.imap([x, y, float(depth), 1.0])
        return np.asarray(p[:3]) / p[3]

    base = to_world(x, y)
    dx, dy = to_world(x + w, y) - base, to_world(x, y + h) - base
    right, up = _norm(dx), -_norm(dy)
    out = _norm(np.cross(right, up))
    if np.dot(out, screen_axes_world(view)[2]) < 0:
        out = -out
    bounds, radius, _ = canvas._scene_bounds()
    perspective = bool(view.camera.fov)
    distance = getattr(view.camera, "_actual_distance", None)
    if perspective and not distance:
        distance = np.linalg.norm(dy) * 0.5 / np.tan(np.deg2rad(view.camera.fov) * 0.5)
    origin = center + out * distance if perspective else out * max(60.0, float(radius) * 5.0)
    light = _norm(out + up * 0.62 - right * 0.52)
    camera = np.asarray([*base, *dx, *dy, *origin, *light, int(perspective)], dtype=np.float32)
    plane = np.asarray(
        [*out, np.dot(out, bounds) + canvas._orbital_clip_pct * 0.0115 * radius], dtype=np.float32
    )
    parts = []

    def part(v, f, n, c, alpha=1.0, style="", clip=False, light=None):
        cfg = SURFACE_STYLE_PRESETS.get(style, {})
        light = light or {}
        if style == "wireframe":
            raise ValueError(tr("线框请使用高清视图导出。"))
        spec = -1.0 if style == "raw" else min(0.33, cfg.get("spec_scale", 0.23) * light.get("specular", 1.))
        parts.append(
            (
                np.asarray(v).copy(),
                np.asarray(f).copy(),
                np.asarray(n).copy() if n is not None else None,
                np.asarray(c).copy(),
                alpha,
                spec,
                float(light.get("shininess", cfg.get("shininess", 42))),
                float(clip),
            )
        )

    def visual(mesh):
        if mesh is None or not mesh.visible:
            return
        md = mesh.mesh_data
        colors = md.get_vertex_colors()
        if colors is None:
            colors = np.asarray(mesh.color.rgba)
        part(md.get_vertices(), md.get_faces(), None, colors)

    instanced = getattr(canvas, "_instanced", False) and canvas._atoms_visible
    try:
        if instanced:
            canvas._exporting_high_res = True
            canvas._rebuild_meshes()
        if canvas._atoms_visible:
            for item in (
                canvas._mesh_atoms,
                canvas._mesh_bonds,
                canvas._mesh_atoms_ghost,
                canvas._mesh_bonds_ghost,
            ):
                visual(item)
    finally:
        if instanced:
            canvas._exporting_high_res = False
            canvas._rebuild_meshes()
    legend = None
    if canvas._surface_kind and canvas._surface_result:
        result = canvas._surface_result
        c = result.get("colors", canvas._surface_color)
        part(
            result["vertices"],
            result["faces"],
            result.get("vertex_normals"),
            c,
            canvas._surface_opacity,
            canvas._surface_style,
            canvas._orbital_clip_on,
            getattr(canvas, "_surface_light", {}),
        )
        if "scale" in result:
            legend = result["scale"], canvas._esp_unit, result["legend_lut"]
        for m in canvas._surface_extrema_meshes:
            visual(m)
    if canvas.has_orbitals:
        for s in canvas._last_orbital_surfaces:
            color = canvas._orbital_pos_col if s.sign > 0 else canvas._orbital_neg_col
            part(
                s.vertices,
                s.faces,
                getattr(s, "vert_normals", None),
                color,
                canvas._orbital_opacity,
                canvas._orbital_style,
                canvas._orbital_clip_on,
            )
    if not parts:
        raise ValueError(tr("没有可见的三维几何。"))
    bg = QColor(background or canvas.appearance.get("bg", "white")).getRgbF()[:3]
    return Scene(parts, camera, plane, bg, legend)


@lru_cache(maxsize=1)
def library():
    path = Path(__file__).parent / "ray_native" / ("ov_ray.dll" if os.name == "nt" else "ov_ray.so")
    try:
        lib = ct.CDLL(str(path))
    except OSError:
        raise RuntimeError(tr("本机缺少 CPU 光追组件。请选择高清视图。")) from None
    P, I = ct.c_void_p, ct.c_int
    lib.ov_scene.argtypes = [P, I, P, I, P]
    lib.ov_scene.restype = P
    lib.ov_tile.argtypes = [P, P, I, I, I, I, I, I, I, P]
    lib.ov_tile.restype = ct.c_int64
    lib.ov_free.argtypes = [P]
    lib.ov_free.restype = None
    return lib


def linear(rgb):
    return np.where(rgb <= 0.04045, rgb / 12.92, ((rgb + 0.055) / 1.055) ** 2.4)


def encoded(rgb):
    return np.where(rgb <= 0.0031308, 12.92 * rgb, 1.055 * np.maximum(rgb, 0) ** (1.0 / 2.4) - 0.055)


def pack(scene):
    vertices, faces = [], []
    offset = 0
    for xyz, indices, normals, colors, opacity, spec, gloss, clip in scene.parts:
        checkpoint()
        if not len(indices):
            continue
        if (
            xyz.ndim != 2
            or xyz.shape[1] != 3
            or indices.ndim != 2
            or indices.shape[1] != 3
            or indices.min() < 0
            or indices.max() >= len(xyz)
        ):
            raise ValueError(tr("没有可见的三维几何。"))
        if normals is None or normals.shape != xyz.shape:
            a, b, c = xyz[indices[:, 0]], xyz[indices[:, 1]], xyz[indices[:, 2]]
            normal = np.cross(b - a, c - a)
            normals = np.zeros_like(xyz, dtype=np.float32)
            for j in range(3):
                np.add.at(normals, indices[:, j], normal)
        normals = normals / np.maximum(1.0e-12, np.linalg.norm(normals, axis=1))[:, None]
        block = np.empty((len(xyz), 13), dtype="f4")
        block[:, :3], block[:, 3:6] = xyz, normals
        block[:, 6:9] = linear(np.clip(colors[..., :3], 0.0, 1.0))
        block[:, 9:] = [opacity, spec, gloss, clip]
        if colors.shape[-1] == 4:
            block[:, 9] *= colors[..., 3]
        if not np.isfinite(block).all():
            raise ValueError(tr("没有可见的三维几何。"))
        faces.append(indices.astype(np.uint32) + offset)
        vertices.append(block)
        offset += len(block)
    return np.concatenate(vertices), np.concatenate(faces)


def pixels(buffer, bg, transparent):
    result = np.empty(buffer.shape, dtype="u1")
    for i in range(0, len(buffer), 64):
        checkpoint()
        row = buffer[i : i + 64]
        a = row[..., 3:]
        rgb = row[..., :3] / np.maximum(a, 1.0e-8) if transparent else row[..., :3] + (1.0 - a) * bg
        result[i : i + 64, :, :3] = np.round(np.clip(encoded(rgb), 0.0, 1.0) * 255)
        result[i : i + 64, :, 3] = np.round(row[..., 3] * 255) if transparent else 255
    return result


def render(scene, width, height, samples=16, transparent=False, progress=None, tile=48, workers=None):
    if samples not in (4, 16, 64) or min(width, height, tile) < 1 or max(width, height) > 6000:
        raise ValueError(tr("请检查采样数和输出尺寸。"))
    started = time.monotonic()
    lib = library()
    vertices, faces = pack(scene)
    camera = np.ascontiguousarray(scene.camera, dtype=np.float32).reshape(16)
    plane = np.ascontiguousarray(scene.plane, dtype=np.float32).reshape(4)
    if not np.isfinite(camera).all() or not np.isfinite(plane).all():
        raise ValueError(tr("没有可见的三维几何。"))
    output = np.empty((height, width, 4), dtype="f4")
    context = lib.ov_scene(
        vertices.ctypes.data, len(vertices), faces.ctypes.data, len(faces), plane.ctypes.data
    )
    if not context:
        raise MemoryError(tr("没有可见的三维几何。"))
    try:
        tiles = iter(
            (x, y, min(width, x + tile), min(height, y + tile))
            for y in range(0, height, tile)
            for x in range(0, width, tile)
        )
        n = workers or max(1, min(16, (os.cpu_count() or 2) - 1))
        total = ((width + tile - 1) // tile) * ((height + tile - 1) // tile)
        count = rays = 0
        with ThreadPoolExecutor(max_workers=n, thread_name_prefix="ov-ray") as pool:
            pending = set()
            while True:
                checkpoint()
                while len(pending) < n:
                    rect = next(tiles, None)
                    if rect is None:
                        break
                    pending.add(
                        pool.submit(
                            lib.ov_tile,
                            context,
                            camera.ctypes.data,
                            width,
                            height,
                            *rect,
                            samples,
                            output.ctypes.data,
                        )
                    )
                if not pending:
                    break
                ready, pending = wait(pending, timeout=0.15, return_when=FIRST_COMPLETED)
                rays += sum(t.result() for t in ready)
                count += len(ready)
                if progress:
                    progress(round(95 * count / total))
        image = pixels(output, linear(np.asarray(scene.background, dtype="f4")), transparent)
    finally:
        lib.ov_free(context)
    return image, dict(
        seconds=time.monotonic() - started, triangles=len(faces), samples=rays / (width * height), workers=n
    )


def legend_image(image, legend, position="right", size=1.0):
    if not legend or not position:
        return image
    from PySide6.QtGui import QImage, QPainter, QColor, QFont, QLinearGradient
    from PySide6.QtCore import QRectF, Qt
    from core import ui_tokens as T

    height, width = image.shape[:2]
    q = QImage(image.data, width, height, width * 4, QImage.Format_RGBA8888).copy()
    scale, unit, lut = legend
    p = QPainter(q)
    try:
        p.setRenderHint(QPainter.Antialiasing)
        factor = esp.UNITS[unit]
        f = QFont("Consolas")
        font = max(9, round(min(width / 64, height / 42) * size))
        f.setPixelSize(font)
        p.setFont(f)
        margin = font * 1.2
        ticks = esp.ticks(scale)
        labels = [esp.tick(v * factor) for v, _ in ticks]
        span = max(p.fontMetrics().horizontalAdvance(t) for t in labels + [unit]) + font * 2.7
        x = margin if position == "left" else width - span - margin
        y = height * 0.29
        h = height * 0.42
        p.setPen(Qt.NoPen)
        p.setBrush(QColor(255, 255, 255, 232))
        p.drawRoundedRect(QRectF(x, y - 3.8 * font, span, h + 5.2 * font), font * 0.62, font * 0.62)
        grad = QLinearGradient(x, y + h, x, y)
        for i, rgb in enumerate(lut):
            grad.setColorAt(i / (len(lut) - 1), QColor.fromRgbF(*map(float, rgb[:3])))
        p.fillRect(QRectF(x + font * 0.65, y, font * 0.8, h), grad)
        p.setPen(QColor(T.TEXT))
        p.drawText(QRectF(x, y - font * 3.4, span, font * 2.5), Qt.AlignCenter, "ESP\n" + unit)
        for text, (_, frac) in zip(labels, ticks):
            p.drawText(
                QRectF(x + font * 1.8, y + h * (1 - frac) - font, span - font * 1.8, 2 * font),
                Qt.AlignLeft | Qt.AlignVCenter,
                text,
            )
    finally:
        p.end()
    return np.frombuffer(q.constBits(), dtype=np.uint8).reshape(height, width, 4).copy()
