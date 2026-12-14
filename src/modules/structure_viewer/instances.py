"""Template instancing for opaque ball-and-stick models on Qt desktop GL."""
from __future__ import annotations

from contextlib import contextmanager
import os

import numpy as np
from PySide6.QtGui import QOpenGLContext
from vispy import gloo
from vispy.gloo import gl
from vispy.scene.visuals import create_visual_node
from vispy.visuals import Visual
from vispy.visuals.shaders import Varying

from .geometry import atom_color, atom_radius, bond_segments, cylinder_template, icosphere


# Set on the GUI thread after the first draw. Background parsers consult
# the hint without ever querying (or making current) a GL context.
capable = False


def supported() -> bool:
    global capable
    ctx = QOpenGLContext.currentContext()
    capable = bool(ctx and not ctx.isOpenGLES() and ctx.format().version() >= (3, 3)
                and not os.environ.get("OV_DISABLE_INSTANCING")
                and hasattr(ctx.extraFunctions(), "glDrawArraysInstanced"))
    return capable


@contextmanager
def instance_draw(context):
    """VisPy's GL2 facade lacks instancing on some Windows installations.

    Use Qt's current context just for this draw, restore the facade and all
    divisors before any other visual/canvas can draw with ordinary attributes.
    """
    if hasattr(gl, "glDrawArraysInstanced") and hasattr(gl, "glVertexAttribDivisor"):
        yield
        return
    f = QOpenGLContext.currentContext().extraFunctions()
    touched = set()

    def divisor(loc, value):
        if value or loc in touched:
            f.glVertexAttribDivisor(loc, value)
            if value:
                touched.add(loc)
            else:
                touched.discard(loc)

    def draw(mode, first, count, instances):
        f.glDrawArraysInstanced(int(mode), int(first), int(count), int(instances))

    old = {name: getattr(gl, name, None) for name in ("glVertexAttribDivisor", "glDrawArraysInstanced")}
    gl.glVertexAttribDivisor = divisor
    gl.glDrawArraysInstanced = draw
    try:
        yield
        context.flush_commands()
    finally:
        for name, fn in old.items():
            if fn is None:
                delattr(gl, name)
            else:
                setattr(gl, name, fn)
        for loc in touched:
            f.glVertexAttribDivisor(loc, 0)


_COMMON = """
attribute vec3 a_template;
attribute vec4 a_color_radius;
attribute vec3 a_pos;
attribute vec3 a_motion;
uniform float u_phase;
varying vec3 v_color;
"""

_SPHERE = _COMMON + """
void main() {
    vec3 center = a_pos + u_phase * a_motion;
    vec3 point = center + a_color_radius.w * a_template;
    $normal_out = a_template;
    gl_Position = $transform(vec4(point, 1.0));
    v_color = a_color_radius.xyz;
}
"""

_CYLINDER = _COMMON + """
attribute vec3 a_end;
attribute vec3 a_end_motion;
attribute vec3 a_segment;
attribute vec2 a_trim;
void main() {
    vec3 origin = a_pos + u_phase * a_motion;
    vec3 delta = a_end + u_phase * a_end_motion - origin;
    float len = length(delta);
    vec3 axis = len > 0.000001 ? delta / len : vec3(1., 0., 0.);
    vec3 helper = abs(axis.z) > 0.9 ? vec3(1., 0., 0.) : vec3(0., 0., 1.);
    vec3 right = normalize(cross(axis, helper));
    vec3 up = cross(axis, right);
    vec2 trim = min(a_trim, vec2(len * .28));
    vec3 normal = a_template.x * right + a_template.y * up;
    float u = mix(a_segment.y, a_segment.z, a_template.z);
    vec3 point = origin + (trim.x + u * (len - trim.x - trim.y)) * axis
                 + (normal + 2.4 * a_segment.x * right) * a_color_radius.w;
    $normal_out = normal;
    gl_Position = $transform(vec4(point, 1.0));
    v_color = a_color_radius.xyz;
}
"""

_FRAGMENT = """
varying vec3 v_color;
void main() {
    gl_FragColor = vec4(v_color, 1.);
}
"""


def _float(data):
    return np.ascontiguousarray(data, dtype=np.float32)


class TemplateVisual(Visual):
    def __init__(self, template, colors, radius, xyz, ends=None, segments=None, trims=None):
        super().__init__(vcode=_SPHERE if ends is None else _CYLINDER, fcode=_FRAGMENT)
        self.shading_filter = None
        self.shader_normal = Varying("model_normal", "vec3")
        self.shared_program.vert["normal_out"] = self.shader_normal
        self._draw_mode = "triangles"
        self._ends = ends
        self._motion_id = None
        v, f = template
        self.faces = len(f) * len(colors)
        self.shared_program["a_template"] = gloo.VertexBuffer(_float(v[f].reshape(-1, 3)))
        sizes = np.broadcast_to(radius, (len(colors),))
        self._bind("a_color_radius", np.column_stack((colors[:, :3], sizes)))
        self._coords = [self._bind("a_pos", self._points(xyz, 0))]
        self._deltas = [self._bind("a_motion", np.zeros((len(colors), 3), dtype=np.float32))]
        if ends is not None:
            self._bind("a_segment", segments)
            self._bind("a_trim", trims)
            self._coords.append(self._bind("a_end", self._points(xyz, 1)))
            self._deltas.append(self._bind("a_end_motion", np.zeros((len(colors), 3), dtype=np.float32)))
        self.shared_program["u_phase"] = 0.
        self.set_gl_state("opaque", depth_test=True, depth_mask=True)

    def _points(self, data, idx):
        return data if self._ends is None else data[self._ends[:, idx]]

    def _bind(self, name, values):
        buffer = gloo.VertexBuffer(_float(values), divisor=1)
        self.shared_program[name] = buffer
        return buffer

    @staticmethod
    def _prepare_transforms(view):
        view.view_program.vert["transform"] = view.transforms.get_transform()

    def update_coords(self, xyz, motion=None):
        # The origin and eigenvector are immutable for a given mode. Per-frame
        # transmission during single-mode playback is just the scalar amplitude.
        if motion is None:
            self._motion_id = None
            for idx, buf in enumerate(self._coords):
                buf.set_data(_float(self._points(xyz, idx)), convert=False)
            self.shared_program["u_phase"] = 0.
        else:
            base, delta, factor = motion
            if self._motion_id is None or self._motion_id[0] is not base or self._motion_id[1] is not delta:
                for idx, (pos, vec) in enumerate(zip(self._coords, self._deltas)):
                    pos.set_data(_float(self._points(base, idx)), convert=False)
                    vec.set_data(_float(self._points(delta, idx)), convert=False)
                self._motion_id = (base, delta)
            self.shared_program["u_phase"] = float(factor)
        self.update()


Template = create_visual_node(TemplateVisual)


def build_instances(canvas, subdiv, radial, bonds, orders):
    app, syms, xyz = canvas.appearance, canvas.symbols, canvas.coords
    colors = canvas._attr_colors
    if colors is None:
        palette = {s: atom_color(s, app["scheme"], tuple(app["mono_color"]),
                                 color_overrides=app.get("color_overrides")) for s in set(syms)}
        colors = [palette[s] for s in syms]
    colors = _float(colors)[:, :3]
    radii = _float([atom_radius(s) for s in syms])
    atoms = Template(icosphere(subdiv), colors, radii * app["atom_scale"], xyz)
    sticks = None
    if bonds:
        ends, parent, segments = bond_segments(bonds, orders)
        pairs = ends[parent]
        color_index = np.where(segments[:, 1] >= .5, pairs[:, 1], pairs[:, 0])
        stick_colors = colors[color_index]
        if canvas._attr_colors is None and app["bond_color"] is not None:
            stick_colors[:] = app["bond_color"][:3]
        sticks = Template(cylinder_template(radial), stick_colors, app["bond_radius"], xyz,
                          pairs, segments, radii[pairs] * .42)
    for item, spec in ((atoms, 1.), (sticks, .45)):
        if item is not None:
            canvas._set_light(item, .45, .55, spec)
            item.visible = bool(getattr(canvas, "_atoms_visible", True))
            item.order = 1
            canvas.view.add(item)
    return atoms, sticks
