"""Compact basis diagnostics in the existing method form."""
from PySide6.QtCore import Qt, QSignalBlocker
from PySide6.QtGui import QColor
from PySide6.QtWidgets import (QWidget, QLabel, QPushButton, QLineEdit, QListWidget,
                               QComboBox, QVBoxLayout, QHBoxLayout)
from core import ui_tokens as T
from core.i18n import tr
from . import basis_advice as advice
from .data import BASIS_FAMILIES


def fill(combo, candidates, selected):
    with QSignalBlocker(combo):
        combo.clear()
        for name, severity, reason in candidates:
            label = name if not severity else f"{name}   {'⚠ ' if severity == 2 else ''}{reason}"
            combo.addItem(label, name)
            if severity:
                combo.setItemData(combo.count() - 1, QColor(T.DANGER if severity == 2 else T.TEXT_3), Qt.ForegroundRole)
        combo.setCurrentIndex(max(0, combo.findData(selected)))


class BasisPanel(QWidget):
    def __init__(self, owner):
        super().__init__(owner.basis_widget)
        self.owner = owner
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(4)
        row = QHBoxLayout()
        row.addWidget(owner.basis_combo, 1)
        self.search = QPushButton()
        self.search.setCheckable(True)
        row.addWidget(self.search)
        layout.addLayout(row)
        self.warning = QLabel()
        self.warning.setWordWrap(True)
        self.warning.setTextFormat(Qt.PlainText)
        layout.addWidget(self.warning)
        self.one = QPushButton()
        self.one.clicked.connect(lambda: self._fix(0))
        layout.addWidget(self.one)
        self.fix = QComboBox()
        self.fix.activated.connect(self._fix)
        layout.addWidget(self.fix)
        self.query = QLineEdit()
        self.results = QListWidget()
        self.results.setMaximumHeight(150)
        self.results.itemClicked.connect(self._choose)
        self.results.itemActivated.connect(self._choose)
        self.query.textChanged.connect(self._filter)
        self.search.toggled.connect(self._toggle)
        layout.addWidget(self.query)
        layout.addWidget(self.results)
        self.query.hide()
        self.results.hide()
        self.counts = QLabel()
        self.counts.setWordWrap(True)
        self.counts.setTextInteractionFlags(Qt.TextSelectableByMouse)
        self.counts.setStyleSheet(f"color: {T.TEXT_2};")
        layout.addWidget(self.counts)

    def _fix(self, i):
        if el := self.fix.itemData(i):
            self.fix.setCurrentIndex(0)
            self.owner._open_custom_basis(element=el)

    def _toggle(self, show):
        self.query.setVisible(show)
        self.results.setVisible(show)
        if show:
            self._filter()
            self.query.setFocus()

    def _choose(self, item):
        if not self.search.isChecked():
            return
        value = item.data(Qt.UserRole)
        self.search.setChecked(False)
        self.owner._select_basis_by_name(value)
        self.owner._on_basis_changed()

    def _filter(self, *_):
        if not self.search.isChecked():
            return
        text = self.query.text().casefold().strip()
        names = [n for _, family in BASIS_FAMILIES for n in family if text in n.casefold()]
        self.results.clear()
        for name, severity, why in self.rank(names):
            self.results.addItem(name + ("   ⚠ " if severity == 2 else "   ") + why)
            item = self.results.item(self.results.count() - 1)
            item.setData(Qt.UserRole, name)
            if severity:
                item.setForeground(QColor(T.DANGER if severity == 2 else T.TEXT_3))

    def rank(self, names):
        owner = self.owner
        groups = advice.effective(owner.structure["symbols"], owner._custom_basis)
        return advice.ranked(names, groups, str(owner.method_combo.currentData() or ""), owner.current_orca_version())

    def refresh(self):
        owner = self.owner
        primary = owner.basis_combo.currentData()
        if owner._basis_hidden or not primary:
            return True
        groups = advice.effective(owner.structure["symbols"], owner._custom_basis)
        errors, unknown = advice.issues(primary, groups, owner.current_orca_version())
        self.warning.setStyleSheet(f"color: {T.DANGER if errors else T.TEXT_3};")
        self.warning.setVisible(bool(errors or unknown))
        self.warning.setText(advice.explanation(errors) if errors else tr("覆盖范围待核实"))
        self.search.setText(tr("查看可用基组") if errors else tr("搜索"))
        self.query.setPlaceholderText(tr("搜索全部基组家族"))
        self.fix.clear()
        for el in dict.fromkeys(el for el, _, _ in errors):
            self.fix.addItem(tr("为 {el} 单独设置", el=el), el)
        self.one.setVisible(self.fix.count() == 1)
        self.one.setText(self.fix.itemText(0))
        self.fix.setVisible(self.fix.count() > 1)
        self._filter()
        contracted, primitives = advice.size_info(primary, groups)
        self.counts.setText(tr("基函数 {n}　·　展开原函数 {p}",
                               n=contracted or "—", p=primitives or "—"))
        return not errors
