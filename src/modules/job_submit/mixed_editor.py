"""Compact assignment table and shared draft editor for mixed orbital bases and ECPs."""

from __future__ import annotations

from collections import Counter
from copy import deepcopy
from pathlib import Path
import math

import numpy as np
from PySide6.QtCore import Qt, QSignalBlocker, QTimer, QPointF, QEvent
from PySide6.QtGui import QColor, QPainter, QPen, QRadialGradient
from PySide6.QtWidgets import (
    QDialog,
    QWidget,
    QLabel,
    QVBoxLayout,
    QHBoxLayout,
    QGridLayout,
    QTableWidget,
    QTableWidgetItem,
    QHeaderView,
    QScrollArea,
    QComboBox,
    QPushButton,
    QLineEdit,
    QStackedWidget,
    QPlainTextEdit,
    QMenu,
    QAbstractItemView,
    QFileDialog,
    QSizePolicy,
    QCheckBox,
    QCompleter,
    QDialogButtonBox,
    QStyledItemDelegate,
    QStyleOptionViewItem,
)
from core import ui_tokens as T
from core.elements import lookup
from core.i18n import tr, attach_retranslator
from display.ui_kit import SegmentedControl
from . import basis_advice as advice
from . import mixed_basis as mix
from .basis_counts import SIZES


def _row(*items):
    w = QWidget()
    h = QHBoxLayout(w)
    h.setContentsMargins(0, 0, 0, 0)
    h.setSpacing(6)
    for x in items:
        if x is None:
            h.addStretch()
        else:
            h.addWidget(x)
    return w


def _button(label, callback=None, *, toggle=False):
    b = QPushButton(label)
    b.setAutoDefault(False)
    b.setCheckable(toggle)
    if callback:
        b.clicked.connect(callback)
    return b


def _label(text=""):
    l = QLabel(text)
    l.setWordWrap(True)
    l.setTextFormat(Qt.PlainText)
    return l


def _combo(items=()):
    c = QComboBox()
    c.setSizeAdjustPolicy(QComboBox.AdjustToMinimumContentsLengthWithIcon)
    c.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Fixed)
    c.addItems(items)
    return c


def _search(items=()):
    cb = _combo(items)
    cb.setEditable(True)
    cb.setInsertPolicy(QComboBox.NoInsert)
    completer = cb.completer()
    completer.setFilterMode(Qt.MatchContains)
    completer.setCaseSensitivity(Qt.CaseInsensitive)
    completer.setCompletionMode(QCompleter.PopupCompletion)
    return cb


class BasisDelegate(QStyledItemDelegate):
    def paint(self, painter, option, index):
        note = index.data(Qt.ToolTipRole)
        if not note:
            return super().paint(painter, option, index)
        left = QStyleOptionViewItem(option)
        width = min(option.rect.width() // 2, option.fontMetrics.horizontalAdvance(note) + 16)
        left.rect.adjust(0, 0, -width, 0)
        super().paint(painter, left, index)
        painter.save()
        painter.setPen(index.data(Qt.ForegroundRole))
        rect = option.rect.adjusted(left.rect.width(), 0, -5, 0)
        painter.drawText(
            rect,
            Qt.AlignRight | Qt.AlignVCenter,
            option.fontMetrics.elidedText(note, Qt.ElideRight, rect.width()),
        )
        painter.restore()


class AllocationView(QWidget):
    """Rotatable copy of the coordinates. The live editor never gets a temporary style."""

    def __init__(self, structure):
        super().__init__()
        raw = structure.get("coords")
        self.setMinimumSize(220, 220)
        self.colors, self.highlight = [], set()
        self.angle = [0.28, -0.34]
        self.xyz = np.asarray(raw, float) if raw is not None else np.empty((0, 3))
        self.bonds = []
        if self.xyz.size:
            self.xyz = self.xyz - self.xyz.mean(0)
            radii = np.array([lookup(s).get("rcov", 0.75) for s in structure["symbols"]])
            if len(radii) <= 2500:
                for i, p in enumerate(self.xyz):
                    d = np.linalg.norm(self.xyz[i + 1 :] - p, axis=1)
                    self.bonds.extend(
                        (i, int(i + 1 + j))
                        for j in np.flatnonzero((d > 0.3) & (d < 1.23 * (radii[i] + radii[i + 1 :])))
                    )
            self.xyz /= max(1.0, np.linalg.norm(self.xyz, axis=1).max())

    def mousePressEvent(self, event):
        self.anchor = event.position()

    def mouseMoveEvent(self, event):
        if event.buttons() & Qt.LeftButton and hasattr(self, "anchor"):
            delta = event.position() - self.anchor
            self.anchor = event.position()
            self.angle[0] += delta.y() * 0.012
            self.angle[1] += delta.x() * 0.012
            self.update()

    def paintEvent(self, e):
        if not self.xyz.size or len(self.colors) != len(self.xyz):
            return
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        a, b = self.angle
        c, d, s, t = math.cos(a), math.cos(b), math.sin(a), math.sin(b)
        pts = (
            self.xyz
            @ np.array([[d, 0, t], [0, 1, 0], [-t, 0, d]])
            @ np.array([[1, 0, 0], [0, c, -s], [0, s, c]])
        )
        size = min(self.width(), self.height())
        xy = [
            QPointF(self.width() / 2 + x * size * 0.43, self.height() / 2 - y * size * 0.43)
            for x, y, _ in pts
        ]
        p.setPen(QPen(QColor(T.LINE_STRONG), 1.6))
        for i, j in self.bonds:
            p.drawLine(xy[i], xy[j])
        for i in np.argsort(pts[:, 2]):
            point = xy[i]
            focus = not self.highlight or i in self.highlight
            r = max(2.8, min(14, size / (len(pts) ** 0.5 + 5) * 0.43)) * (1 + 0.15 * pts[i, 2])
            color = QColor(self.colors[i] if focus else T.LINE)
            grad = QRadialGradient(point - QPointF(r * 0.27, r * 0.33), r * 1.32)
            grad.setColorAt(0, color.lighter(130))
            grad.setColorAt(0.62, color)
            grad.setColorAt(1, color.darker(140))
            p.setBrush(grad)
            p.setPen(Qt.NoPen)
            p.drawEllipse(point, r, r)
        p.end()


class CustomBasisDialog(QDialog):
    def __init__(
        self,
        symbols=None,
        current=None,
        parent=None,
        *,
        pick_atoms=None,
        owner_dialogs=None,
        structure=None,
        entries=None,
        primary=None,
        method=None,
        version=None,
        focus_element=None,
    ):
        super().__init__(parent)
        from .subdialogs import _COMMON_ECPS, _all_basis_choices

        self.structure = structure or (
            symbols if isinstance(symbols, dict) else {"symbols": list(symbols or [])}
        )
        self.symbols = list(self.structure.get("symbols", []))
        self.groups = self.structure.get("atom_groups", {})
        self.selected = list(self.structure.get("selected_atoms", ()))
        self.primary, self.method, self.version = primary or "def2-SVP", method or "", version or "7.0"
        self.rules = [mix.normalize(r) for r in (entries if entries is not None else current or [])]
        self._fingerprint = mix.signature(self.structure)
        self.index, self._busy = -1, True
        self._pick = pick_atoms
        self._owners = list(owner_dialogs or [])
        self._names = [s for s in _all_basis_choices() if s and not s.lower().endswith("-ecp")]
        self._recent = list(getattr(parent, "_recent_mixed", []))
        self._rank_key = None
        self._accepted = deepcopy(self.rules)
        self.setWindowTitle(tr("混合基组"))
        self.setStyleSheet(
            f"QDialog,QScrollArea,QWidget#allocation {{background:{T.SURFACE}; border:none;}}"
            f"QTableWidget {{border:1px solid {T.LINE};border-radius:7px;gridline-color:{T.LINE};}}"
            f"QTableWidget::item:selected {{background:{T.ACCENT_SOFT};color:{T.TEXT};}}"
        )
        self.outer = QVBoxLayout(self)
        self.outer.setContentsMargins(14, 12, 14, 12)
        self.body = QHBoxLayout()
        self.outer.addLayout(self.body, 1)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        editor = QWidget()
        editor.setObjectName("allocation")
        scroll.setWidget(editor)
        self.body.addWidget(scroll, 1)
        self._scroll = scroll
        layout = QVBoxLayout(editor)
        layout.setContentsMargins(2, 2, 8, 3)
        layout.setSpacing(8)
        self.title = _label()
        self.title.setWordWrap(False)
        self.title.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Preferred)
        self.preview_toggle = _button(tr("三维预览"), self._toggle_view, toggle=True)
        self.preview_toggle.setEnabled(self.structure.get("coords") is not None)
        layout.addWidget(_row(self.title, None, self.preview_toggle))
        self.add = _button(tr("＋ 添加"), lambda: self._add_row())
        layout.addWidget(_row(QLabel(tr("基组分配")), None, self.add))
        self.table = QTableWidget(0, 5)
        self.table.setShowGrid(False)
        self.table.setMouseTracking(True)
        self.table.viewport().installEventFilter(self)
        self.table.cellEntered.connect(lambda i, c: self._highlight(i))
        self.table.cellClicked.connect(self._clicked)
        self.table.setEditTriggers(QAbstractItemView.NoEditTriggers)
        self.table.setSelectionBehavior(QAbstractItemView.SelectRows)
        self.table.setSelectionMode(QAbstractItemView.SingleSelection)
        self.table.verticalHeader().hide()
        self.table.verticalHeader().setDefaultSectionSize(30)
        h = self.table.horizontalHeader()
        h.setMinimumSectionSize(30)
        for i in range(5):
            h.setSectionResizeMode(i, QHeaderView.Stretch if i in (0, 2, 3) else QHeaderView.ResizeToContents)
        layout.addWidget(self.table)
        self.segment = SegmentedControl(
            [("element", tr("元素")), ("atom", tr("原子")), ("group", tr("原子群"))], editor
        )
        self.segment.currentChanged.connect(self._switch)
        self.segment.setMaximumWidth(350)
        layout.addWidget(self.segment)
        self.targets = QStackedWidget()
        self.element_panel = QWidget()
        self.element_grid = QGridLayout(self.element_panel)
        self.element_grid.setContentsMargins(0, 2, 0, 2)
        self.chips = {}
        for el, n in Counter(self.symbols).items():
            b = _button("", self._elements_changed, toggle=True)
            b.setMinimumSize(52, 31)
            color = (
                QColor(T.TEXT)
                if el in ("C", "H")
                else QColor(T.ELEMENT_INK.get(el, QColor(*lookup(el)["color"])))
            )
            if color.lightnessF() > 0.61:
                color = color.darker(170)
            b.setStyleSheet(
                f"QPushButton {{border:1px solid {T.LINE};border-radius:6px;padding:0;}}"
                f"QPushButton:checked {{border:1px solid {T.ACCENT};background:{T.ACCENT_SOFT};}}"
            )
            label = QLabel(
                f'<b style="color:{color.name()}">{el}</b> <small style="color:{T.TEXT_3}">{n}</small>', b
            )
            label.setAttribute(Qt.WA_TransparentForMouseEvents)
            label.setAlignment(Qt.AlignCenter)
            box = QHBoxLayout(b)
            box.setContentsMargins(2, 0, 2, 0)
            box.addWidget(label)
            b.setAccessibleName(el)
            self.chips[el] = b
        self._arrange(650)
        self.targets.addWidget(self.element_panel)
        self.ids = QLineEdit()
        self.ids.setPlaceholderText("17, 23, 45-52")
        self.pick = _button(tr("3D 点选"), self._pick_atoms)
        self.pick.setEnabled(callable(pick_atoms))
        self.current = _button(tr("使用当前选择"), lambda: self._set_ids(self.selected))
        self.current.setEnabled(bool(self.selected))
        self.by_el = _combo()
        self.by_el.addItem(tr("按元素选择"), "")
        for el in self.chips:
            self.by_el.addItem(el, el)
        self.by_el.activated.connect(self._all_element)
        self.ids.textEdited.connect(self._atoms_changed)
        self.targets.addWidget(
            _row(
                self.ids, self.by_el, self.pick, self.current, _button(tr("清空"), lambda: self._set_ids([]))
            )
        )
        self.group = _combo()
        self.group.addItem(tr("选择已有原子群"), "")
        for name in self.groups:
            self.group.addItem(name, name)
        self.group.activated.connect(self._group_changed)
        self.targets.addWidget(self.group)
        layout.addWidget(self.targets)
        self.members = _label()
        layout.addWidget(self.members)
        self.basis = _search()
        self.basis.setItemDelegate(BasisDelegate(self.basis))
        self.basis.lineEdit().setPlaceholderText(tr("继承或输入基组名"))
        self.ecp_mode = _combo()
        for txt, key in [
            (tr("继承"), "inherit"),
            (tr("自动匹配"), "auto"),
            (tr("无赝势"), "none"),
            (tr("手动指定"), "manual"),
        ]:
            self.ecp_mode.addItem(txt, key)
        self.ecp = _search(_COMMON_ECPS)
        self.ecp.setCurrentText("")
        form = QGridLayout()
        form.setColumnStretch(1, 1)
        form.addWidget(QLabel(tr("基组")), 0, 0)
        form.addWidget(self.basis, 0, 1)
        form.addWidget(QLabel(tr("赝势")), 1, 0)
        self.ecp_text = _label()
        form.addWidget(_row(self.ecp_mode, self.ecp, self.ecp_text), 1, 1)
        layout.addLayout(form)
        self.basis.currentTextChanged.connect(self._fields)
        self.ecp.currentTextChanged.connect(self._fields)
        self.ecp_mode.currentIndexChanged.connect(self._fields)
        self.advanced = QCheckBox(tr("自定义定义与高级设置"))
        layout.addWidget(self.advanced)
        self.advanced_body = QWidget()
        v = QVBoxLayout(self.advanced_body)
        v.setContentsMargins(0, 0, 0, 0)
        self.raw_type = _combo([tr("轨道基组"), "ECP"])
        v.addWidget(
            _row(
                self.raw_type,
                _button(tr("读取文件…"), self._import),
                _button(tr("清空"), lambda: self.raw.clear()),
            )
        )
        self.raw = QPlainTextEdit()
        self.raw.setPlaceholderText("ORCA / Gaussian94")
        self.raw.setMaximumHeight(96)
        self.raw.textChanged.connect(self._raw_changed)
        self.raw_type.currentIndexChanged.connect(self._load_raw)
        v.addWidget(self.raw)
        self.format = _label()
        v.addWidget(self.format)
        self.advanced_body.hide()
        self.advanced.toggled.connect(self.advanced_body.setVisible)
        layout.addWidget(self.advanced_body)
        self.expand = QCheckBox(tr("最终分配与输入预览"))
        layout.addWidget(self.expand)
        self.details = QPlainTextEdit()
        self.details.setReadOnly(True)
        self.details.setMinimumHeight(125)
        self.details.hide()
        self.expand.toggled.connect(self.details.setVisible)
        self.expand.toggled.connect(self.refresh)
        layout.addWidget(self.details)
        layout.addStretch()
        self.view = None
        self.right = QWidget()
        self.right.setMaximumWidth(300)
        self.legend = _label()
        self.right.hide()
        self.body.addWidget(self.right)
        self.status = _label()
        self.status.setMaximumHeight(70)
        buttons = QDialogButtonBox(QDialogButtonBox.Ok | QDialogButtonBox.Cancel)
        buttons.button(QDialogButtonBox.Ok).setText(tr("确定"))
        buttons.button(QDialogButtonBox.Cancel).setText(tr("取消"))
        buttons.accepted.connect(self._ok)
        buttons.rejected.connect(self.reject)
        self.status.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Preferred)
        self.outer.addWidget(_row(self.status, buttons))
        area = self.screen().availableGeometry()
        self.resize(min(760, area.width() - 36), min(535, area.height() - 54))
        self._busy = False
        if focus_element:
            self._focus_element(focus_element)
        elif self.rules:
            self._select(0)
        else:
            self._add_row()
        attach_retranslator(self)

    def _arrange(self, width):
        cols = max(1, min(len(self.chips), width // 71))
        if getattr(self, "_columns", None) == cols:
            return
        self._columns = cols
        for i, b in enumerate(self.chips.values()):
            self.element_grid.addWidget(b, i // cols, i % cols)
        self.element_grid.setColumnStretch(cols, 1)

    def resizeEvent(self, e):
        super().resizeEvent(e)
        if hasattr(self, "chips"):
            self._arrange(self._scroll.viewport().width() - 15)

    def _focus_element(self, el):
        for i, r in enumerate(self.rules):
            if not mix.atom_rule(r) and el in r.get("elements", []):
                self._select(i)
                return
        proposed = SIZES["def2-SVP"].get(el)
        suggested = "def2-SVP" if proposed else ""
        self._add_row(
            dict(element=el, basis=suggested, ecp_mode="auto" if proposed and proposed[1] else "inherit")
        )

    def _add_row(self, preset=None):
        if self.rules and not self._filled(self.rules[-1]):
            self.rules.pop()
        rule = mix.normalize(preset or {})
        self.rules.append(rule)
        self._select(len(self.rules) - 1)

    @staticmethod
    def _filled(rule):
        return bool(
            rule.get("basis")
            or rule.get("ecp_mode") not in (None, "inherit")
            or rule.get("indices")
            or rule.get("elements")
            or rule.get("raw_basis")
            or rule.get("raw_ecp")
            or rule.get("invalid")
        )

    def _select(self, i):
        self.index = i
        r = self.rules[i]
        self._busy = True
        self.segment.set_current(r["mode"], emit=False)
        self.targets.setCurrentIndex(mix.MODES.index(r["mode"]))
        for el, b in self.chips.items():
            b.setChecked(el in r.get("elements", []))
        self.ids.setText(r.get("_ids", mix.labels(r.get("indices", [])) if r["mode"] == "atom" else ""))
        self.group.setCurrentIndex(max(0, self.group.findData(r.get("group", ""))))
        self.basis.setEditText(r.get("basis", "") if "\n" not in r.get("basis", "") else "")
        self.ecp_mode.setCurrentIndex(max(0, self.ecp_mode.findData(r["ecp_mode"])))
        self.ecp.setEditText(r.get("ecp", "") if "\n" not in r.get("ecp", "") else "")
        for name in ("basis", "ecp"):
            if "\n" in r.get(name, ""):
                r["raw_" + name] = r[name]
                r[name] = ""
        self._load_raw()
        self.advanced.setChecked(bool(r.get("raw_basis") or r.get("raw_ecp")))
        self._busy = False
        self.refresh()

    def _clicked(self, i, col):
        if i >= len(self._rows):
            return
        idx = self._rows[i]
        if idx < 0:
            self._add_row()
            return
        self._select(idx)
        if col == 4:
            menu = QMenu(self)
            copy = menu.addAction(tr("复制"))
            delete = menu.addAction(tr("删除"))
            action = menu.exec(
                self.table.viewport().mapToGlobal(
                    self.table.visualItemRect(self.table.item(i, col)).bottomLeft()
                )
            )
            if action is copy:
                self._add_row(deepcopy(self.rules[idx]))
            elif action is delete:
                self.rules.pop(idx)
                if self.rules:
                    self._select(min(idx, len(self.rules) - 1))
                else:
                    self._add_row()

    def _switch(self, key):
        if self._busy:
            return
        r = self.rules[self.index]
        if r["mode"] == "atom":
            r["_ids"] = self.ids.text()
        r["mode"] = key
        self.targets.setCurrentIndex(mix.MODES.index(key))
        if key == "element":
            r.pop("indices", None)
            r.pop("invalid", None)
            self._elements_changed()
        elif key == "atom":
            self.ids.setText(r.get("_ids", ""))
            self._atoms_changed()
        else:
            self._group_changed()

    def _elements_changed(self, *_):
        if not self._busy:
            r = self.rules[self.index]
            r["elements"] = [el for el, b in self.chips.items() if b.isChecked()]
            self.refresh()

    def _set_ids(self, indices):
        self.ids.setText(mix.labels(indices))
        self._atoms_changed()

    def _all_element(self, i):
        el = self.by_el.itemData(i)
        if el:
            self._set_ids([k for k, s in enumerate(self.symbols) if s == el])
        self.by_el.setCurrentIndex(0)

    def _record(self, ids):
        r = self.rules[self.index]
        r.update(indices=ids, members=[self.symbols[i] for i in ids], signature=self._fingerprint)
        r.pop("stale", None)
        r.pop("invalid", None)

    def _atoms_changed(self):
        r = self.rules[self.index]
        r["_ids"] = self.ids.text()
        try:
            self._record(mix.numbers(self.ids.text(), len(self.symbols)))
        except ValueError as exc:
            r["invalid"] = str(exc)
        self.refresh()

    def _group_changed(self, *_):
        name = self.group.currentData()
        self.rules[self.index]["group"] = name
        ids = self.groups.get(name, {}).get("atoms", [])
        self._record(sorted(set(i for i in ids if 0 <= i < len(self.symbols))))
        self.refresh()

    def _pick_atoms(self):
        if self._pick:
            scroll = self._scroll.verticalScrollBar().value()
            ids = self._pick(
                mode="multi",
                count=None,
                initial=list(self.rules[self.index].get("indices", [])),
                title=tr("请在三维视图中点选要指定自定义基组的原子"),
                parent_dialogs=[self, *self._owners],
            )
            if ids is not None:
                self._set_ids(ids)
            QTimer.singleShot(0, self, lambda: self._scroll.verticalScrollBar().setValue(scroll))

    def _fields(self, *_):
        if self._busy:
            return
        r = self.rules[self.index]
        r.update(
            basis=self.basis.currentText().strip(),
            ecp_mode=self.ecp_mode.currentData(),
            ecp=self.ecp.currentText().strip(),
        )
        self.refresh()

    def _import(self):
        name, _ = QFileDialog.getOpenFileName(
            self, tr("读取基组定义文件"), "", tr("基组定义 (*.bas *.txt);;所有文件 (*)")
        )
        if name:
            try:
                self.raw.setPlainText(Path(name).read_text("utf-8-sig"))
            except (OSError, UnicodeError):
                self.status.setText(tr("读取失败"))

    def _raw_key(self):
        return "raw_ecp" if self.raw_type.currentIndex() else "raw_basis"

    def _load_raw(self, *_):
        with QSignalBlocker(self.raw):
            self.raw.setPlainText(self.rules[self.index].get(self._raw_key(), ""))
        if not self._busy:
            self.refresh()

    def _raw_changed(self):
        self.rules[self.index][self._raw_key()] = self.raw.toPlainText()
        if self.raw_type.currentIndex() and self.raw.toPlainText().strip():
            self.ecp_mode.setCurrentIndex(self.ecp_mode.findData("manual"))
        self.refresh()

    def _active(self):
        return [(i, r) for i, r in enumerate(self.rules) if self._filled(r)]

    def _rank(self, ids):
        key = tuple(sorted(set(self.symbols[i] for i in ids)))
        if key == self._rank_key:
            return
        self._rank_key = key
        names = list(
            dict.fromkeys([s for s in self._recent if s not in ("def2-ECP", "dhf-ECP")] + self._names)
        )
        candidates = advice.ranked(names, mix.Counter((el, "", "") for el in key), self.method, self.version)
        value = self.basis.currentText()
        with QSignalBlocker(self.basis):
            self.basis.clear()
            self.basis.addItem("")
            for name, severity, reason in candidates:
                self.basis.addItem(name)
                i = self.basis.count() - 1
                if reason:
                    self.basis.setItemData(i, reason, Qt.ToolTipRole)
                    self.basis.setItemData(
                        i, QColor(T.DANGER if severity == 2 else T.TEXT_3), Qt.ForegroundRole
                    )
            self.basis.setEditText(value)
        self.basis.view().setMinimumWidth(316)

    def _toggle_view(self, on):
        if self.view is None:
            self.view = AllocationView(self.structure)
            v = QVBoxLayout(self.right)
            v.addWidget(self.view, 1)
            v.addWidget(self.legend)
        self.right.setVisible(on)
        area = self.screen().availableGeometry()
        self.resize(min(1040 if on else 760, area.width() - 36), self.height())
        self.refresh()

    def eventFilter(self, obj, e):
        if obj is self.table.viewport() and e.type() == QEvent.Leave:
            self._highlight(None)
        return super().eventFilter(obj, e)

    def _highlight(self, row):
        if self.view:
            idx = self.index if row is None or row >= len(self._rows) else self._rows[row]
            self.view.highlight = set(self._targets[idx]) if idx in self._targets else set()
            self.view.update()

    def on_language_changed(self):
        if self.rules[self.index].get("invalid"):
            self._atoms_changed()
        self._rank_key = None
        for key, label in zip(mix.MODES, [tr("元素"), tr("原子"), tr("原子群")]):
            self.segment.set_item_label(key, label)
        self.refresh()

    def refresh(self, *_):
        if self._busy:
            return
        self.title.setText(tr("默认基组  {basis}   ·   {n} 个原子", basis=self.primary, n=len(self.symbols)))
        active = self._active()
        self._rows = [i for i, r in active] + [-1]
        r = self.rules[self.index]
        ids = mix.target(r, self.symbols)
        self._rank(ids)
        self.members.setText(mix.composition(self.symbols, ids))
        self.members.setToolTip(mix.labels(ids))
        self.members.setVisible(bool(ids) and r["mode"] != "element")
        self.ecp.setVisible(r["ecp_mode"] == "manual")
        self.ecp_text.setVisible(r["ecp_mode"] != "manual")
        self.basis.setEnabled(not bool(r.get("raw_basis", "").strip()))
        self.ecp.setEnabled(not bool(r.get("raw_ecp", "").strip()))
        self.basis.setToolTip(self.basis.currentText())
        self.ecp.setToolTip(self.ecp.currentText())
        self.format.setText(
            ("Gaussian94 → ORCA" if "****" in self.raw.toPlainText() else "ORCA")
            if self.raw.toPlainText()
            else ""
        )
        rules = [row for _, row in active]
        res = mix.resolve(
            rules, self.symbols, primary=self.primary, version=self.version, structure=self.structure
        )
        assignments = mix.materialize(res, self.symbols, self.primary)
        self._targets = {i: [] for i in self._rows}
        missing, uncertain, values, details = [], False, [], []
        for i, (el, basis, ecp, owner) in enumerate(assignments):
            self._targets[self._rows[owner - 1]].append(i)
            b = advice.canonical(basis)
            implicit, core = mix.ecp_info(self.primary, el, ecp)
            n, expected = SIZES.get(b, {}).get(el, (None, None))[:2]
            state, why = advice.check(b, el, self.version)
            if state == 2:
                missing.append(i)
            uncertain |= state == 1 or core is None or (expected is not None and expected != core)
            values.append((tr("自定义") if "\n" in b else b, implicit))
            if self.expand.isChecked():
                details.append(
                    f"#{i + 1} {el}   {values[-1][0]}   {implicit}   {n or '?'}   {core if core is not None else '?'}"
                )
        multi = tr("多种")

        def joined(group, col):
            choices = list(dict.fromkeys(values[i][col] for i in group))
            return choices[0] if len(choices) == 1 else (multi if choices else "—")

        self.ecp_text.setText(joined(ids, 1))
        self.table.setHorizontalHeaderLabels([tr("目标"), tr("生效数"), tr("轨道基组"), tr("赝势"), ""])
        self.table.setRowCount(len(self._rows))
        self.table.setFixedHeight(
            max(32, self.table.horizontalHeader().sizeHint().height())
            + 6
            + min(5, len(self._rows)) * self.table.verticalHeader().defaultSectionSize()
        )
        self.table.clearSelection()
        for row, idx in enumerate(self._rows):
            subset = self._targets[idx]
            if idx < 0:
                label = tr("其余原子")
            else:
                rule = self.rules[idx]
                label = (
                    rule.get("group")
                    if rule["mode"] == "group"
                    else (
                        "#" + mix.labels(rule.get("indices", []))
                        if rule["mode"] == "atom"
                        else ", ".join(rule.get("elements", []))
                    )
                )
            for j, value in enumerate(
                (
                    label or "—",
                    str(len(subset)),
                    joined(subset, 0),
                    joined(subset, 1),
                    "⋯" if idx >= 0 else "",
                )
            ):
                item = self.table.item(row, j)
                if item is None:
                    item = QTableWidgetItem()
                    self.table.setItem(row, j, item)
                item.setText(value)
                item.setToolTip(value + ("\n" + mix.labels(subset) if j == 0 and subset else ""))
                if j in (1, 4):
                    item.setTextAlignment(Qt.AlignCenter)
            if idx == self.index:
                self.table.selectRow(row)
        self.problems = [(i, r["invalid"]) for i, r in active if r.get("invalid")]
        self.problems += [(self._rows[n - 1], msg) for n, msg in res.problems]
        if self.problems:
            msg = self.problems[0][1]
        elif missing:
            msg = tr("未覆盖 · {atoms}", atoms=mix.composition(self.symbols, missing))
        elif uncertain:
            msg = tr("部分基组或赝势需要核实")
        else:
            msg = tr("✓ 全部原子已覆盖")
        self.status.setText(msg)
        self.status.setToolTip(msg)
        self.status.setStyleSheet(f"color:{T.DANGER if self.problems or missing else T.TEXT_2};")
        if self.expand.isChecked():
            from .builder import build_custom_basis_block

            head = tr("编号 · 元素 · 基组 · ECP · 函数 · 芯电子")
            lines = [build_custom_basis_block(rules, self.primary)]
            lines += [f"#{i + 1}  " + "  ".join(mix.directives(e)) for i, e in res.atoms.items()]
            self.details.setPlainText("\n".join([*lines, head, *details]))
        if self.view and self.preview_toggle.isChecked():
            palette = [T.ACCENT, T.SUCCESS_HOVER, T.ORANGE_ACCENT, T.TEXT_2]
            colors = {}
            self.view.colors = []
            for i, (basis, ecp) in enumerate(values):
                c = (
                    T.LINE_STRONG
                    if basis == self.primary
                    else colors.setdefault(basis, palette[len(colors) % len(palette)])
                )
                self.view.colors.append(T.DANGER if i in missing else c)
            self.legend.setTextFormat(Qt.RichText)
            from html import escape

            colors[self.primary] = T.LINE_STRONG
            if missing:
                colors[tr("未覆盖 · {atoms}", atoms=mix.composition(self.symbols, missing))] = T.DANGER
            self.legend.setText(
                "<br>".join(f'<span style="color:{c}">●</span> {escape(k)}' for k, c in colors.items())
            )
            self._highlight(None)

    def _ok(self):
        self.refresh()
        if self.problems:
            index, msg = self.problems[0]
            self._select(index)
            self.status.setText(msg)
            return
        self._accepted = []
        for _, rule in self._active():
            entry = deepcopy(rule)
            entry.pop("_ids", None)
            if mix.atom_rule(entry):
                ids = mix.target(entry, self.symbols)
                entry.update(signature=self._fingerprint, members=[self.symbols[i] for i in ids])
                entry.pop("elements", None)
            else:
                for key in ("indices", "members", "group", "signature"):
                    entry.pop(key, None)
            self._accepted.append(entry)
        if self.parentWidget() is not None:
            self.parentWidget()._recent_mixed = list(
                dict.fromkeys(
                    [r["basis"] for r in reversed(self._accepted) if r.get("basis") in self._names]
                    + self._recent
                )
            )[:8]
        self.accept()

    def entries(self):
        return deepcopy(self._accepted)
