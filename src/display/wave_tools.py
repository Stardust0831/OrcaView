"""The settings page and the retry dialog edit the same independent tool records."""
from __future__ import annotations

from dataclasses import replace
import re
import shutil

from PySide6.QtCore import Qt, QSignalBlocker
from PySide6.QtWidgets import (QWidget, QDialog, QVBoxLayout, QHBoxLayout, QFormLayout,
                               QLabel, QLineEdit, QPushButton, QCheckBox, QComboBox,
                               QDialogButtonBox, QMessageBox, QFileDialog, QSpinBox,
                               QScrollArea, QSizePolicy)
from shiboken6 import isValid

from core import settings, wave
from core.i18n import tr
from core.tasks import run_in_background


def line(*widgets):
    row = QWidget()
    layout = QHBoxLayout(row)
    layout.setContentsMargins(0, 0, 0, 0)
    for widget in widgets:
        layout.addWidget(widget)
    return row


def button(text, slot=None):
    b = QPushButton(text)
    b.setAutoDefault(False)
    if slot:
        b.clicked.connect(slot)
    return b


def note():
    w = QLabel()
    w.setTextFormat(Qt.PlainText)
    w.setWordWrap(True)
    w.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Preferred)
    return w


def choose(combo, value):
    combo.setCurrentIndex(max(0, combo.findData(value)))


def number(default):
    w = QSpinBox()
    w.setRange(1, 604800)
    w.setValue(default)
    w.setSuffix(" s")
    return w


def scroll_body(dialog):
    outer = QVBoxLayout(dialog)
    scroll = QScrollArea()
    scroll.setWidgetResizable(True)
    scroll.setFrameShape(QScrollArea.NoFrame)
    body = QWidget()
    layout = QVBoxLayout(body)
    layout.setAlignment(Qt.AlignTop)
    scroll.setWidget(body)
    outer.addWidget(scroll)
    area = dialog.screen().availableGeometry()
    dialog.resize(min(640, area.width()-50), min(600, area.height()-60))
    return outer, layout


def ask_name(parent, tool, others):
    if not tool.name or tool.name in others:
        QMessageBox.warning(parent, tr("波函数转换"),
                            tr("请输入不重复的工具名称。"))
        return False
    if re.search(r"PRIVATE KEY|(?:password|passwd|token|secret)\s*=", tool.init, re.I):
        QMessageBox.warning(parent, tr("提示"), tr("初始化命令中不可保存凭据。"))
        return False
    return True


class ToolForm(QWidget):
    def __init__(self, parent, *, sites=None, cluster=None):
        super().__init__(parent)
        self.fixed_site = cluster
        self.form = form = QFormLayout(self)
        form.setContentsMargins(0, 0, 0, 0)
        form.setRowWrapPolicy(QFormLayout.WrapLongRows)
        form.setFieldGrowthPolicy(QFormLayout.AllNonFixedFieldsGrow)
        self.mode = QComboBox()
        for label, kind in [(tr("本机"), "local"), ("WSL", "wsl"), (tr("SSH 集群"), "ssh")]:
            self.mode.addItem(label, kind)
        form.addRow(tr("执行环境"), self.mode)
        self.name = QLineEdit()
        form.addRow(tr("工具名称"), self.name)
        self.site = QComboBox()
        self.site.addItem(tr("当前站点"), "")
        if not cluster:
            for name in sorted(sites if sites is not None else settings.get("ssh_presets", {})):
                self.site.addItem(name, name)
        form.addRow(tr("SSH 站点"), self.site)
        self.path = QLineEdit()
        self.browse = button("…", self._browse)
        self.browse.setToolTip(tr("选择 orca_2mkl 程序"))
        self.folder = button(tr("目录"), self._folder)
        self.path_row = line(self.path, self.browse, self.folder)
        form.addRow("orca_2mkl", self.path_row)
        self.distro = QLineEdit()
        self.distro.setPlaceholderText(tr("留空使用默认发行版"))
        form.addRow(tr("WSL 发行版"), self.distro)
        self.version = QLineEdit()
        self.version.setPlaceholderText(tr("未知，可手动标注"))
        self.source = QLabel()
        self.version_row = line(self.version, self.source)
        form.addRow(tr("工具版本"), self.version_row)
        self.advanced = QCheckBox(tr("高级选项"))
        form.addRow(self.advanced)
        self.init, self.workdir, self.queue = QLineEdit(), QLineEdit(), QLineEdit()
        self.init.setPlaceholderText("module load …")
        for w in (self.queue, self.workdir):
            w.setPlaceholderText(tr("沿用站点设置"))
        form.addRow(tr("环境初始化"), self.init)
        form.addRow(tr("远程工作目录"), self.workdir)
        form.addRow(tr("分区 / 队列"), self.queue)
        self.direct = QCheckBox(tr("站点允许在登录节点直接转换"))
        self.keep = QCheckBox(tr("保留远程转换文件"))
        form.addRow(self.direct)
        form.addRow(self.keep)
        self.wait, self.timeout = number(3600), number(300)
        form.addRow(tr("排队等待"), self.wait)
        form.addRow(tr("转换时限"), self.timeout)
        self.connection = button(tr("测试连接"), lambda: self.test(True))
        self.verify = button(tr("检查转换工具"), lambda: self.test(False))
        self.checks = line(self.connection, self.verify)
        form.addRow(self.checks)
        self.feedback = note()
        form.addRow(self.feedback)
        self.mode.currentIndexChanged.connect(self._switch)
        self.advanced.toggled.connect(self.sync)
        self.direct.toggled.connect(self.sync)
        for w in (self.version, self.path, self.init, self.distro):
            w.textEdited.connect(self._invalidate)
        self.site.currentIndexChanged.connect(self._invalidate)
        self.values = {}
        self.existing = False
        self.load(wave.default_local())

    def _invalidate(self, *_):
        self.verified = ""
        self.feedback.clear()
        self.source.setText(tr("手动标注") if self.version.text() else "")

    def load(self, tool):
        with QSignalBlocker(self.mode):
            choose(self.mode, tool.mode)
        if tool.site and self.site.findData(tool.site) < 0 and not self.fixed_site:
            self.site.addItem(tool.site, tool.site)
        choose(self.site, tool.site)
        for field in ("name", "path", "version", "distro", "workdir", "queue", "init"):
            getattr(self, field).setText(getattr(tool, field))
        self._mode = self.mode.currentData()
        self.verified = tool.verified
        self.direct.setChecked(tool.direct)
        self.keep.setChecked(tool.keep)
        self.timeout.setValue(tool.timeout)
        self.wait.setValue(tool.wait)
        self.feedback.clear()
        self.sync()

    def _switch(self):
        kind = self.mode.currentData()
        self.values[self._mode] = replace(self.value(), mode=self._mode)
        if kind == "local":
            default = wave.default_local()
        elif kind == "wsl":
            path = str(settings.get("wsl_orca_dir", "")).rstrip("/")
            default = wave.Tool(mode=kind, path=path + "/orca_2mkl" if path else "")
        else:
            default = wave.Tool(mode="ssh")
        self.load(self.values.get(kind, default))

    def sync(self):
        mode = self.mode.currentData()
        ssh = mode == "ssh"
        show = self.advanced.isChecked()
        self.browse.setVisible(mode == "local")
        self.folder.setVisible(mode == "local")
        self.connection.setVisible(ssh)
        self.verify.setVisible(not self.existing)
        self.form.setRowVisible(self.site, ssh)
        self.form.setRowVisible(self.distro, mode == "wsl")
        self.form.setRowVisible(self.path_row, not self.existing)
        self.form.setRowVisible(self.version_row, not self.existing)
        for w in (self.init, self.workdir, self.queue, self.direct, self.keep, self.wait):
            self.form.setRowVisible(w, ssh and show and not self.existing and
                                    not (self.direct.isChecked() and w in (self.wait, self.queue)))
        self.form.setRowVisible(self.timeout, show and not self.existing)
        self.path.setPlaceholderText("orca_2mkl.exe" if mode == "local" else "/opt/orca/orca_2mkl")
        self.source.setText((tr("自动识别") if self.verified else tr("手动标注")) if self.version.text() else "")
        if mode == "wsl" and not shutil.which("wsl.exe"):
            self.feedback.setText(wave.message("wsl"))

    def value(self):
        fields = {key: getattr(self, key).text().strip() for key in
                  ("name", "path", "version", "distro", "workdir", "queue", "init")}
        return wave.Tool(**fields, verified=self.verified, mode=self.mode.currentData(), site=self.site.currentData(),
                         direct=self.direct.isChecked(), keep=self.keep.isChecked(),
                         timeout=self.timeout.value(), wait=self.wait.value())

    def _browse(self):
        path, _ = QFileDialog.getOpenFileName(self, tr("选择 orca_2mkl 程序"), "", "orca_2mkl (orca_2mkl.exe orca_2mkl)")
        if path:
            self.path.setText(path)
            self._invalidate()

    def _folder(self):
        path = QFileDialog.getExistingDirectory(self, tr("目录"))
        if path:
            self.path.setText(wave.executable(path) or path)
            self._invalidate()

    def test(self, connection=False):
        tool = self.value()
        self.checks.setEnabled(False)
        self.feedback.setText(tr("正在检查…"))
        def finish(version, err):
            if not isValid(self):
                return
            self.checks.setEnabled(True)
            if self.value() != tool:
                return
            if err:
                self.feedback.setText(wave.message(getattr(err, "category", "ssh" if tool.mode == "ssh" else "runtime")))
                return
            if not connection and version:
                self.version.setText(version)
                self.verified = wave.tool_stamp(tool)
                self.sync()
            self.feedback.setText(tr("检查通过"))
        run_in_background(wave.probe, (tool, connection, self.fixed_site), on_done=finish, ssh=tool.mode == "ssh")


class ToolManager(QWidget):
    def __init__(self, parent, editor):
        super().__init__(parent)
        self.editor = editor
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.items = QComboBox()
        layout.addWidget(self.items)
        self.edit = button(tr("编辑"), lambda: self.modify(True))
        self.test_button = button(tr("测试"), self.test)
        self.remove_button = button(tr("移除"), self.remove)
        self.default_button = button(tr("设为默认"), self.set_default)
        layout.addWidget(line(button(tr("添加"), lambda: self.modify(False)),
                              self.edit, self.test_button, self.default_button, self.remove_button))
        self.feedback = note()
        layout.addWidget(self.feedback)
        self.items.currentIndexChanged.connect(self._enable)
        self.load([], "")

    def load(self, tools, default):
        self.records = [wave.Tool.load(t) for t in tools]
        self.default = default
        self.refresh(default)

    def refresh(self, name=""):
        self.items.clear()
        self.items.addItem(("✓  " if not self.default else "") + tr("跟随 ORCA 安装目录"), "")
        for t in self.records:
            self.items.addItem(("✓  " if t.name == self.default else "") + f"{t.name} · {t.mode.upper()} {t.version}", t.name)
        choose(self.items, name)
        self._enable()

    def _enable(self):
        self.edit.setEnabled(self.items.currentIndex() > 0)
        self.remove_button.setEnabled(self.items.currentIndex() > 0)
        self.feedback.clear()

    def set_default(self):
        self.default = self.items.currentData()
        self.refresh(self.default)

    def remove(self):
        item = self.records.pop(self.items.currentIndex()-1)
        if self.default == item.name:
            self.default = ""
        self.refresh(self.default)

    def modify(self, edit):
        idx = self.items.currentIndex()-1
        dlg = QDialog(self)
        dlg.setWindowTitle(tr("波函数转换"))
        outer, content = scroll_body(dlg)
        form = ToolForm(dlg, sites=self.editor.saved)
        if edit:
            form.load(self.records[idx])
        content.addWidget(form)
        controls = QDialogButtonBox(QDialogButtonBox.Ok | QDialogButtonBox.Cancel)
        controls.rejected.connect(dlg.reject)
        def save():
            t = form.value()
            if not ask_name(dlg, t, [r.name for i, r in enumerate(self.records) if not edit or i != idx]):
                return
            if edit:
                if self.records[idx].name == self.default:
                    self.default = t.name
                self.records[idx] = t
            else:
                self.records.append(t)
            self.refresh(t.name)
            dlg.accept()
        controls.accepted.connect(save)
        outer.addWidget(controls)
        dlg.exec()
        dlg.deleteLater()

    def test(self):
        idx = self.items.currentIndex()-1
        tool = self.records[idx] if idx >= 0 else wave.default_local()
        self.feedback.setText(tr("正在检查…"))
        def done(version, error):
            if not isValid(self) or self.items.currentIndex() != idx + 1:
                return
            if error:
                self.feedback.setText(wave.message(getattr(error, "category", "runtime")))
            else:
                if idx >= 0 and self.records[idx] == tool and version:
                    self.records[idx] = replace(tool, verified=wave.tool_stamp(tool), version=version)
                    self.refresh(tool.name)
                self.feedback.setText(tr("检查通过"))
        run_in_background(wave.probe, (tool,), on_done=done, ssh=tool.mode == "ssh")
