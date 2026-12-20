"""One reusable, screen-facing text layer, independent of the molecular meshes."""
from functools import lru_cache

import numpy as np
from PySide6.QtGui import QColor, QFont, QFontMetricsF, QImage, QPainter, QPainterPath, QPen
from PySide6.QtCore import Qt
from vispy import gloo
from vispy.scene.visuals import create_visual_node
from vispy.visuals import Visual

_VERTEX = """
attribute vec3 a_pos;
attribute vec4 a_delta_uv;
attribute vec4 a_color;
varying vec2 v_uv;
varying vec4 v_color;
uniform vec2 u_scale;
void main() {
    vec4 center = $transform(vec4(a_pos,1.0));
    center.xy += a_delta_uv.xy * u_scale * center.w;
    gl_Position = center;
    v_uv = a_delta_uv.zw;
    v_color = a_color;
}
"""
_FRAGMENT = """
uniform sampler2D u_atlas;
varying vec2 v_uv;
varying vec4 v_color;
void main() {
    vec4 glyph = texture2D(u_atlas, v_uv);
    vec3 edge = v_color.r > 0.5 ? vec3(0.10,0.14,0.22) : vec3(1.0);
    gl_FragColor = vec4(mix(edge,v_color.rgb,glyph.r),glyph.a*v_color.a);
}
"""
_CELL, _EM = 48, 32
_COMMON = "".join(chr(i) for i in range(32, 127)) + "−±αβμ"


@lru_cache(maxsize=3)
def _atlas(chars):
    columns = 16
    rows = (len(chars) + columns - 1) // columns
    image = QImage(columns * _CELL, rows * _CELL, QImage.Format_RGBA8888)
    image.fill(Qt.transparent)
    font = QFont("Segoe UI")
    font.setBold(True)
    font.setPixelSize(_EM)
    metrics = QFontMetricsF(font)
    painter = QPainter(image)
    painter.setRenderHint(QPainter.TextAntialiasing)
    painter.setRenderHint(QPainter.Antialiasing)
    pen = QPen(QColor(Qt.black), 3.5)
    pen.setJoinStyle(Qt.RoundJoin)
    painter.setFont(font)
    positions = {}
    for i, ch in enumerate(chars):
        x, y = (i % columns)*_CELL, (i // columns)*_CELL
        width = metrics.horizontalAdvance(ch)
        glyph = QPainterPath()
        glyph.addText(x+(_CELL-width)/2,y+(_CELL+metrics.ascent()-metrics.descent())/2,font,ch)
        painter.strokePath(glyph,pen)
        painter.fillPath(glyph,QColor(Qt.white))
        positions[ch] = (width, x + _CELL/2, y + _CELL/2)
    painter.end()
    pixels = np.frombuffer(image.bits(), np.uint8).reshape(image.height(), image.width(), 4).copy()
    return pixels, positions


class _AtomTextVisual(Visual):
    def __init__(self):
        super().__init__(vcode=_VERTEX, fcode=_FRAGMENT)
        self._draw_mode = "triangles"
        self.set_gl_state("translucent", depth_test=False, depth_mask=False, cull_face=False)
        self._ids = None
        self._strings = self._chars = self._pos = self._color = None
        self.font_size = 9.
        self._layout = gloo.VertexBuffer()
        self._centers = gloo.VertexBuffer()
        self._inks = gloo.VertexBuffer()
        self.shared_program["a_delta_uv"] = self._layout
        self.shared_program["a_pos"] = self._centers
        self.shared_program["a_color"] = self._inks

    def set_labels(self, pos, texts, colors, size):
        if texts != self._strings:
            self._strings = list(texts)
            self._pos = self._color = None
            joined = "".join(texts)
            chars = _COMMON + "".join(sorted(set(joined).difference(_COMMON)))
            pixels, metrics = _atlas(chars)
            if self._chars != chars:
                self.shared_program["u_atlas"] = gloo.Texture2D(pixels, interpolation="linear")
                self._chars = chars
            glyphs = np.array([metrics[ch] for ch in joined], dtype="f4")
            lengths = np.array(list(map(len, texts)))
            self._ids = np.repeat(np.arange(len(texts)), lengths * 6)
            ids = self._ids[::6]
            offsets = np.r_[0, lengths.cumsum()]
            advance = np.r_[0., np.cumsum(glyphs[:,0], dtype=float)]
            center = (advance[offsets[:-1]] + advance[offsets[1:]]) * .5
            corners = np.array([[-1,-1],[1,-1],[1,1],[-1,-1],[1,1],[-1,1]], dtype="f4")
            quads = np.empty((len(joined), 6, 4), dtype="f4")
            half = np.column_stack((np.minimum(_CELL/2-1, glyphs[:,0]/2+3),
                                    np.full(len(ids), _CELL/2-1)))
            xy = corners[None,:,:] * half[:,None,:]
            quads[:,:,:2] = xy
            quads[:,:,0] += (advance[:-1]+glyphs[:,0]/2-center[ids])[:,None]
            quads[:,:,2:] = (xy + glyphs[:,None,1:]) / pixels.shape[1::-1]
            self._layout.set_data(quads.reshape(-1,4))
        if not np.array_equal(self._pos, pos):
            self._pos = pos.copy()
            self._centers.set_data(np.ascontiguousarray(pos[self._ids], dtype="f4"))
        if not np.array_equal(self._color, colors):
            self._color = colors.copy()
            self._inks.set_data(np.ascontiguousarray(colors[self._ids], dtype="f4"))
        self.font_size = size
        self.visible = True
        self.update()

    @staticmethod
    def _prepare_transforms(view):
        view.view_program.vert["transform"] = view.transforms.get_transform()

    def _prepare_draw(self, view):
        tr = view.transforms.get_transform("document", "render")
        pixel = (tr.map((1,1)) - tr.map((0,0)))[:2]
        self.shared_program["u_scale"] = tuple(pixel * (self.font_size * view.transforms.dpi / (72 * _EM)))


AtomText = create_visual_node(_AtomTextVisual)
