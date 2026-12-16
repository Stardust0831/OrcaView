"""Additional keywords. The line edit is the single source for manual and quick entry."""
from PySide6.QtCore import QLocale, QSignalBlocker, Qt
from PySide6.QtWidgets import (QComboBox, QDoubleSpinBox, QGridLayout, QHBoxLayout,
                               QLabel, QPushButton, QSizePolicy, QWidget)

from core import ui_tokens as T
from core.i18n import tr
from .data import QUICK_EXTRA_KEYWORDS
from .keyword_parameters import CENTERS, FLAGS, VECTORS, inline_parameters


class KeywordOptionsMixin:
    def _build_keyword_parameters(self, layout, page, width):
        self._keyword_buttons = {}
        self._kw_error = QLabel(tr("请在下方填写参数，或按手册用逗号分隔各分量。"))
        self._kw_error.setWordWrap(True)
        self._kw_error.setStyleSheet(f"color: {T.DANGER};")
        layout.addWidget(self._kw_error)
        self.extra_kw_edit.editingFinished.connect(self._apply_inline_parameters)
        self._param_rows = {}
        self._components = {}

        def row(key, caption):
            box = QWidget(page)
            line = QHBoxLayout(box)
            line.setContentsMargins(0, 0, 0, 0)
            label = QLabel(caption)
            label.setFixedWidth(width)
            line.addWidget(label)
            layout.addWidget(box)
            self._param_rows[key] = box
            return line

        for key, axes in (*VECTORS.items(), ("EFieldOrigin", ("X", "Y", "Z"))):
            spins = self._components[key] = []
            for index, axis in enumerate(axes):
                if index % 3 == 0:
                    caption = tr("原点坐标") if key == "EFieldOrigin" else key + " (a.u.)"
                    line = row(key + str(index), caption if not index else "")
                spin = QDoubleSpinBox()
                spin.setLocale(QLocale.c())
                spin.setRange(-1e6, 1e6)
                spin.setDecimals(10)
                spin.setSingleStep(0.001)
                spin.setPrefix(axis + "  ")
                spin.setButtonSymbols(QDoubleSpinBox.ButtonSymbols.NoButtons)
                spin.setMinimumWidth(60)
                spin.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Fixed)
                spin.setFixedHeight(28)
                spin.valueChanged.connect(self._refresh_summary)
                line.addWidget(spin, 1)
                spins.append(spin)
        self._origin = QComboBox()
        for title, key in ((tr("坐标原点"), ""), (tr("质心"), CENTERS[0]),
                           (tr("核电荷中心"), CENTERS[1]), (tr("指定坐标（与分子坐标单位一致）"), "xyz")):
            self._origin.addItem(title, key)
        row("origin", tr("电场原点")).addWidget(self._origin, 1)
        self._origin.currentIndexChanged.connect(self._sync_keyword_options)
        self._origin.currentIndexChanged.connect(self._refresh_summary)
        self._smear = QDoubleSpinBox()
        self._smear.setDecimals(3)
        self._smear.setRange(0.001, 1e6)
        self._smear.setSuffix(" K")
        self._smear.setValue(5000)
        self._smear.valueChanged.connect(self._refresh_summary)
        row("temperature", tr("电子展宽温度")).addWidget(self._smear, 1)

    def _keyword_grid(self, layout, page, start, end):
        grid = QGridLayout()
        grid.setSpacing(5)
        for i, (key, tip) in enumerate(QUICK_EXTRA_KEYWORDS[start:end]):
            title = {"EField": tr("电场 EField"), "QField": tr("四极场 QField"),
                     "SmearTemp": tr("电子展宽"), "StabilityAnalysis": tr("稳定性检查")}.get(key, key)
            button = QPushButton(title, page)
            button.setProperty("literalText", title == key)
            button.setCheckable(True)
            button.setAutoDefault(False)
            button.setFixedHeight(28)
            button.setToolTip(tr(tip))
            button.setCursor(Qt.CursorShape.PointingHandCursor)
            button.setStyleSheet(
                f"QPushButton {{ background: {T.SURFACE}; color: {T.TEXT_2};"
                f" border: 1px solid {T.LINE_STRONG}; border-radius: 5px; padding: 0 3px; }}"
                f"QPushButton:hover {{ background: {T.ACCENT_SOFT}; border-color: {T.ACCENT_RING}; }}"
                f"QPushButton:checked {{ background: {T.ACCENT}; border-color: {T.ACCENT}; color: {T.SURFACE}; }}")
            button.toggled.connect(lambda on, k=key: self._toggle_extra_keyword(k, on))
            grid.addWidget(button, i // 4, i % 4)
            grid.setColumnStretch(i % 4, 1)
            self._keyword_buttons[key] = button
        layout.addLayout(grid)
        for name, key in FLAGS.items():
            if key in self._keyword_buttons:
                setattr(self, "chk_" + name, self._keyword_buttons[key])

    def _implicit_keywords(self):
        if self.chk_adv_method.isChecked():
            for token, check in (("AutoAux", self.autoaux_check), ("StabilityAnalysis", self.stability_check)):
                if check.isChecked():
                    yield token, check
            for combo in (self.scf_strategy_combo, self.scf_guess_combo):
                if combo.currentData():
                    yield str(combo.currentData()), combo
        from .form_rules import _FREQ_TASKS
        if (self.chk_adv_task.isChecked() and self.task_combo.currentData() in _FREQ_TASKS
                and self.mass2016_check.isChecked()):
            yield "Mass2016", self.mass2016_check

    def _toggle_extra_keyword(self, token, checked=None):
        self._apply_inline_parameters()
        key = token.lower()
        tokens = self.extra_kw_edit.text().split()
        if checked is None:
            checked = not any(t.lower() == key for t in tokens)
        remove = {key}
        if checked:
            for group in ({"soscf", "nososcf"}, {"trah", "notrah"}, {"slowconv", "veryslowconv"}):
                if key in group:
                    remove.update(group)
        for k, control in list(self._implicit_keywords()):
            if k.lower() in remove:
                if isinstance(control, QComboBox):
                    control.setCurrentIndex(0)
                else:
                    control.setChecked(False)
        tokens = [t for t in tokens if t.lower() not in remove]
        if checked:
            tokens.append(token)
        self.extra_kw_edit.setText(" ".join(tokens))
        self._sync_keyword_options()

    def _apply_inline_parameters(self):
        text, parsed, valid = inline_parameters(self.extra_kw_edit.text())
        if not valid or not parsed:
            return
        for key, values in parsed.items():
            if key == "SmearTemp":
                self._smear.setValue(values)
            else:
                for spin, value in zip(self._components[key], values):
                    spin.setValue(value)
        self.extra_kw_edit.setText(text)

    def _sync_keyword_options(self, *_):
        text, _, valid = inline_parameters(self.extra_kw_edit.text())
        self._kw_error.setVisible(not valid)
        keys = {k.lower() for k in text.split()}
        keys.update(k.lower() for k, _ in self._implicit_keywords())
        for key, btn in self._keyword_buttons.items():
            with QSignalBlocker(btn):
                btn.setChecked(key.lower() in keys)
        for key in ("EField0", "QField0", "QField3"):
            self._param_rows[key].setVisible(key[:-1].lower() in keys)
        active = bool(keys & {"efield", "qfield"})
        self._param_rows["origin"].setVisible(active)
        self._param_rows["EFieldOrigin0"].setVisible(active and self._origin.currentData() == "xyz")
        self._param_rows["temperature"].setVisible("smeartemp" in keys)

    def _keyword_parameters(self):
        keys = {k.lower() for k in self.extra_kw_edit.text().split()}
        result = {}
        for key, spins in self._components.items():
            if key.lower() in keys and key in VECTORS:
                result[key] = [s.value() for s in spins]
        if result and self._origin.currentData():
            origin = self._origin.currentData()
            if origin == "xyz":
                origin = [s.value() for s in self._components["EFieldOrigin"]]
            result["EFieldOrigin"] = origin
        if "smeartemp" in keys:
            result["SmearTemp"] = self._smear.value()
        return result

    def _restore_keyword_options(self, cfg):
        params = cfg.get("extra_parameters") or {}
        origin = params.get("EFieldOrigin", "")
        self._origin.setCurrentIndex(max(0, self._origin.findData("xyz" if isinstance(origin, list) else origin)))
        for key, spins in self._components.items():
            values = params.get(key)
            for i, spin in enumerate(spins):
                spin.setValue(float(values[i]) if isinstance(values, list) and i < len(values) else 0)
        self._smear.setValue(float(params.get("SmearTemp", 5000)))
        tokens = (cfg.get("extra_keywords") or "").split()
        for name, token in FLAGS.items():
            if cfg.get(name) and token.lower() not in {k.lower() for k in tokens}:
                tokens.append(token)
        self.extra_kw_edit.setText(" ".join(tokens))
        self._sync_keyword_options()
