"""Optional scene passes for desktop GL, shared by both orbital canvases."""
from __future__ import annotations

import numpy as np
from PySide6.QtGui import QOpenGLContext
from vispy import gloo

from core.logs import swallowed
from .device_budget import scratch

_VERTEX = """
attribute vec2 a_position;
varying vec2 uv;
void main() {
    uv = 0.5 + 0.5 * a_position;
    gl_Position = vec4(a_position, 0., 1.);
}
"""

_FRAGMENT = """
varying vec2 uv;
uniform sampler2D scene_color;
uniform sampler2D scene_depth;
uniform sampler2D layers;
uniform vec2 pixel;
uniform float use_layers;
uniform float use_ao;
uniform vec3 z_projection;

// Paired slopes cancel on planes. A concave profile occludes the central
// sample. Ignore sky and depth jumps much larger than the sampling radius.
float slope(vec2 delta, float z, float scale) {
    float other = texture2D(scene_depth, uv + delta * pixel).r;
    if (other >= 1.) return 0.;
    float h = (z - other) * scale / length(delta);
    return clamp(h, -1., 1.) * (1. - smoothstep(2., 5., abs(h)));
}
float pair_occlusion(vec2 delta, float z, float scale) {
    return max(0., slope(delta, z, scale) + slope(-delta, z, scale) - 0.08);
}
void main() {
    vec4 base = texture2D(scene_color, uv);
    if (use_ao > 0.5) {
        float z = texture2D(scene_depth, uv).r;
        if (z < 1.) {
            float scale = z_projection.x / max(0.000001, z_projection.y - z * z_projection.z);
            float ao = pair_occlusion(vec2(4., 0.), z, scale) + pair_occlusion(vec2(0., 4.), z, scale)
                     + pair_occlusion(vec2(6., 6.), z, scale) + pair_occlusion(vec2(6., -6.), z, scale);
            base.rgb *= 1. - min(0.32, 0.07 * ao);
        }
    }
    if (use_layers > 0.5) {
        vec4 sum = texture2D(layers, uv);
        float alpha = 1. - exp(-sum.a);
        base = vec4(sum.rgb * alpha / max(0.00001, sum.a), alpha) + (1. - alpha) * base;
    }
    gl_FragColor = base;
}
"""


def reset_state(context):
    context.set_color_mask(True, True, True, True)
    context.set_depth_mask(True)
    context.set_depth_func("less")
    context.set_state(cull_face=False, blend=False)


class _Targets:
    def __init__(self, width, height, layers):
        shape = (height, width)
        color = gloo.Texture2D(shape=(*shape, 4), format="rgba")
        depth = gloo.Texture2D(shape=(*shape, 1), format="depth_component")
        self.opaque = gloo.FrameBuffer(color, depth)
        accum = gloo.Texture2D(shape=(*shape, 4), format="rgba", internalformat="rgba16f") if layers else None
        self.accumulation = gloo.FrameBuffer(accum, depth) if layers else None
        self.resolve = program = gloo.Program(_VERTEX, _FRAGMENT)
        program["a_position"] = np.array([[-1, -1], [1, -1], [-1, 1], [1, 1]], np.float32)
        program["scene_color"] = color
        program["scene_depth"] = depth
        program["layers"] = accum if layers else color
        program["pixel"] = (1.0 / width, 1.0 / height)
        program["use_layers"] = float(layers)


class Compositor:
    def __init__(self, *, oit=False, ssao=False):
        self.oit = oit
        self.ssao = ssao
        self.failed = False
        self._key = self._targets = None

    def configure(self, options):
        previous = self.oit, self.ssao
        self.oit = options.get("view_oit", self.oit) is True
        self.ssao = options.get("view_ssao", self.ssao) is True
        if previous != (self.oit, self.ssao):
            self.failed = False
        if not (self.oit or self.ssao):
            self.release()

    def release(self, event=None):
        self._key = self._targets = None
        scratch.release(self)

    def _ensure(self, width, height, layers):
        key = (width, height, layers)
        if key == self._key:
            return True
        self.release()
        size = width * height * (16 if layers else 8)
        if width < 1 or height < 1 or not scratch.claim(self, size):
            return False
        self._targets = _Targets(*key)
        self._key = key
        return True

    def draw(self, canvas, draw_scene, bgcolor, slots):
        reset_state(canvas.context)
        if getattr(canvas, "_hibernated_secondary", False):
            draw_scene(bgcolor=bgcolor)
            return
        if not self.failed and (self.oit or self.ssao):
            phases = [s for s in slots if s.visible and s._opacity < 0.995]
            if not self.oit or any(s._clip_enabled for s in phases):
                phases = []
            if phases or self.ssao:
                try:
                    ctx = QOpenGLContext.currentContext()
                    if ctx and not ctx.isOpenGLES() and ctx.format().version() >= (3, 3):
                        size=getattr(canvas,"_export_pixels",None)
                        vp = (0,0,*size) if size else (canvas._vp_stack[-1] if canvas._vp_stack else (0,0,*canvas.physical_size))
                        if tuple(vp[:2]) == (0, 0) and self._ensure(*vp[2:], bool(phases)):
                            self._compose(canvas, draw_scene, bgcolor, phases)
                            return
                except Exception:
                    # A bad texture format or driver must not disable ordinary draws.
                    self.failed = True
                    swallowed("compositing.draw")
                    reset_state(canvas.context)
                    self.release()
        if self._targets is not None:
            self.release()
        draw_scene(bgcolor=bgcolor)

    def _compose(self, canvas, draw_scene, bgcolor, phases):
        targets = self._targets
        try:
            for slot in phases:
                slot._oit_stage = 1
            with targets.opaque:
                draw_scene(bgcolor=bgcolor)
            if phases:
                with targets.accumulation:
                    canvas.context.set_color_mask(True, True, True, True)
                    canvas.context.clear(color=(0., 0., 0., 0.), depth=False)
                    for slot in phases:
                        slot._oit_stage = 2
                        slot.draw()
            reset_state(canvas.context)
            canvas.context.set_state(depth_test=False, depth_mask=False)
            program = targets.resolve
            program["use_ao"] = float(self.ssao)
            camera = canvas.view.camera
            matrix = camera._projection.matrix
            # Convert window depth differences to pixel-scale slopes.
            height = self._key[1]
            if camera.fov:
                projection = (height * abs(matrix[1, 1]) * .5, (1. - matrix[2, 2]) * .5, 1.)
            else:
                projection = (height * abs(matrix[1, 1] / matrix[2, 2]), 1., 0.)
            program["z_projection"] = projection
            program.draw("triangle_strip")
            canvas.context.flush_commands()
        finally:
            for slot in phases:
                slot._oit_stage = 0
            reset_state(canvas.context)
