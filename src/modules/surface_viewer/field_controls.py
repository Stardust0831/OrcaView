"""Controls shared by the surface pane's data and display sections."""

from __future__ import annotations

from PySide6.QtCore import Qt, QSignalBlocker, Signal
from PySide6.QtWidgets import (
    QWidget,
    QVBoxLayout,
    QHBoxLayout,
    QComboBox,
    QLabel,
    QDoubleSpinBox,
    QPushButton,
    QLineEdit,
    QFileDialog,
    QCheckBox,
    QSizePolicy,
)
from core import esp, ui_tokens as T
from pathlib import Path
from core.i18n import tr
from display.ui_kit import PrimaryButton, GhostButton


def _label():
    w = QLabel()
    w.setTextFormat(Qt.PlainText)
    w.setWordWrap(True)
    w.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Preferred)
    return w


class _ValueBox(QDoubleSpinBox):
    def textFromValue(self, value):
        return (
            self.locale()
            .toString(value, "f", self.decimals())
            .rstrip("0")
            .rstrip(self.locale().decimalPoint())
        )


def _spin(low, high, value, decimals=6):
    w = _ValueBox()
    w.setDecimals(decimals)
    w.setRange(low, high)
    w.setValue(value)
    w.setKeyboardTracking(False)
    w.setButtonSymbols(QDoubleSpinBox.NoButtons)
    w.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Fixed)
    return w


def _row(*items):
    w = QWidget()
    w.setSizePolicy(QSizePolicy.Preferred, QSizePolicy.Fixed)
    h = QHBoxLayout(w)
    h.setContentsMargins(0, 0, 0, 0)
    h.setSpacing(4)
    for x in items:
        h.addWidget(x)
    return w


class FieldControls(QWidget):
    molden_checked = Signal(int)

    def __init__(self, owner):
        super().__init__(owner)
        self.owner = owner
        self.result = None
        self.files = {"density": "", "field": "", "matrix": "", "tool": "", "molden": ""}
        self.molden_origin = ""
        self._file_state = ""
        self._orbitals = ()
        self._syncing = True
        self._factor = 1.0
        self._vol = 1.0
        self._syncing = False
        self._net = None
        v = QVBoxLayout(self)
        v.setSpacing(5)
        v.setContentsMargins(0, 0, 0, 0)
        self.source = QComboBox()
        self.source.addItem(tr("Molden 波函数"), "molden")
        self.source.addItem(tr("原子电荷"), "charges")
        self.source.addItem(tr("ORCA 电子密度"), "quantum")
        self.source.addItem(tr("Cube 文件"), "cube")
        self.source.currentIndexChanged.connect(self._source)
        v.addWidget(self.source)
        self.notice = _label()
        self.select_molden = QPushButton(tr("选择文件…"))
        self.select_molden.clicked.connect(lambda: self._pick("molden"))
        self.molden_row = _row(self.notice, self.select_molden)
        self.molden_row.layout().setStretch(0, 1)
        v.addWidget(self.molden_row)
        self.charge_type = QComboBox()
        self.charge_type.currentIndexChanged.connect(self._update)
        v.addWidget(self.charge_type)
        self.file_rows = {}
        for key, txt in (
            ("density", tr("电子密度")),
            ("field", tr("静电势")),
            ("matrix", tr("SCF 密度")),
            ("tool", tr("工具目录")),
        ):
            b = QPushButton(txt)
            b.clicked.connect(lambda _, k=key: self._pick(k))
            clear = QPushButton("×")
            clear.setToolTip(tr("清空"))
            clear.setFixedWidth(26)
            clear.clicked.connect(lambda _, k=key: self._clear(k))
            self.file_rows[key] = (_row(b, clear), b, txt)
            v.addWidget(self.file_rows[key][0])
        self.level = _spin(0.000001, 10, esp.ISO)
        self.iso_unit = QComboBox()
        self.iso_unit.addItems(["e/bohr³", "e/Å³"])
        self.level_row = _row(QLabel(tr("电子密度")), self.level, self.iso_unit)
        self.level_row.layout().setStretch(1, 1)
        self.level_row.layout().setStretch(2, 1)
        v.addWidget(self.level_row)
        self.net = QLineEdit()
        self.net.setPlaceholderText(tr("未知"))
        self.net.setMaximumWidth(85)
        self.net_row = _row(QLabel(tr("体系净电荷 / e")), self.net)
        v.addWidget(self.net_row)
        from PySide6.QtGui import QIntValidator

        self.net.setValidator(QIntValidator(-9999, 9999, self.net))
        self.net.editingFinished.connect(self._update)
        self.iso_unit.currentIndexChanged.connect(self._convert_iso)
        self.level.valueChanged.connect(self._update)
        self.range = QComboBox()
        for key, label in (
            ("smart", tr("绝对值第 98 百分位")),
            ("symmetric", tr("零点对称")),
            ("full", tr("完整范围")),
            ("local", tr("增强局部差异")),
            ("fixed", tr("自定义")),
        ):
            self.range.addItem(label, key)
        self.range.setCurrentIndex(self.range.findData("fixed"))
        self.unit = QComboBox()
        self.unit.addItems(list(esp.UNITS))
        self.display = _row(QLabel(tr("电势单位")), self.unit)
        self.display.layout().setStretch(1, 1)
        self.low = _spin(-1.0e5, 1.0e5, -0.03)
        self.high = _spin(-1.0e5, 1.0e5, 0.03)
        self.bounds = _row(QLabel(tr("色标范围")), self.low, QLabel("–"), self.high)
        for row in (self.bounds, self.display, self.level_row):
            row.layout().itemAt(0).widget().setMinimumWidth(64)
            row.layout().itemAt(0).widget().setStyleSheet(f"color:{T.TEXT_2};font-size:11px;")
        self.bounds.layout().setStretch(1, 1)
        self.bounds.layout().setStretch(3, 1)
        self.low.setToolTip(tr("色标下限"))
        self.high.setToolTip(tr("色标上限"))
        self.range.currentIndexChanged.connect(self._update)
        self.unit.currentIndexChanged.connect(self._convert_unit)
        self.low.valueChanged.connect(self._set_limits)
        self.high.valueChanged.connect(self._set_limits)
        self.advanced = GhostButton(tr("其他设置"))
        self.advanced.setCheckable(True)
        self.range_method = _row(QLabel(tr("色标取值")), self.range)
        self.range_method.layout().setStretch(1, 1)
        self.gpu = QCheckBox(tr("自动选择 GPU 或 CPU（实验性）"))
        self.gpu.setToolTip(tr("根据体系规模和双精度试算耗时选择设备，校验失败时使用 CPU。"))
        self.gpu.toggled.connect(self._update)
        self.backend_notice = _label()
        self.backend_notice.setStyleSheet(f"font-size:11px;color:{T.TEXT_2};")
        self.backend_notice.hide()
        self.lock = QCheckBox(tr("跨文档锁定色标和采样"))
        self.lock.toggled.connect(self._update)
        self.retry = PrimaryButton(tr("计算静电势"))
        self.stop = QPushButton(tr("取消"))
        self.stop.hide()
        self.actions = _row(self.retry, self.stop)
        self.summary = _label()
        self.summary.setStyleSheet(f"color:{T.TEXT_2};font-size:11px;")
        self.summary.hide()
        self._syncing = False
        self._visibility()

    def can_compute(self):
        src = self.source.currentData()
        return bool({"molden": self.files["molden"], "cube": self.files["density"] or self.files["field"],
                     "charges": self.charge_type.currentData()}.get(src, True))

    def action_state(self, busy=False):
        self.busy = busy
        self.stop.setVisible(busy)
        self.retry.setEnabled(not busy and self.can_compute())
        if busy:
            label = tr("计算中…")
        elif self.result is not None:
            label = tr("重新计算")
        else:
            label = tr("计算静电势")
        self.retry.setText(label)

    def _set_limits(self):
        if self._syncing:
            return
        with QSignalBlocker(self.range):
            self.range.setCurrentIndex(self.range.findData("fixed"))
        self._update()

    def _source(self):
        if self._syncing:
            return
        self.result = None
        self.summary.clear()
        self._visibility()
        self._update()

    def set_notice(self, state=""):
        self._file_state = state
        filename = self.files["molden"]
        if not filename:
            text = tr("未找到同名 Molden 文件，请手动选择。")
        elif state == "ready":
            text = {
                "companion": tr("已自动导入同名 Molden"),
                "current": tr("已载入当前 Molden"),
                "converted": tr("已载入 GBW 转换的 Molden"),
            }.get(self.molden_origin, tr("已载入所选 Molden"))
        elif state == "error":
            text = tr("未能载入 Molden，请核对文件。")
        elif state == "cancelled":
            text = tr("已取消")
        elif state == "checking":
            text = tr("正在读取 Molden…")
        elif self.molden_origin == "companion":
            text = tr("已找到同名 Molden")
        else:
            text = Path(filename).name
        self.notice.setText(text)
        self.notice.setToolTip(filename or text)
        color = T.TEXT_2 if state != "ready" else T.SUCCESS_HOVER
        self.notice.setStyleSheet(f"font-size:11px;color:{color};background:transparent;")
        self.select_molden.setText(tr("更换…") if filename else tr("选择文件…"))

    def _visibility(self):
        src = self.source.currentData()
        self.molden_row.setVisible(src == "molden")
        self.charge_type.setVisible(src == "charges")
        for k, (row, b, text) in self.file_rows.items():
            row.setVisible(src == ("cube" if k in ("density", "field") else "quantum"))
        self.net_row.setVisible(src == "charges")
        self.level_row.setVisible(
            src in ("molden", "quantum") or src == "cube" and bool(self.files["density"])
        )
        is_esp = self.owner.combo_kind.currentData() == "esp"
        self.bounds.setVisible(is_esp)
        self.range_method.setVisible(is_esp)
        self.lock.setVisible(is_esp)
        self.gpu.setVisible(is_esp and src=="molden")
        if not is_esp or src!="molden":
            self.backend_notice.hide()
        self.actions.setVisible(is_esp)
        self.summary.setVisible(is_esp and self.result is not None)
        self.retry.setEnabled(not getattr(self, "busy", False) and self.can_compute())

    def _clear(self, key):
        self.files[key] = ""
        self.file_rows[key][1].setText(self.file_rows[key][2])
        self.file_rows[key][1].setToolTip("")
        self._update()

    def _pick(self, key):
        if key == "molden":
            p, _ = QFileDialog.getOpenFileName(
                self,
                tr("Molden 波函数"),
                self.files["molden"],
                "Molden (*.molden *.molden.input *.emolden *.mld)",
            )
            if not p:
                return
            self.files["molden"] = p
            self.molden_origin = "manual"
            self.set_notice()
            self._update()
            return
        if key == "tool":
            p = QFileDialog.getExistingDirectory(self, tr("工具目录"))
        else:
            filt = "ORCA (*.scfp *.densities)" if key == "matrix" else "Cube (*.cube *.cub)"
            p, _ = QFileDialog.getOpenFileName(self, self.file_rows[key][2], "", filt)
        if not p:
            return
        self.files[key] = p
        self._file_text()
        self._update()

    def _file_text(self):

        for key, (row, b, text) in self.file_rows.items():
            p = self.files[key]
            if p:
                b.setToolTip(p)
                b.setText(b.fontMetrics().elidedText(Path(p).name, Qt.ElideMiddle, 160))

    def _convert_unit(self):
        f = esp.UNITS[self.unit.currentText()]
        for spin in (self.low, self.high):
            with QSignalBlocker(spin):
                spin.setValue(spin.value() * f / self._factor)
        self._factor = f
        self._update()

    def _convert_iso(self):
        f = 1 / esp.BOHR**3 if self.iso_unit.currentIndex() else 1.0
        with QSignalBlocker(self.level):
            self.level.setValue(self.level.value() * f / self._vol)
        self._vol = f
        self._update()

    def _update(self, *_):
        if not self._syncing:
            self._visibility()
            self.owner._emit()

    def configure(self, mapping, net, options=None, *, molden="", origin="", orbitals=()):
        self._syncing = True
        self._net = net
        self._orbitals = orbitals
        self.files["molden"] = molden
        self.molden_origin = origin
        self.charge_type.clear()
        for key, name in esp.CHARGES.items():
            if key in (mapping or {}) and mapping[key] is not None and len(mapping[key]):
                self.charge_type.addItem(name, key)
        if not self.charge_type.count():
            self.charge_type.addItem(tr("当前文件无原子电荷"), "")
        self.charge_type.addItem(tr("Gasteiger 经验电荷"), "estimate")
        if options:
            req, mode, bounds, unit = options
            self.files.update(field=req.field, tool=req.tool if req.mode == "quantum" else "")
            self.files["density" if req.mode == "cube" else "matrix"] = req.density
            self._file_text()
            if req.mode in esp.CHARGES or req.mode == "estimate":
                self.source.setCurrentIndex(self.source.findData("charges"))
                self.charge_type.setCurrentIndex(max(0, self.charge_type.findData(req.mode)))
            else:
                self.source.setCurrentIndex(max(0, self.source.findData(req.mode)))
            self.net.setText(str(req.net) if req.net is not None else "")
            self.level.setValue(req.level)
            self.gpu.setChecked(req.gpu)
            self.range.setCurrentIndex(max(0, self.range.findData(mode)))
            if bounds:
                self.low.setValue(bounds[0])
                self.high.setValue(bounds[1])
            self.unit.setCurrentText(unit)
        elif net is not None:
            self.net.setText(str(net))
        self._syncing = False
        self.set_notice()
        self._visibility()

    def values(self):
        src = self.source.currentData()
        if src == "charges":
            src = self.charge_type.currentData()
        charge = self.net.text().strip()
        net = (
            self._net
            if src in ("molden", "cube", "quantum")
            else (int(charge) if charge and charge != "-" else None)
        )
        if net is not None and self._net is not None and net != self._net:
            raise ValueError(tr("净电荷与任务记录不符。"))
        kw = dict(
            mode=src,
            gpu=src=="molden" and self.gpu.isChecked(),
            level=round(self.level.value() / self._vol, 6),
            net=net,
            molden=self.files["molden"] if src == "molden" else "",
            orbitals=self._orbitals if src == "molden" else (),
            density=self.files["density"]
            if src == "cube"
            else self.files["matrix"]
            if src == "quantum"
            else "",
            field=self.files["field"] if src == "cube" else "",
            tool=self.files["tool"] if src == "quantum" else "",
        )
        limits = (
            (self.low.value() / self._factor, self.high.value() / self._factor)
            if self.range.currentData() == "fixed"
            else None
        )
        return kw, self.range.currentData(), limits, self.unit.currentText()

    def show_result(self, result):
        self.result = result
        self.action_state(getattr(self, "busy", False))
        self._visibility()
        if not result:
            self.owner._minus.setText("−")
            self.owner._plus.setText("+")
            self.summary.clear()
            return
        method = result["esp_source"]
        if result["role"] in esp.CHARGES or result["role"] == "estimate":
            method = tr("近似 · {method}", method=method)
        if result["role"] == "molden":
            self.set_notice("ready")
        name = tr("总电子密度") if result["real_density"] else tr("近似表面")
        s = result.get("scale")
        net = result["net"]
        charge = tr("未知") if net is None else f"{net:+d} e"
        notes = [
            method,
            f"{name} · {result['step']:.4f} Å · Q {charge}",
            " × ".join(map(str, result["grid"].shape)),
        ]
        if result.get("backend"):
            notes.append({"avx2":"CPU · AVX2 / FMA","cpu":"CPU","scalar":"CPU","gpu":"GPU · OpenCL","fallback":"CPU"}[result["backend"]])
        if result["tool_version"]:
            notes.append(tr("任务版本 ORCA {v}", v=result["tool_version"]))
        if result["request"].frame >= 0:
            notes.append(tr("结构帧 {n}", n=result["request"].frame + 1))
        if result["point_charges"] is not None:
            notes.append(f"Σq = {result['point_charges'].sum():.6g} e")
        if result.get("net") is None:
            notes.append(tr("净电荷未核实"))
        text = name
        if s:
            if result["role"] in esp.CHARGES or result["role"] == "estimate":
                text = tr("静电势估算值")
            else:
                text = tr("表面静电势")
        if s:
            if self.range.currentData() != "fixed":
                for field, value in ((self.low, s.low), (self.high, s.high)):
                    with QSignalBlocker(field):
                        field.setValue(value * self._factor)
            unit = self.unit.currentText()
            f = esp.UNITS[unit]
            text += f"   {esp.tick(s.minimum * f)} … {esp.tick(s.maximum * f)} {unit}"
            notes.append(tr("截断面积 {p:.2f}%", p=s.clipped * 100))
            if s.flat:
                text += "\n" + tr("变化低于可分辨精度")
            elif max(abs(s.minimum), abs(s.maximum)) < 0.01:
                notes.append(tr("电势较弱，请核对来源。"))
        self.summary.setText(text)
        if s:
            from PySide6.QtGui import QColor

            self.owner._minus.setText(esp.tick(s.low * f))
            self.owner._plus.setText(esp.tick(s.high * f))
            lut = result["legend_lut"]
            stops = ", ".join(
                f"stop:{j / 8:.3f} {QColor.fromRgbF(*map(float, lut[j * 32])).name()}" for j in range(9)
            )
            self.owner._esp_bar.setStyleSheet(
                f"background:qlineargradient(x1:0,y1:0,x2:1,y2:0,{stops});border-radius:3px;"
            )
        self.summary.setToolTip("\n".join(notes))
