"""Pinned element shortcuts and a live slot for the most recent unpinned element."""
from __future__ import annotations

from copy import deepcopy

from PySide6.QtCore import Qt, QSize, Signal
from PySide6.QtWidgets import (
    QComboBox, QDialog, QGridLayout, QHBoxLayout, QLabel, QListWidget,
    QListWidgetItem, QMenu, QToolButton, QVBoxLayout, QWidget,
)

from core import settings, ui_tokens as T
from core.elements import ELEMENTS
from core.i18n import tr
from display.ui_kit import IconButton, PrimaryButton, SecondaryButton, draw_line_icon, make_font
from .chemistry import ELEMENT_FRAGMENTS
from .fragment_icons import fragment_icon
from .wheel_tools import ELEMENT_MEMORY, choose_element, element_choices, element_default, recent_elements


MAX_ELEMENTS = 10
DEFAULT_SYMBOLS = ("C", "H", "O", "N", "S", "Cl")


def normalized_elements(raw):
    items = {}
    for item in raw if isinstance(raw, list) else ():
        if not isinstance(item, (list, tuple)) or len(item) != 2:
            continue
        sym, shape = item
        if not isinstance(sym, str) or sym not in ELEMENTS or sym in items:
            continue
        items[sym] = shape if shape in element_choices(sym) else None
        if len(items) >= MAX_ELEMENTS:
            break
    return [[sym, key] for sym, key in items.items()] or [[sym, None] for sym in DEFAULT_SYMBOLS]


def shortcut_values(raw):
    pinned = normalized_elements(raw)
    fixed = {sym for sym, _ in pinned}
    extra = next((pair for pair in recent_elements() if pair[0] not in fixed), (None, None))
    memory = settings.get(ELEMENT_MEMORY, {})
    return [(sym, key or element_default(sym, memory)) for sym, key in pinned] + [extra]


class ElementPreferences(QDialog):
    """Edit a local draft. A null shape follows the last confirmed configuration."""
    def __init__(self, raw, parent=None):
        super().__init__(parent)
        self.setWindowTitle(tr("编辑常用元素"))
        self.resize(610, 398)
        self.items = normalized_elements(raw)
        root = QVBoxLayout(self)
        root.setContentsMargins(18, 16, 18, 16)
        root.setSpacing(12)
        hint = QLabel(tr("选择左侧位置，设置元素和构型。末尾带时钟图标的按钮显示最近用过的其他元素。"), self)
        hint.setWordWrap(True)
        root.addWidget(hint)
        body = QHBoxLayout()
        self.slots = QListWidget(self)
        self.slots.setIconSize(QSize(34, 24))
        self.slots.setSpacing(2)
        body.addWidget(self.slots, 5)
        form = QVBoxLayout()
        form.setSpacing(8)
        self.symbol = QComboBox(self)
        self.shape = QComboBox(self)
        self.shape.setIconSize(QSize(38, 26))
        self.shape.setSizeAdjustPolicy(QComboBox.AdjustToMinimumContentsLengthWithIcon)
        self.shape.setMinimumContentsLength(14)
        for label, box in ((tr("元素"), self.symbol), (tr("构型"), self.shape)):
            heading = QLabel(label, self)
            heading.setBuddy(box)
            box.setAccessibleName(label)
            form.addWidget(heading)
            form.addWidget(box)
        self.preview = QLabel(self)
        self.preview.setAlignment(Qt.AlignCenter)
        form.addWidget(self.preview, 1)
        row = QHBoxLayout()
        self.add = SecondaryButton(tr("添加"), self)
        self.remove = SecondaryButton(tr("移除"), self)
        self.up = SecondaryButton(tr("上移"), self)
        self.down = SecondaryButton(tr("下移"), self)
        for btn in (self.add, self.remove, self.up, self.down):
            row.addWidget(btn)
        form.addLayout(row)
        body.addLayout(form, 6)
        root.addLayout(body, 1)
        bar = QHBoxLayout()
        reset = SecondaryButton(tr("恢复默认"), self)
        cancel = SecondaryButton(tr("取消"), self)
        apply = PrimaryButton(tr("应用"), self)
        bar.addWidget(reset)
        bar.addStretch()
        bar.addWidget(cancel)
        bar.addWidget(apply)
        root.addLayout(bar)
        self.slots.currentRowChanged.connect(self._select)
        self.symbol.activated.connect(self._symbol_changed)
        self.shape.activated.connect(self._shape_changed)
        self.add.clicked.connect(self._add)
        self.remove.clicked.connect(self._remove)
        self.up.clicked.connect(lambda: self._move(-1))
        self.down.clicked.connect(lambda: self._move(1))
        reset.clicked.connect(self._reset)
        cancel.clicked.connect(self.reject)
        apply.clicked.connect(self.accept)
        self._reload(0)

    def value(self):
        return deepcopy(self.items)

    def _reload(self, index):
        self.slots.blockSignals(True)
        self.slots.clear()
        for sym, pinned in self.items:
            shape = pinned or element_default(sym)
            title = ELEMENT_FRAGMENTS[shape].label if pinned else tr("跟随上次构型")
            item = QListWidgetItem(fragment_icon(sym, shape), f"{sym}   {title}")
            item.setToolTip(item.text())
            self.slots.addItem(item)
        self.slots.blockSignals(False)
        self.slots.setCurrentRow(index)

    def _select(self, index):
        if index < 0:
            return
        sym, pinned = self.items[index]
        used = {s for s, _ in self.items}
        self.symbol.clear()
        for key, entry in ELEMENTS.items():
            if key == sym or key not in used:
                self.symbol.addItem(f"{key}   {entry['name']}", key)
        self.symbol.setCurrentIndex(self.symbol.findData(sym))
        self.shape.clear()
        current = element_default(sym)
        self.shape.addItem(fragment_icon(sym, current), tr("跟随上次构型"), None)
        for key in element_choices(sym):
            self.shape.addItem(fragment_icon(sym, key), ELEMENT_FRAGMENTS[key].label, key)
        key = pinned or current
        self.shape.setCurrentIndex(self.shape.findData(key) if pinned else 0)
        self.preview.setPixmap(fragment_icon(sym, key).pixmap(QSize(116, 88)))
        self.preview.setToolTip(ELEMENT_FRAGMENTS[key].label)
        self.add.setEnabled(len(self.items) < MAX_ELEMENTS)
        self.remove.setEnabled(len(self.items) > 1)
        self.up.setEnabled(index > 0)
        self.down.setEnabled(index + 1 < len(self.items))

    def _symbol_changed(self, index):
        row = self.slots.currentRow()
        sym = self.symbol.itemData(index)
        if sym != self.items[row][0]:
            self.items[row] = [sym, None]
            self._reload(row)

    def _shape_changed(self, index):
        row = self.slots.currentRow()
        self.items[row][1] = self.shape.itemData(index)
        self._reload(row)

    def _add(self):
        used = {sym for sym, _ in self.items}
        sym = next(s for s in (*DEFAULT_SYMBOLS, "F", "P", "Br", "Si", "I", *ELEMENTS) if s not in used)
        self.items.append([sym, None])
        self._reload(len(self.items) - 1)
        self.symbol.setFocus()

    def _remove(self):
        row = self.slots.currentRow()
        del self.items[row]
        self._reload(min(row, len(self.items)-1))

    def _move(self, offset):
        row = self.slots.currentRow()
        other = row + offset
        self.items[row], self.items[other] = self.items[other], self.items[row]
        self._reload(other)

    def _reset(self):
        self.items = normalized_elements(None)
        self._reload(0)


class _Shortcut(QToolButton):
    def __init__(self, owner, parent, recent=False):
        super().__init__(parent)
        self.owner = owner
        self.recent = recent
        self.setCursor(Qt.PointingHandCursor)
        self.setCheckable(True)
        self.setFixedSize(57 if recent else 36, 32)
        self.setFont(make_font(10, 600))
        self.setFocusPolicy(Qt.NoFocus)
        if recent:
            self.setIcon(draw_line_icon("history", 15, T.TEXT_2))
            self.setIconSize(QSize(15, 15))
            self.setToolButtonStyle(Qt.ToolButtonTextBesideIcon)
        self.clicked.connect(self._activate)

    def refresh(self, symbol, shape):
        self.symbol, self.shape = symbol, shape
        self.setChecked(symbol == self.owner._active_element and shape == self.owner._active_fragment)
        self.setText(symbol or "—")
        if symbol:
            detail = f"{symbol} · {ELEMENT_FRAGMENTS[shape].label}"
            if self.recent:
                detail = tr("最近使用的其他元素") + "\n" + detail
            self.setToolTip(detail + "\n" + tr("双击或右键选择构型"))
        else:
            self.setToolTip(tr("最近使用的其他元素") + "\n" + tr("打开元素周期表"))
        self.setAccessibleName(self.toolTip())

    def _activate(self):
        if self.symbol:
            choose_element(self.owner, self.symbol, self.shape)
        else:
            self.setChecked(False)
            self.owner._builder_choose_element_and_place()

    def _show_shapes(self):
        if not self.symbol:
            return
        menu = QMenu(self)
        menu.setAttribute(Qt.WA_DeleteOnClose)
        for key in element_choices(self.symbol):
            action = menu.addAction(fragment_icon(self.symbol, key), ELEMENT_FRAGMENTS[key].label)
            action.setCheckable(True)
            action.setChecked(key == self.shape)
            action.triggered.connect(lambda checked=False, sym=self.symbol, k=key: choose_element(self.owner, sym, k))
        menu.popup(self.mapToGlobal(self.rect().bottomLeft()))

    def mouseDoubleClickEvent(self, event):
        if event.button() == Qt.LeftButton and self.symbol:
            self.setDown(False)
            self._show_shapes()
            event.accept()
            return
        super().mouseDoubleClickEvent(event)

    def contextMenuEvent(self, event):
        self._show_shapes()
        event.accept()


class ElementBar(QWidget):
    editRequested = Signal()

    def __init__(self, owner, parent):
        super().__init__(parent)
        self.setAttribute(Qt.WA_NoMousePropagation)
        self.setStyleSheet(
            f"QToolButton[elementKey=true] {{background:{T.SURFACE_ALT}; color:{T.TEXT};"
            f"border:1px solid {T.LINE};border-radius:6px;padding:0;}}"
            f"QToolButton[elementKey=true]:hover {{background:{T.ACCENT_SOFT};border-color:{T.ACCENT_BORDER};}}"
            f"QToolButton[elementKey=true]:checked {{color:{T.ACCENT};background:{T.ACCENT_SOFT};"
            f"border:1px solid {T.ACCENT};}}")
        self.grid = QGridLayout(self)
        self.grid.setContentsMargins(0, 0, 0, 0)
        self.grid.setSpacing(4)
        self.buttons = [_Shortcut(owner, self) for _ in range(MAX_ELEMENTS)]
        self.recent = _Shortcut(owner, self, recent=True)
        for btn in [*self.buttons, self.recent]:
            btn.setProperty("elementKey", True)
        self.edit = IconButton(draw_line_icon("sliders", 16), tr("编辑常用元素"), self, size=26)
        self.edit.clicked.connect(self.editRequested.emit)
        self._layout_key = None

    def refresh(self, raw, width):
        items = shortcut_values(raw)
        count = len(items)-1
        for i, btn in enumerate(self.buttons):
            if i < count:
                btn.refresh(*items[i])
            btn.setVisible(i < count)
        self.recent.refresh(*items[-1])
        cols = max(2, min(count, (width - 94) // 40))
        if self._layout_key != (cols, count):
            self._layout_key = cols, count
            for i, btn in enumerate(self.buttons[:count]):
                self.grid.addWidget(btn, i // cols, i % cols)
            last = (count-1) // cols
            self.grid.addWidget(self.recent, last, cols)
            self.grid.addWidget(self.edit, last, cols+1)
        self.grid.activate()
