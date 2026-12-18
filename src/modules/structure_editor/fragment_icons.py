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


@lru_cache(maxsize=1)
def periodic_table_icon():
    """Miniature periodic table, legible even on a narrow parameter bar."""
    pix = QPixmap(84, 66)
    pix.fill(Qt.transparent)
    p = QPainter(pix)
    p.scale(3, 3)
    p.setRenderHint(QPainter.Antialiasing)
    p.setPen(Qt.NoPen)
    for x, first in enumerate((0, 1, 2, 2, 1, 0)):
        p.setBrush(QColor(T.ACCENT if x in (0, 1, 5) else T.TEXT_2))
        for row in range(first, 4):
            p.drawRoundedRect(QRectF(1 + x * 4.5, 2 + row * 4.5, 3.6, 3.6), .65, .65)
    p.end()
    pix.setDevicePixelRatio(3)
    return QIcon(pix)


@lru_cache(maxsize=5)
def group_icon(name):
    """Small structural formulas with the attachment bond on the left."""
    pix = QPixmap(204, 138)
    pix.fill(Qt.transparent)
    p = QPainter(pix)
    p.scale(3, 3)
    p.setRenderHint(QPainter.Antialiasing)
    p.setRenderHint(QPainter.TextAntialiasing)
    font = QFont("Segoe UI")
    font.setBold(True)

    def atom(x, y, label, symbol=None, size=13):
        font.setPixelSize(size)
        p.setFont(font)
        p.setPen(element_ink(symbol or label[0]))
        p.drawText(QRectF(x - 16, y - 10, 32, 20), Qt.AlignCenter, label)

    def bond(x, y, u, v, count=1):
        p.setPen(QPen(QColor(T.TEXT_2), 1.6, Qt.SolidLine, Qt.RoundCap))
        dx, dy = u-x, v-y
        length = (dx*dx + dy*dy)**.5
        for i in range(count):
            scale = (i - (count-1)/2) * 3.1 / length
            off = QPointF(-dy * scale, dx * scale)
            p.drawLine(QPointF(x, y)+off, QPointF(u, v)+off)

    if name == "Carbonyl":
        atom(30, 23, "C")
        bond(24, 19, 10, 10)
        bond(24, 27, 10, 36)
        bond(37, 23, 49, 23, 2)
        atom(56, 23, "O")
    elif name in ("Nitro", "Carboxy"):
        nitro = name == "Nitro"
        bond(4, 23, 17, 23)
        atom(24, 23, "N" if nitro else "C")
        if nitro:
            atom(28, 12, "+", "N", 9)
        bond(31, 19, 43, 11, 2)
        atom(51, 9, "O")
        bond(31, 27, 42, 34)
        atom(54, 36, "O⁻" if nitro else "OH", size=12)
    elif name == "Amino":
        bond(8, 23, 23, 23)
        atom(30, 23, "N")
        atom(44, 23, "H₂", size=12)
    elif name == "Cyano":
        bond(3, 23, 17, 23)
        atom(24, 23, "C")
        bond(31, 23, 48, 23, 3)
        atom(56, 23, "N")
    p.end()
    pix.setDevicePixelRatio(3)
    return QIcon(pix)
