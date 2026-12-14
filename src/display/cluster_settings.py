"""Edit connection-bound scheduler profiles in the ORCA settings page."""
from __future__ import annotations

from PySide6.QtCore import QSignalBlocker, Qt
from PySide6.QtWidgets import (QCheckBox, QComboBox, QFormLayout, QHBoxLayout, QLabel,
                               QLineEdit, QMessageBox, QPlainTextEdit, QPushButton,
                               QSpinBox, QVBoxLayout, QWidget)
from shiboken6 import isValid

from core.cluster import Cluster, PRESETS
from core.cluster_jobs import fetch_jobs, queue_summary
from core.i18n import tr
from core.ssh_monitor import SSHError
from core.tasks import run_in_background


def _line(*items):
    layout = QHBoxLayout()
    for item in items:
        layout.addWidget(item)
    return layout


def _note(text):
    label = QLabel(text)
    label.setTextFormat(Qt.TextFormat.PlainText)
    label.setWordWrap(True)
    return label


class ClusterEditor(QWidget):
    def __init__(self, ssh, parent):
        super().__init__(parent)
        self.ssh = ssh
        self.saved = {}
        self.drafts = {}
        self._kind = ""
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        self.names = QComboBox()
        self.names.setEditable(True)
        self.names.setInsertPolicy(QComboBox.InsertPolicy.NoInsert)
        self.names.lineEdit().setPlaceholderText(tr("配置名称（可选）"))
        self.names.activated.connect(self._select)
        self.names.setMinimumWidth(120)
        store = QPushButton(tr("记住此配置"))
        store.clicked.connect(self._store)
        forget = QPushButton(tr("移除"))
        forget.clicked.connect(self._forget)
        root.addLayout(_line(self.names, store, forget))
        self.kind = QComboBox()
        self.kind.addItem(tr("仅 SFTP 文件监控"), "")
        for key in PRESETS:
            self.kind.addItem(tr("自定义命令") if key == "Custom" else key, key)
        form = QFormLayout()
        form.addRow(tr("调度系统"), self.kind)
        root.addLayout(form)
        self.body = QWidget()
        root.addWidget(self.body)
        box = QVBoxLayout(self.body)
        box.setContentsMargins(0, 0, 0, 0)
        self.auto = QCheckBox(tr("打开计算监控时自动进入我的 ORCA 队列"))
        box.addWidget(self.auto)
        self.interval = QSpinBox()
        self.interval.setRange(10, 600)
        self.interval.setSuffix(" s")
        self.query, self.history, self.output, self.pattern = [QLineEdit() for _ in range(4)]
        self.query.setPlaceholderText(tr("仅查询登录用户的作业"))
        self.history.setPlaceholderText(tr("可留空，部分集群未启用历史查询"))
        self.pattern.setPlaceholderText(tr("额外的 ORCA 作业名规则，如 chem-orca-*"))
        self.output.setPlaceholderText(tr("相对工作目录，例如 {job_name}.out 或 run.log"))
        form = QFormLayout()
        form.addRow(tr("队列查询"), self.query)
        form.addRow(tr("历史查询"), self.history)
        form.addRow(tr("作业名匹配"), self.pattern)
        form.addRow(tr("输出文件规则"), self.output)
        self.test = QPushButton(tr("测试查询"))
        self.test.clicked.connect(self._test)
        form.addRow(tr("刷新间隔"), _line(self.interval, self.test))
        box.addLayout(form)
        self.protocol = _note("")
        self.feedback = _note("")
        box.addWidget(self.protocol)
        box.addWidget(self.feedback)
        box.addWidget(_note(tr("远程提交（可选） · 仅使用可信的远程命令和脚本，不要填写密码或密钥内容。")))
        self.workdir, self.orca, self.queue, self.walltime, self.submit = [QLineEdit() for _ in range(5)]
        self.orca.setPlaceholderText("/opt/orca/orca")
        self.queue.setPlaceholderText(tr("留空使用集群默认队列"))
        form = QFormLayout()
        form.addRow(tr("工作目录"), self.workdir)
        form.addRow(tr("远程 ORCA"), self.orca)
        form.addRow(tr("分区或队列"), self.queue)
        form.addRow(tr("时限（时:分:秒）"), self.walltime)
        form.addRow(tr("提交命令"), self.submit)
        box.addLayout(form)
        self.script = QPlainTextEdit()
        self.script.setMinimumHeight(200)
        self.script.setLineWrapMode(QPlainTextEdit.LineWrapMode.NoWrap)
        box.addWidget(self.script)
        box.addWidget(_note(tr("可在脚本中加载模块。{cores} 为峰值核数，{maxcore} 为单核 MB，{memory_mb} 为峰值总内存预留 25% 余量后的申请量。")))
        reset = QPushButton(tr("恢复当前调度器的命令与脚本"))
        reset.clicked.connect(self._reset)
        box.addWidget(reset)
        self.kind.currentIndexChanged.connect(self._switch)
        self.set_data({}, {})
        for signal in (ssh.host.textChanged, ssh.user.textChanged, ssh.port.valueChanged):
            signal.connect(self._on_endpoint_changed)

    def _on_endpoint_changed(self, *_):
        # Never silently apply commands saved for a different account or host.
        if self._bound and self._bound != self._endpoint():
            self.names.setCurrentIndex(-1)
            self._load({})

    def _endpoint(self):
        p = self.ssh.profile()
        return (p.host, p.port, p.user) if p.host and p.user else None

    def _set_commands(self, cluster):
        for key in ("submit", "history", "query"):
            getattr(self, key).setText(getattr(cluster, key))
            getattr(self, key).setCursorPosition(0)
        self.script.setPlainText(cluster.script)
        self.body.setVisible(bool(cluster.kind))
        self.feedback.clear()
        self.protocol.setText({
            "Custom": tr("每行用 | 分隔作业号、状态、名称、目录、命令、退出码、输出路径、原因。后五列可省略。提交命令须输出作业号。"),
            "PBS": tr("使用 PBS Professional 或 OpenPBS 的 JSON 输出。"),
            "Slurm": tr("使用 squeue 和 sacct 的竖线分隔格式。历史默认查询最近一天。"),
            "LSF": tr("bjobs 使用竖线分隔。预设按整机预留内存，按槽计费的站点请调整 rusage。"),
        }.get(cluster.kind, ""))

    def _switch(self):
        self._bound = self._endpoint()
        if self._kind:
            self.drafts[self._kind] = self.value(kind=self._kind)
        self._kind = self.kind.currentData()
        self._set_commands(self.drafts.get(self._kind) or Cluster.preset(self.ssh.profile(), self._kind))

    def _reset(self):
        if QMessageBox.question(self, tr("恢复预设"), tr("覆盖当前查询命令、提交命令及脚本？")) == QMessageBox.Yes:
            self._set_commands(Cluster.preset(self.ssh.profile(), self._kind))

    def set_data(self, data, saved):
        self.saved = dict(saved) if isinstance(saved, dict) else {}
        self.names.clear()
        self.names.addItems(sorted(self.saved))
        self.names.setCurrentIndex(-1)
        self._load(data)

    def _load(self, data):
        self._bound = self._endpoint()
        self.drafts.clear()
        c = Cluster.load(self.ssh.profile(), data or {})
        with QSignalBlocker(self.kind):
            self.kind.setCurrentIndex(max(0, self.kind.findData(c.kind)))
        self._kind = self.kind.currentData()
        self._set_commands(c)
        for key in ("workdir", "orca", "queue", "walltime", "output", "pattern"):
            getattr(self, key).setText(getattr(c, key))
        self.interval.setValue(c.interval)
        self.auto.setChecked(c.auto)

    def value(self, *, kind=None):
        keys = ("workdir", "orca", "queue", "walltime", "submit", "query", "history", "output", "pattern")
        return Cluster(self.ssh.profile(), kind if kind is not None else self._kind,
                       **{k: getattr(self, k).text().strip() for k in keys},
                       auto=self.auto.isChecked(), interval=self.interval.value(), script=self.script.toPlainText())

    def _store(self):
        name = self.names.currentText().strip()
        try:
            if not name or "PRIVATE KEY" in name.upper():
                raise SSHError(tr("请输入一个配置名称。"))
            self.ssh.profile().validate(check_file=False)
            entry = [self.ssh.payload(), self.value().payload()]
        except SSHError as exc:
            QMessageBox.warning(self, tr("提示"), str(exc))
            return
        if name in self.saved and QMessageBox.question(
                self, tr("覆盖配置"), tr("替换这个名称下的连接和脚本？")) != QMessageBox.Yes:
            return
        self.saved[name] = entry
        if self.names.findText(name) < 0:
            self.names.addItem(name)
        self.names.setCurrentText(name)

    def _select(self, index):
        name = self.names.itemText(index)
        entry = self.saved.get(name)
        if isinstance(entry, list) and len(entry) == 2:
            self.ssh.set_data(entry[0])
            self._load(entry[1])
            self.names.setCurrentText(name)

    def _forget(self):
        name = self.names.currentText()
        if name in self.saved:
            del self.saved[name]
            self.names.removeItem(self.names.findText(name))
            self.names.setCurrentIndex(-1)

    def _test(self):
        c = self.value()
        self.test.setEnabled(False)
        self.feedback.setText(tr("正在查询…"))

        def query():
            try:
                jobs, warning = fetch_jobs(c, include_all=True)
                return "  ".join(filter(None, (queue_summary(jobs), warning)))
            except SSHError as exc:
                return str(exc)

        def ready(result, err):
            if isValid(self):
                self.test.setEnabled(True)
                self.feedback.setText((result or tr("查询失败。")) if self.value() == c else "")
        run_in_background(query, on_done=ready, ssh=True)
