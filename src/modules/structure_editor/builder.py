# -*- coding: utf-8 -*-
"""Molecule editor palettes and placement controls shared across all layouts."""
from __future__ import annotations

from functools import lru_cache

from PySide6.QtCore import QEvent, QPoint, QPointF, QRect, QRectF, QSize, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QIcon, QPainter, QPen, QPixmap, QPolygonF
from PySide6.QtWidgets import (
    QAbstractButton, QApplication, QComboBox, QFrame, QGridLayout, QHBoxLayout, QLabel, QToolButton,
    QPushButton, QWidget,
)

from core import settings, ui_tokens as T
from display.editor_toolbar import DEFAULT_LAYOUT, LAYOUT_KEY, POSITIONS, preferences, saved_positions
from core.i18n import attach_retranslator, retranslate_tree, tr
from .editor_labels import active_fragment_name, shape_name
from display.ui_kit import IconButton, draw_line_icon, make_font



def _fragment_template(ref: str):
    """片段模板：内置条目按 SMILES 取预烘焙模板，自定义片段按键从用户片段库读取。"""
    from . import ring_library
    if ref.startswith("custom:"):
        from .fragment_library import FragmentLibrary
        try:
            return FragmentLibrary().structure(ref)
        except ValueError:
            return None
    return ring_library.get_ready_structure(ref)


@lru_cache(maxsize=96)
def _ring_preview_icon(smiles: str) -> QIcon:
    """将活跃环/片段的离线 2D SVG 渲染为清晰缩略图标（缓存复用）；自定义片段用三维投影缩略图。"""
    from PySide6.QtSvg import QSvgRenderer
    from . import ring_library
    from .icons import make_icon

    if smiles.startswith("custom:"):
        tpl = _fragment_template(smiles)
        if tpl is not None:
            from .fragment_picker import render_fragment_icon
            return render_fragment_icon(tpl, None, QSize(48, 34))
        return make_icon("fragment_ring", 20)
    try:
        svg = ring_library.depiction_svg(smiles, 48, 34)
        renderer = QSvgRenderer(svg)
        if renderer.isValid():
            pix = QPixmap(96, 68)
            pix.setDevicePixelRatio(2.0)
            pix.fill(Qt.GlobalColor.transparent)
            painter = QPainter(pix)
            painter.setRenderHint(QPainter.RenderHint.Antialiasing, True)
            renderer.render(painter, QRectF(1, 1, 46, 32))
            painter.end()
            return QIcon(pix)
    except Exception:  # noqa: BLE001
        pass
    return make_icon("fragment_ring", 20)


class _SplitPreviewCard(QAbstractButton):
    """顶部双区交互 2D 预览卡（单击主体 = 立即进入放置模式；双击、右键或点击右下角 ▾ = 弹出选择器）。"""

    primaryClicked = Signal()
    pickerRequested = Signal()

    def __init__(self, parent: QWidget | None = None, *, size: tuple[int, int] = (61, 46)):
        super().__init__(parent)
        self._active = False
        self._hovered = False
        self._hover_chevron = False
        self._pressed_in_chevron = False
        self.setFixedSize(size[0], size[1])
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setMouseTracking(True)
        self._primary_timer = QTimer(self)
        self._primary_timer.setSingleShot(True)
        self._primary_timer.timeout.connect(self._emit_primary)
        self.clicked.connect(self._on_clicked)

    def _chevron_rect(self) -> QRectF:
        w, h = float(self.width()), float(self.height())
        return QRectF(w - 19.0, h - 16.0, 18.0, 15.0)

    def _in_chevron(self, pos: QPointF) -> bool:
        return self._chevron_rect().contains(pos)

    def set_active(self, active: bool) -> None:
        active = bool(active)
        if self._active != active:
            self._active = active
            self.update()

    # 兼容外部使用 setChecked / isChecked 检查激活状态
    def setChecked(self, checked: bool) -> None:
        self.set_active(checked)

    def isChecked(self) -> bool:
        return self._active

    def open_picker(self) -> None:
        self.pickerRequested.emit()

    def _on_clicked(self) -> None:
        if self._pressed_in_chevron:
            self._pressed_in_chevron = False
            self.pickerRequested.emit()
        else:
            # 延迟到系统双击间隔之后再触发主动作：若期间发生双击则只弹出选择器，避免先放置片段
            self._primary_timer.start(max(120, QApplication.doubleClickInterval()))

    def _emit_primary(self) -> None:
        self.primaryClicked.emit()

    def mousePressEvent(self, event) -> None:
        if event.button() == Qt.MouseButton.RightButton:
            event.accept()
            self.pickerRequested.emit()
            return
        if event.button() == Qt.MouseButton.LeftButton:
            self._pressed_in_chevron = self._in_chevron(event.position())
        super().mousePressEvent(event)

    def mouseDoubleClickEvent(self, event) -> None:
        # 双击与右键一致：直接弹出元素 / 片段选择器（不调用基类，避免再次触发单击放置）
        if event.button() == Qt.MouseButton.LeftButton:
            event.accept()
            self._primary_timer.stop()
            self._pressed_in_chevron = False
            self.pickerRequested.emit()
            return
        super().mouseDoubleClickEvent(event)

    def mouseMoveEvent(self, event) -> None:
        in_ch = self._in_chevron(event.position())
        if in_ch != self._hover_chevron:
            self._hover_chevron = in_ch
            self.update()
        super().mouseMoveEvent(event)

    def enterEvent(self, event) -> None:
        self._hovered = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event) -> None:
        self._hovered = False
        self._hover_chevron = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, _event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform, True)

        rect = QRectF(self.rect()).adjusted(0.8, 0.8, -0.8, -0.8)
        if self._active:
            p.setPen(QPen(QColor(T.ACCENT_RING), 1.5))
            p.setBrush(QColor(T.ACCENT_SOFT))
        elif self._hovered:
            p.setPen(QPen(QColor(T.LINE_STRONG), 1.0))
            p.setBrush(QColor(T.SURFACE_ALT))
        else:
            p.setPen(QPen(QColor(T.LINE), 1.0))
            p.setBrush(QColor(T.SURFACE_SUNKEN))
        p.drawRoundedRect(rect, T.RADIUS_TILE, T.RADIUS_TILE)

        icon = self.icon()
        if not icon.isNull():
            icon.paint(p, QRect(4, 3, self.width() - 12, self.height() - 6), Qt.AlignmentFlag.AlignCenter)

        # 右下角常驻下拉角标 ▾（浅色底片 + 深色三角，悬停时加深）
        ch = self._chevron_rect()
        chip = ch.adjusted(1.0, 1.0, -1.5, -1.5)
        p.setPen(Qt.PenStyle.NoPen)
        if self._hover_chevron:
            p.setBrush(QColor(T.ACCENT_RING if self._active else T.LINE_STRONG))
        else:
            p.setBrush(QColor(T.ACCENT_BORDER if self._active else T.LINE))
        p.drawRoundedRect(chip, 4.0, 4.0)

        cx = chip.center().x()
        cy = chip.center().y() + 0.6
        tri = QPolygonF([
            QPointF(cx - 4.2, cy - 2.2),
            QPointF(cx + 4.2, cy - 2.2),
            QPointF(cx, cy + 2.8),
        ])
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(T.ACCENT if (self._active or self._hover_chevron) else T.TEXT_2))
        p.drawPolygon(tri)
        p.end()


_FragmentPreviewBtn = _SplitPreviewCard


class _ToolIconBtn(QToolButton):
    """38×38 圆角纯图标分子编辑按钮（无文字标签，清晰悬停与激活态）。"""

    def __init__(
        self,
        icon: QIcon,
        tooltip: str,
        parent: QWidget | None = None,
        *,
        checkable: bool = False,
        size: tuple[int, int] = (38, 38),
    ):
        super().__init__(parent)
        self.setObjectName("builderIconBtn")
        self.setIcon(icon)
        self.setIconSize(QSize(21, 21))
        self.setFixedSize(size[0], size[1])
        self.setCheckable(checkable)
        self.setToolTip(tooltip)
        self.setAccessibleName(tooltip.split(" (", 1)[0])
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setStyleSheet(
            f"QToolButton#builderIconBtn {{"
            f"  background: {T.SURFACE}; border: 1px solid {T.LINE};"
            f"  border-radius: {T.RADIUS_TILE}px; padding: 0px;"
            f"}}"
            f"QToolButton#builderIconBtn:hover:enabled {{"
            f"  background: {T.SURFACE_ALT}; border-color: {T.LINE_STRONG};"
            f"}}"
            f"QToolButton#builderIconBtn:pressed:enabled {{"
            f"  background: {T.ACCENT_SOFT}; border-color: {T.ACCENT_RING};"
            f"}}"
            f"QToolButton#builderIconBtn:checked {{"
            f"  background: {T.ACCENT_SOFT}; border: 1.5px solid {T.ACCENT_RING};"
            f"}}"
            f"QToolButton#builderIconBtn:disabled {{"
            f"  background: {T.SURFACE_SUNKEN}; border-color: transparent;"
            f"}}"
        )


class _Grip(QWidget):
    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        p.setPen(Qt.NoPen)
        p.setBrush(QColor(T.TEXT_3))
        center = QPointF(11 if self.width() > 45 else self.width() / 2, self.height() / 2)
        for x in (-2.5, 2.5):
            for y in (-5, 0, 5):
                p.drawEllipse(center + QPointF(x, y), 1.4, 1.4)
        if self.width() > 45:
            p.setPen(QColor(T.TEXT_2))
            p.setFont(make_font(8.5, 600))
            p.drawText(self.rect().adjusted(22, 0, -1, 0), Qt.AlignVCenter,
                       p.fontMetrics().elidedText(tr("分子编辑"), Qt.ElideRight, self.width() - 23))
        p.end()


def position_parameter(widget, anchor):
    parent = widget.parentWidget()
    if parent is None or anchor.parentWidget() is not parent:
        return
    widget.adjustSize()
    gap = 8
    cx, cy = anchor.geometry().center().x(), anchor.geometry().center().y()
    if anchor.kind == "horizontal":
        x = cx - widget.width() // 2
        y = anchor.y() + anchor.height() + gap if cy <= parent.height() / 2 else anchor.y() - widget.height() - gap
    else:
        x = anchor.x() + anchor.width() + gap if cx <= parent.width() / 2 else anchor.x() - widget.width() - gap
        y = anchor.y()
    widget.move(max(0, min(x, parent.width() - widget.width())),
                max(0, min(y, parent.height() - widget.height())))
    widget.raise_()


class _Parameters(QFrame):
    def __init__(self, owner, parent):
        super().__init__(parent)
        self.owner = owner
        self.setObjectName("editorParameters")
        self.setAttribute(Qt.WA_NoMousePropagation)
        self.setStyleSheet(f"QFrame#editorParameters {{background:{T.SURFACE}; border:1px solid {T.LINE}; border-radius:9px;}}")
        from .element_bar import ElementBar
        self.grid = QGridLayout(self)
        self.grid.setContentsMargins(6, 5, 6, 5)
        self.grid.setSpacing(6)
        self.quick = ElementBar(owner, self)
        self.quick.editRequested.connect(owner._builder.edit_elements)
        self.grid.addWidget(self.quick, 0, 0)
        self.controls = QWidget(self)
        row = QHBoxLayout(self.controls)
        row.setContentsMargins(0, 0, 0, 0)
        row.setSpacing(5)
        self.grid.addWidget(self.controls, 0, 1)
        self._wrap = False
        self.pick = QPushButton(self)
        self.pick.clicked.connect(self._pick)
        row.addWidget(self.pick)
        self.fill = QComboBox(self)
        for key, label in (("hydrogens", tr("补氢")), ("guides", tr("空键")), ("bare", tr("留空"))):
            self.fill.addItem(label, key)
        self.fill.activated.connect(self._fill)
        row.addWidget(self.fill)
        close = IconButton(draw_line_icon("close", 13), tr("退出放置"), self, size=22)
        close.clicked.connect(owner._cancel_place_mode)
        row.addWidget(close)

    def _pick(self):
        if self.owner._place_mode == "ring":
            self.owner._open_ring_library()
        else:
            self.owner._builder_choose_element_and_place()

    def _fill(self):
        self.owner._placement_fill = self.fill.currentData()
        self.owner._refresh_builder()

    def refresh(self, palette):
        vc = self.owner
        element = vc._place_mode == "element"
        if element:
            label = f"{vc._active_element} · {shape_name(vc._active_fragment)}"
            self.fill.setCurrentIndex(self.fill.findData(vc._placement_fill))
        else:
            label = active_fragment_name(vc) + vc._ring_site_caption()
        host_width = self.parentWidget().width()
        if palette.kind != "horizontal":
            host_width = max(palette.x(), host_width - palette.geometry().right())
        available = max(200, host_width - 34)
        self.quick.setVisible(element)
        if element:
            self.quick.refresh(palette.config.get("quick_elements"), available)
        self.fill.setVisible(element)
        if element:
            self.fill.setMinimumWidth(max(self.fill.fontMetrics().horizontalAdvance(self.fill.itemText(i))
                                          for i in range(self.fill.count())) + 66)
        self.pick.setToolTip(label)
        fm = self.pick.fontMetrics()
        # A first click can change this label. Keep the shortcuts under the
        # pointer until the second click, even when the next label is shorter.
        limit = max(36, min(175, available - 165))
        suffix = " ▾"
        text = fm.elidedText(label, Qt.ElideRight, limit) + suffix
        self.pick.setText(text)
        width = limit + fm.horizontalAdvance(suffix) if element else fm.horizontalAdvance(text)
        self.pick.setFixedWidth(width + 28)
        self.controls.layout().activate()
        wrap = element and self.quick.sizeHint().width() + self.controls.sizeHint().width() + 6 > available
        if wrap != self._wrap:
            self._wrap = wrap
            self.grid.addWidget(self.controls, int(wrap), int(not wrap))
        self.grid.activate()
        self.show()
        position_parameter(self, palette)


class BuilderPalette(QFrame):
    """One set of live buttons, rearranged without rebuilding the editor or its tools."""
    visibilityChanged = Signal(bool)
    moved = Signal()
    elementsChanged = Signal(list)

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setAttribute(Qt.WA_NoMousePropagation)
        self.setObjectName("builderPalette")
        self.setAttribute(Qt.WA_StyledBackground)
        self.setStyleSheet(f"QFrame#builderPalette {{background:{T.SURFACE}; border-radius:11px; border:1px solid {T.LINE_STRONG};}}")
        self._host = self._drag_origin = self._user_pos = self.parameters = self.wheel = None
        self._handle = _Grip(self)
        self._handle.setCursor(Qt.OpenHandCursor)
        self._handle.setToolTip(tr("拖动工具栏，双击归位"))
        self._handle.installEventFilter(self)
        self.close_button = IconButton(draw_line_icon("close", 12, T.TEXT_3), tr("隐藏分子编辑面板"), self, size=20)
        self.close_button.clicked.connect(self.hide)
        self.home = IconButton(draw_line_icon("reset_view", 14), tr("当前布局归位"), self, size=20)
        self.home.clicked.connect(self.reset_position)
        self.more = IconButton(draw_line_icon("more", 16), tr("更多"), self, size=22)
        self.more.clicked.connect(self._show_more)
        self.kind = DEFAULT_LAYOUT
        self._size_key = None
        self.lines = []

    def bind(self, vc):
        from .tool_wheel import WheelController
        from .wheel_tools import group_for, remember
        self.owner = vc
        self.tools = {"element": vc._preview_btn, "ring": vc._ring_btn, **vc._builder_btns,
                      **vc._sel_mode_btns, **vc._sel_action_btns}
        self._update_labels()
        attach_retranslator(self)
        for name, button in self.tools.items():
            if name not in ("element", "ring"):
                button.clicked.connect(lambda checked=False, k=name: remember(group_for(k), k))
        self.wheel = WheelController(self, vc)
        self.configure()

    def _update_labels(self):
        self.labels = dict(zip(self.owner._builder_btns, (
            tr("补氢"), tr("删除"), tr("手性"), tr("键长"), tr("键角"), tr("二面角"),
            tr("优化"), tr("优化氢"), tr("导入"), tr("变换"), tr("撤销"), tr("重做"))))

    def on_language_changed(self):
        self.cancel_gesture()
        self._update_labels()
        for button in self.owner._builder_btns.values():
            button.setAccessibleName(button.toolTip().split(" (", 1)[0])
        self._size_key = None
        if self.parameters is not None:
            retranslate_tree(self.parameters)
        self.reposition()
        self.owner._refresh_builder()
        if self.isVisible() and self.owner._place_mode:
            self.owner._show_placement_hint()

    def configure(self):
        self.cancel_gesture()
        self.config = preferences()
        self.kind = self.config["layout"]
        self.side = self.config["sides"][self.kind]
        pos = saved_positions().get(self.kind)
        self._user_pos = QPoint(*pos) if pos is not None else None
        self._size_key = None
        self.reposition()
        self.wheel.set_enabled(self.config["mode"] == "modern")
        self.owner._refresh_builder()

    def edit_elements(self):
        from .element_bar import ElementPreferences

        dlg = ElementPreferences(self.config.get("quick_elements"), self)
        if dlg.exec():
            config = preferences()
            config["quick_elements"] = dlg.value()
            settings.set(LAYOUT_KEY, config)
            self.elementsChanged.emit(dlg.value())
            self.configure()
        dlg.deleteLater()

    def _show_more(self):
        from .wheel_tools import show_more_menu
        show_more_menu(self)

    def reset_position(self):
        positions = saved_positions()
        positions.pop(self.kind, None)
        settings.set(POSITIONS, positions)
        self._user_pos = None
        self.reposition()

    def _arrange(self, width, height):
        key = self.kind, min(width, 900), min(height, 640)
        if key == self._size_key:
            return
        self._size_key = key
        self.lines = []
        visible = set()
        def place(widget, x, y, w, h):
            widget.setFixedSize(w, h)
            widget.move(x, y)
            widget.show()
        def tool(name, x, y, w, h, *, caption=False):
            btn = self.tools[name]
            visible.add(name)
            if isinstance(btn, _ToolIconBtn):
                btn.setToolButtonStyle(Qt.ToolButtonTextBesideIcon if caption else Qt.ToolButtonIconOnly)
                btn.setText(self.labels[name] if caption else "")
                btn.setFont(make_font(8.5, 500))
                size = 16 if caption or h < 32 else 20
                btn.setIconSize(QSize(size, size))
            place(btn, x, y, w, h)

        actions = list(self.owner._builder_btns)
        select = list(self.owner._sel_mode_btns)
        contextual = list(self.owner._sel_action_btns)
        if self.kind in ("classic", "double"):
            double = self.kind == "double"
            w = 182 if double else 148
            place(self._handle, 2, 0, w - 71, 28)
            for i, b in enumerate((self.more, self.home, self.close_button)):
                place(b, w - 68 + i * 21, 4, 20, 20)
            self.lines.append((8, 28, w - 8, 28))
            y = 35
            def row(names, size, text=False):
                nonlocal y
                bw = (w - 18 - 5 * (len(names) - 1)) // len(names)
                for j, name in enumerate(names):
                    tool(name, 9 + j * (bw + 5), y, bw, size, caption=text)
                y += size + 5
            if double:
                for name in ("element", "ring"):
                    row([name], 39)
            else:
                row(["element", "ring"], 46)
            def divide():
                nonlocal y
                self.lines.append((10, y + 1, w - 10, y + 1))
                y += 8
            divide()
            if double:
                bh = max(26, min(34, (height - 280) // 6))
                for pair in (("add_h", "delete_item"), ("chirality", "import_smiles"),
                             ("bond_len", "bond_angle"), ("dihedral", "gimbal"),
                             ("optimize", "clean_h")):
                    row(pair, bh, True)
                    if pair[0] in ("chirality", "dihedral"):
                        divide()
            else:
                for i in range(0, 12, 3):
                    row(actions[i:i+3], max(27, min(38, (height - 246) // 4)))
            divide()
            for i in (0, 2):
                row(contextual[i:i+2], 24)
            row(select, 28)
            if double:
                row(["undo", "redo"], bh, True)
            h = y + 3
        else:
            horizontal = self.kind == "horizontal"
            span = width if horizontal else height
            groups = [["element", "ring"], ["bond_len", "bond_angle", "dihedral"],
                      ["add_h", "delete_item", "gimbal", "optimize"], select, ["undo", "redo"]]
            if horizontal and span > 740:
                groups[2] += ["clean_h", "chirality", "import_smiles"]
            if span < 540:
                groups[3] = ["rotate"]
                groups[2].remove("optimize")
            if span < 415:
                groups[1] = ["bond_len"]
                groups[-1] = []
            groups = [group for group in groups if group]
            size = min(38, max(23, (span - 122 - 7 * len(groups)) // sum(map(len, groups)) - 3))
            cross = 46
            def box(x, length):
                return (x, 4, length, cross - 8) if horizontal else (4, x, cross - 8, length)
            place(self._handle, *box(1, 17))
            x = 20
            for gi, group in enumerate(groups):
                if gi:
                    self.lines.append((x+2, 9, x+2, cross-9) if horizontal else (9, x+2, cross-9, x+2))
                    x += 7
                for name in group:
                    n = size + (9 if name in ("element", "ring") else 0)
                    tool(name, *box(x, n))
                    x += n + 3
            for b in (self.more, self.home, self.close_button):
                place(b, x, 12, 22, 22) if horizontal else place(b, 12, x, 22, 22)
                x += 24
            w, h = (x + 1, cross) if horizontal else (cross, x + 1)
        for name in self.tools.keys() - visible:
            self.tools[name].hide()
        self.setFixedSize(w, h)
        self.update()

    def paintEvent(self, event):
        super().paintEvent(event)
        p = QPainter(self)
        p.setPen(QColor(T.LINE))
        for line in self.lines:
            p.drawLine(*line)
        p.end()

    def widget(self):
        return self

    def isFloating(self):
        return True

    def attach_to(self, host):
        if self._host is not None and self._host is not host:
            self.detach()
        self._host = host
        if self.parentWidget() is not host:
            self.setParent(host)
        host.installEventFilter(self)
        self.reposition()

    def detach(self, fallback_parent=None):
        self.cancel_gesture()
        if self._host is not None:
            self._host.removeEventFilter(self)
            self._host = None
        self.hide()
        if self.parameters is not None:
            self.parameters.deleteLater()
            self.parameters = None
        self.setParent(fallback_parent)

    def cancel_gesture(self):
        self._drag_origin = None
        self._handle.setCursor(Qt.OpenHandCursor)
        if not self.wheel:
            return
        self.wheel.cancel()
        for card in (self.owner._preview_btn, self.owner._ring_btn):
            card._primary_timer.stop()

    def refresh_parameters(self):
        mode = getattr(getattr(self, "owner", None), "_place_mode", None)
        if (self._host is not None and self.isVisible()
                and (mode == "element" or mode == "ring" and self.kind in ("horizontal", "vertical"))):
            if self.parameters is None:
                self.parameters = _Parameters(self.owner, self._host)
            self.parameters.refresh(self)
        elif self.parameters is not None:
            self.parameters.hide()

    def _clamp(self, pos):
        host = self._host or self.parentWidget()
        if host is None:
            return pos
        return QPoint(max(4, min(pos.x(), host.width() - self.width() - 4)),
                      max(4, min(pos.y(), host.height() - self.height() - 4)))

    def reposition(self):
        host = self._host or self.parentWidget()
        w, h = (host.width(), host.height()) if host else (900, 640)
        self._arrange(w, h)
        if not host:
            return
        x = {"left": 12, "right": w - self.width() - 12}.get(self.side, (w - self.width()) // 2)
        y = {"top": 12, "bottom": h - self.height() - 12}.get(self.side, (h - self.height()) // 2)
        self.move(self._clamp(self._user_pos if self._user_pos is not None else QPoint(x, y)))
        if not self.isHidden():
            self.raise_()
        self.refresh_parameters()
        self.moved.emit()

    def showEvent(self, event):
        super().showEvent(event)
        self.reposition()
        if self.wheel:
            self.wheel.set_enabled(self.config["mode"] == "modern")
        self.visibilityChanged.emit(True)

    def hideEvent(self, event):
        self.cancel_gesture()
        if self.wheel:
            self.wheel.set_enabled(False)
        if self.parameters is not None:
            self.parameters.hide()
        super().hideEvent(event)
        self.visibilityChanged.emit(False)

    def eventFilter(self, obj, event):
        et = event.type()
        if obj is self._host and et in (QEvent.Resize, QEvent.Show):
            self.reposition()
        elif obj is self._handle:
            if et == QEvent.MouseButtonDblClick and event.button() == Qt.LeftButton:
                self._drag_origin = None
                self._handle.setCursor(Qt.OpenHandCursor)
                self.reset_position()
                return True
            if et == QEvent.MouseButtonPress and event.button() == Qt.LeftButton:
                self._drag_origin = event.globalPosition().toPoint() - self.pos()
                self._handle.setCursor(Qt.ClosedHandCursor)
                return True
            if et == QEvent.MouseMove and self._drag_origin is not None:
                self._user_pos = self._clamp(event.globalPosition().toPoint() - self._drag_origin)
                self.move(self._user_pos)
                self.refresh_parameters()
                self.moved.emit()
                return True
            if et == QEvent.MouseButtonRelease and self._drag_origin is not None:
                self._drag_origin = None
                self._handle.setCursor(Qt.OpenHandCursor)
                if self._user_pos is not None:
                    positions = saved_positions()
                    positions[self.kind] = [self.x(), self.y()]
                    settings.set(POSITIONS, positions)
                return True
        return super().eventFilter(obj, event)


class BuilderMixin:
    """悬浮分子编辑工具盘的装配、实时状态同步与交互调度。"""

    _ATOM_TOOLS = {
        "element": ("改元素", 1),
        "chirality": ("手性反转", 1),
        "delete_bond": ("删除键", 2),
        "delete_atom": ("删除原子", 1),
    }

    def builder_dock(self) -> BuilderPalette:
        """返回悬浮分子编辑工具盘（缓存复用）。"""
        if getattr(self, "_builder_dock", None) is not None:
            return self._builder_dock
        palette = self._build_palette()
        self._builder_dock = palette
        return palette

    def builder_panel(self) -> BuilderPalette:
        return self.builder_dock()

    def install_editor_docks(self, window):
        self._win = window
        palette = self.builder_dock()
        host = getattr(self.canvas, "native", None) or window
        palette.attach_to(host)
        palette.show()

    def show_atom_groups(self):
        if getattr(self, "open_atom_groups", None):
            self.open_atom_groups()
            return
        from display.workspace_docks import FloatingToolCard
        from .atom_groups import AtomGroupPanel
        if getattr(self, "_group_dock", None) is None:
            panel = AtomGroupPanel(self, selection_mode_setter=self._set_tool_mode)
            card = FloatingToolCard("原子群", width=740, anchor="bottom", external=True)
            card.setWidget(panel)
            if hasattr(panel, "attach_header"):
                panel.attach_header(card)
            card.visibilityChanged.connect(panel.set_dock_visible)
            self._group_dock = card
        host = getattr(self.canvas, "native", None) or self._win
        self._group_dock.attach_to(host)
        self._group_dock.show()

    def _build_palette(self) -> BuilderPalette:
        from .icons import make_icon

        palette = BuilderPalette()
        self._builder_btns: dict[str, object] = {}

        self._preview_btn = _SplitPreviewCard(palette, size=(61, 46))
        self._preview_btn.setToolTip(tr("当前元素与配位片段 (E)"))
        self._preview_btn.primaryClicked.connect(self._builder_pick_element)
        self._preview_btn.pickerRequested.connect(self._builder_choose_element_and_place)

        self._ring_btn = _SplitPreviewCard(palette, size=(61, 46))
        self._ring_btn.setToolTip(tr("当前片段 (F)"))
        self._ring_btn.primaryClicked.connect(self._builder_ring_clicked)
        self._ring_btn.pickerRequested.connect(self._open_ring_library)
        specs = (
            ("add_h", make_icon("add_h", 20), tr("一键补氢（有选区仅补选区） (H)"), False, self._run_add_hydrogens),
            ("delete_item", make_icon("delete_item", 20), tr("删除原子 / 引导空键 (X)"), True, self._builder_delete_clicked),
            ("chirality", make_icon("chirality", 20), tr("手性反转 (I)"), True, lambda: self._start_atom_tool("chirality")),
            ("bond_len", make_icon("bond_len", 20), tr("键长与键级 (B)"), True, lambda: self._builder_measure("bond")),
            ("bond_angle", make_icon("bond_angle", 20), tr("键角"), True, lambda: self._builder_measure("angle")),
            ("dihedral", make_icon("dihedral", 20), tr("二面角"), True, lambda: self._builder_measure("dihedral")),
            ("optimize", make_icon("optimize", 20), tr("力场优化 (G)"), False, self._optimize),
            ("clean_h", make_icon("clean_h", 20), tr("仅优化氢原子位置"), False, self._clean_hydrogens),
            ("import_smiles", make_icon("import_2d", 20), tr("从 2D 结构式导入"), False, self._structure2d_import_dialog),
            ("gimbal", make_icon("gimbal", 20), tr("三维万向节 (W)"), True, self.toggle_gimbal),
            ("undo", draw_line_icon("undo", 18, T.TEXT_2), tr("撤销 (Ctrl+Z)"), False, self._undo),
            ("redo", draw_line_icon("redo", 18, T.TEXT_2), tr("重做 (Ctrl+Y)"), False, self._redo),
        )
        for key, icon, tip, checkable, handler in specs:
            btn = _ToolIconBtn(icon, tip, palette, checkable=checkable)
            btn.clicked.connect(lambda _=False, f=handler: f())
            self._builder_btns[key] = btn

        self._sel_mode_btns: dict[str, _ToolIconBtn] = {}
        for mode, icon_name, tip in (
            ("rotate", "cursor", tr("点选 / 旋转")),
            ("box", "box_select", tr("框选原子")),
            ("lasso", "lasso", tr("自由形状套索选择")),
        ):
            sbtn = _ToolIconBtn(
                draw_line_icon(icon_name, 16, T.TEXT_2), tip, palette, checkable=True, size=(38, 28)
            )
            sbtn.setIconSize(QSize(16, 16))
            sbtn.clicked.connect(lambda _=False, m=mode: self._set_tool_mode(m))
            self._sel_mode_btns[mode] = sbtn
        palette.sync_selection_mode = self._sync_palette_selection_mode  # type: ignore[attr-defined]

        self._sel_action_btns: dict[str, QPushButton] = {}
        act_btn_style = (
            f"QPushButton {{ background: {T.SURFACE_ALT}; color: {T.TEXT_2};"
            f" border: 1px solid {T.LINE_STRONG}; border-radius: 5px;"
            " font-size: 8pt; font-weight: 500; padding: 0 2px; }"
            f"QPushButton:hover:enabled {{ background: {T.ACCENT_SOFT}; color: {T.ACCENT_HOVER};"
            f" border-color: {T.ACCENT}; }}"
            f"QPushButton:disabled {{ background: {T.SURFACE_SUNKEN}; color: {T.TEXT_3};"
            f" border-color: {T.LINE}; }}"
        )
        sel_actions = (
            ("center_el", tr("中心放原子"), tr("选中 ≥2 个原子后，在选区几何中心放置当前活跃元素"), self._place_element_at_selection_center),
            ("center_frag", tr("中心放片段"), tr("选中 ≥2 个原子后，在选区几何中心放置当前活跃片段"), self._place_ring_at_selection_center),
            ("fuse_sel", tr("并环合并"), tr("选中 ≥2 个原子后，执行并环或重叠片段焊合"), self._fuse_or_merge),
            ("freeze_sel", tr("冻结/解冻"), tr("选中原子后，切换所选原子的坐标冻结状态"), self._toggle_freeze_selected),
        )
        for akey, albl, atip, ahandler in sel_actions:
            abtn = QPushButton(albl, palette)
            abtn.setFixedSize(61, 23)
            abtn.setCursor(Qt.CursorShape.PointingHandCursor)
            abtn.setToolTip(atip)
            abtn.setStyleSheet(act_btn_style)
            abtn.setEnabled(False)
            abtn.clicked.connect(lambda _=False, f=ahandler: f())
            self._sel_action_btns[akey] = abtn

        palette.moved.connect(self._sync_measure_position)

        # 隐藏兼容占位（防外部代码访问 _builder_hint）
        self._builder_hint = QLabel(palette)
        self._builder_hint.hide()
        self._builder = palette
        palette.bind(self)
        return palette

    def _sync_palette_selection_mode(self, mode: str, _count: int = 0) -> None:
        sbtns = getattr(self, "_sel_mode_btns", None)
        if not sbtns:
            return
        for key, btn in sbtns.items():
            btn.setChecked(key == mode)

    def _sync_measure_position(self) -> None:
        mp = getattr(self, "_measure_panel", None)
        palette = getattr(self, "_builder_dock", None)
        if mp is not None and palette is not None and mp.isVisible():
            mp.position_beside(palette)

    # ------------------------------------------------------------ 模式与动作调度

    def _builder_pick_element(self):
        from .wheel_tools import remember
        remember("element", self._active_element, self._active_fragment)
        self._enter_place_mode("element")

    def _builder_choose_element_and_place(self):
        def _picked(sym):
            self._active_element = sym
            self._enter_place_mode("element")
        self._element_dialog(on_pick=_picked)

    def _builder_ring_clicked(self):
        # 保留用户上次选择的活跃环/片段，不再强制重置回“苯”；点击主体立即进入放置模式
        if not getattr(self, "_active_ring", None) or not getattr(self, "_active_ring_smi", None):
            self._active_ring = "苯"
            self._active_ring_smi = "c1ccccc1"
            self._active_ring_site = None
        if getattr(self, "_active_ring_key", None):
            from .wheel_tools import remember
            remember("ring", self._active_ring_key, getattr(self, "_active_ring_site", None) or [0, None])
        if len(self._selected) == 1 and self._place_mode != "ring":
            anchor = self._selected[0]
            self._place_ring_at(anchor_idx=anchor)
            self._enter_place_mode("ring")
            return
        self._enter_place_mode("ring")

    def _open_ring_library(self):
        self._fragment_dialog()

    def _ring_site_caption(self) -> str:
        """当前片段连接位点的简短说明（如「 · 连接位点 O2」）；未指定或模板未就绪时返回空串。"""
        site = getattr(self, "_active_ring_site", None)
        smi = getattr(self, "_active_ring_smi", None)
        if site is None or not smi:
            return ""
        try:
            from .fragment_picker import site_caption
            tpl = _fragment_template(smi)
            if tpl is None:
                return ""
            return tr(" · 连接位点 {site}", site=site_caption(tpl, site))
        except Exception:  # noqa: BLE001
            return ""

    def _fragment_anchor(self):
        if len(self._selected) == 1 and not (self._place_mode or self._atom_tool or self.measure_mode):
            return self._selected[0]
        return None

    def _select_fragment_template(self, name, smiles, anchor, site=None):
        self._fragment_loading = None
        self._active_ring = name
        self._active_ring_smi = smiles
        self._active_ring_site = list(site) if isinstance(site, (tuple, list)) else site
        self._enter_place_mode("ring")
        if self.struct.n_atoms == 0 or anchor is not None:
            self._place_ring_at(anchor_idx=anchor)

    def _builder_delete_clicked(self):
        if self._atom_tool == "delete_atom":
            self._cancel_atom_tool()
            self._status(tr("已退出连续删除模式"))
            return
        picks = list(self._selected) if not self._atom_tool and not self.measure_mode else []
        self._set_tool_mode("rotate")
        self._atom_tool = "delete_atom"
        self._selected = []
        if picks:
            self._apply_atom_tool(picks)
        else:
            self._draw_selection()
            self._status(tr("连续删除原子：请点选原子，按 Esc 退出。"))
        self._refresh_builder()

    def _enter_place_mode(self, mode: str):
        self.canvas.native.setFocus()
        self._tool_mode = "rotate"
        if self._atom_tool:
            self._cancel_atom_tool()
        if self.gimbal_active():
            self._deactivate_gimbal()
        if getattr(self, "_measure_panel", None) is not None and self.measure_mode is not None:
            self._measure_panel.set_mode(None)
        self._place_mode = mode
        self._show_placement_hint()
        self._refresh_builder()

    def _show_placement_hint(self):
        if self._place_mode == "element":
            self._status(tr("{el} · 单击放置或延伸，Alt + 单击替换，Esc 退出", el=self._active_element))
        elif self._place_mode == "ring":
            self._status(tr("{name}{site} · 单击放置或接入，Esc 退出",
                            name=active_fragment_name(self), site=self._ring_site_caption()))

    def _cancel_place_mode(self):
        self._place_mode = None
        self._fragment_loading = None
        self._refresh_builder()

    def _builder_measure(self, mode: str, *, force_open: bool = False):
        self._place_mode = None
        if self.gimbal_active():
            self._deactivate_gimbal()
        if mode == "order":
            mode = "bond"
        palette = self.builder_dock()
        mp = self.measure_panel()
        host = palette.parentWidget() or getattr(self.canvas, "native", None)
        if host is not None and mp.parentWidget() is not host:
            mp.setParent(host)
        if self.measure_mode == mode and not force_open:
            mp.set_mode(None)
        else:
            if palette.isHidden():
                palette.show()
            mp.set_mode(mode, force_open=force_open)
            mp.position_beside(palette)
        self.canvas.native.setFocus()

    def _start_atom_tool(self, tool):
        self._place_mode = None
        if getattr(self, "_measure_panel", None) is not None and self.measure_mode is not None:
            self._measure_panel.set_mode(None)
        if self._atom_tool == tool:
            self._cancel_atom_tool()
            return
        title, count = self._ATOM_TOOLS[tool]
        self._set_tool_mode("rotate")
        self._atom_tool = tool
        if len(self._selected) == count:
            self._apply_atom_tool(list(self._selected))
        else:
            self._selected.clear()
            self._draw_selection()
            self._status(tr("{tool} · 选择 {count} 个原子，Esc 取消", tool=tr(title), count=count))
        self._refresh_builder()

    def _cancel_atom_tool(self):
        self._atom_tool = None
        self._selected.clear()
        self._draw_selection()
        self._refresh_builder()

    def _apply_atom_tool(self, picks):
        tool = self._atom_tool
        if tool == "delete_atom":
            self._mutate("连续删除已启用", lambda: self._delete_atoms(picks), recenter=False)
            return
        if tool == "delete_bond" and self.struct.bond_order(*picks) <= 0:
            self._selected = picks[:1]
            self._draw_selection()
            self._status(tr("这两个原子没有成键。请选择与第一个原子相连的原子"))
            return
        self._atom_tool = None
        self._draw_selection()
        if tool == "element":
            self._element_dialog(picks[0])
        elif tool == "delete_bond":
            self._mutate("删除键", lambda: self.struct.remove_bond(*picks))
        elif tool == "chirality":
            from .chemistry import invert_local_chirality

            result = self.struct.copy()
            try:
                invert_local_chirality(result, picks[0])
            except ValueError as exc:
                self._status(str(exc))
                return
            self._mutate("手性反转", lambda: setattr(self, "struct", result))

    def _refresh_builder(self):
        if getattr(self, "selection_tools_changed", None):
            self.selection_tools_changed()
        btns = getattr(self, "_builder_btns", None)
        if not btns:
            return

        from .fragment_icons import fragment_icon

        pmode = getattr(self, "_place_mode", None)
        m_mode = getattr(self, "measure_mode", None)
        el = getattr(self, "_active_element", "C")
        frag_key = getattr(self, "_active_fragment", "tetrahedral")
        frag_icon = fragment_icon(el, frag_key)
        frag_lbl = shape_name(frag_key)

        if hasattr(self, "_preview_btn"):
            self._preview_btn.setIcon(frag_icon)
            self._preview_btn.set_active(pmode == "element" or self._atom_tool == "element")
            self._preview_btn.setToolTip(tr("当前元素与配位片段 {element} · {shape} (E)", element=el, shape=frag_lbl))

        if hasattr(self, "_ring_btn"):
            rn = active_fragment_name(self)
            smi = getattr(self, "_active_ring_smi", "c1ccccc1")
            self._ring_btn.setIcon(_ring_preview_icon(smi))
            self._ring_btn.setChecked(pmode == "ring")
            self._ring_btn.setToolTip(tr("当前片段 {name}{site} (F)", name=rn, site=self._ring_site_caption()))

        for key, mode in (("bond_len", "bond"), ("bond_angle", "angle"), ("dihedral", "dihedral")):
            btns[key].setChecked(m_mode == mode)

        for key, tool in (("chirality", "chirality"), ("delete_item", "delete_atom")):
            btns[key].setChecked(self._atom_tool == tool)
            if key == "delete_item":
                btns[key].setEnabled(
                    self.struct.n_atoms >= 1
                    or bool(getattr(self.struct, "open_valences", None))
                    or self._atom_tool == tool
                )
            else:
                btns[key].setEnabled(self.struct.n_atoms >= self._ATOM_TOOLS[tool][1])

        btns["gimbal"].setChecked(self.gimbal_active())
        btns["gimbal"].setEnabled(self.struct.n_atoms > 0)
        btns["optimize"].setEnabled(self.struct.n_atoms > 0)
        if "clean_h" in btns:
            btns["clean_h"].setEnabled(any(a.symbol == "H" for a in self.struct.atoms))
        btns["add_h"].setEnabled(self.struct.n_atoms > 0)
        if "undo" in btns:
            btns["undo"].setEnabled(bool(getattr(self, "_history", None)) or getattr(self, "_live_snapshot", None) is not None)
        if "redo" in btns:
            btns["redo"].setEnabled(bool(getattr(self, "_future", None)))
        sel_ab = getattr(self, "_sel_action_btns", None)
        if sel_ab:
            n_sel = len(getattr(self, "_selected", ()))
            for k_multi in ("center_el", "center_frag", "fuse_sel"):
                if k_multi in sel_ab:
                    sel_ab[k_multi].setEnabled(n_sel >= 2)
            if "freeze_sel" in sel_ab:
                sel_ab["freeze_sel"].setEnabled(n_sel >= 1)
        self._builder.refresh_parameters()
        self._sync_palette_selection_mode("" if pmode or m_mode or self._atom_tool or self.gimbal_active() else self._tool_mode)
        self._sync_measure_position()

    def _set_tool_mode(self, mode: str):
        self.canvas.native.setFocus()
        self._tool_mode = mode
        self._place_mode = None
        if self._atom_tool:
            self._cancel_atom_tool()
        if self.gimbal_active():
            self._deactivate_gimbal()
        if getattr(self, "_measure_panel", None) is not None and self.measure_mode is not None:
            self._measure_panel.set_mode(None)
        names = {
            "rotate": tr("点选 / 旋转模式（右键拖动可框选）"),
            "box": tr("方框选中模式（左键或右键拖动划框）"),
            "lasso": tr("套索选中模式（左键自由划圈）"),
        }
        self._status(names.get(mode, mode))
        self._refresh_builder()

    def _toggle_builder(self):
        palette = getattr(self, "_builder_dock", None)
        if palette is not None:
            if palette.isHidden():
                palette.show()
                palette.raise_()
            else:
                palette.hide()
                mp = getattr(self, "_measure_panel", None)
                if mp is not None and mp.isVisible():
                    mp.set_mode(None)
