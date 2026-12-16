"""元素片段的键线示意。位点顺序与放置模板一致。"""
from functools import lru_cache
from math import atan2, cos, hypot, pi, sin

from PySide6.QtCore import QPointF, QRectF, Qt
from PySide6.QtGui import QColor, QFont, QIcon, QPainter, QPen, QPixmap, QPolygonF

from core import ui_tokens as T
from core.elements import ELEMENTS
from .chemistry import COORDINATION_GEOMS, ELEMENT_FRAGMENTS


@lru_cache(maxsize=128)
def element_ink(symbol):
    """The same readable letter color in text, shortcut diagrams and wheels."""
    if symbol in T.ELEMENT_INK:
        return QColor(T.ELEMENT_INK[symbol])
    color = QColor(*ELEMENTS[symbol]["color"])
    # Keep the CPK hue while increasing contrast for pale colors on white.
    if color.lightnessF() > .62 or color.green() > 170:
        color.setHslF(color.hslHueF(), color.hslSaturationF(), .33)
    return color.toRgb()


@lru_cache(maxsize=512)
def fragment_icon(symbol, key, *, compact=False):
    fragment = ELEMENT_FRAGMENTS[key]
    w, h = (40, 32) if compact else (72, 52)
    pix = QPixmap(w * 3, h * 3)
    pix.fill(Qt.transparent)
    painter = QPainter(pix)
    painter.setRenderHint(QPainter.Antialiasing)
    painter.scale(3, 3)
    ink = QColor(T.TEXT_2)
    center = QPointF(w / 2, h / 2)
    font = QFont()
    font.setPixelSize((12 if len(symbol) == 1 else 10) if compact else 16)
    font.setBold(True)
    painter.setFont(font)
    label_half = painter.fontMetrics().horizontalAdvance(symbol) / 2
    weight = 1.1 if compact else 1.5
    scale = .68 if compact else 1.
    angles = []
    for (x, y, z), order in zip(COORDINATION_GEOMS[fragment.geometry]["vectors"], fragment.orders):
        dx, dy = x + 0.41 * z, -0.81 * y + 0.56 * z
        length = hypot(dx, dy)
        unit = QPointF(dx / length, dy / length)
        normal = QPointF(-unit.y(), unit.x())
        gap = max(7 if compact else 10, (label_half + 1.5) * abs(unit.x()))
        start = center + unit * gap
        reach = (15 + 8 * min(1, length)) * scale
        end = center + unit * min(max(gap + 4, reach), (h / 2 - 1.6) / max(.01, abs(unit.y())))
        angles.append(atan2(dy, dx) % (2 * pi))
        painter.setPen(QPen(ink, weight))
        if order == 1 and z > 0.32:
            painter.setBrush(ink)
            painter.drawPolygon(QPolygonF([start, end + normal * (2.4 * scale), end - normal * (2.4 * scale)]))
        elif order == 1 and z < -0.32:
            steps = 3 if compact else 5
            for step in range(1, steps + 1):
                point = start + (end - start) * (step / steps)
                half = normal * (step * 0.54)
                painter.drawLine(point - half, point + half)
        else:
            offsets = {0.5: (0,), 1: (0,), 2: (-1.6, 1.6), 3: (-2.8, 0, 2.8), 15: (-1.6, 1.6)}.get(order, (0,))
            for offset in offsets:
                offset *= .8 if compact else 1.
                style = Qt.DashLine if (order == 0.5 or (order == 15 and offset > 0)) else Qt.SolidLine
                painter.setPen(QPen(ink, weight, style))
                painter.drawLine(start + normal * offset, end + normal * offset)
    painter.setBrush(ink)
    painter.setPen(Qt.NoPen)
    for _ in range(fragment.lone_pairs):
        ordered = sorted(angles)
        gaps = [(b - a, a) for a, b in zip(ordered, ordered[1:] + [ordered[0] + 2 * pi])]
        gap, a = max(gaps)
        angle = (a + gap / 2) % (2 * pi)
        angles.append(angle)
        for delta in (-0.16, 0.16):
            dot = center + QPointF(cos(angle + delta), sin(angle + delta)) * (9 if compact else 13)
            radius = .95 if compact else 1.3
            painter.drawEllipse(dot, radius, radius)
    painter.setPen(element_ink(symbol))
    painter.drawText(QRectF(0, 0, w, h), Qt.AlignCenter, symbol)
    painter.end()
    return QIcon(pix)
