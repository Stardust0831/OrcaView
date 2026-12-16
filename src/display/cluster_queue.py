"""A shared, account-scoped queue feed and its read-only job browser."""
from __future__ import annotations

from html import escape
import posixpath
import weakref

from PySide6.QtCore import QObject, Qt, QTimer, Signal
from PySide6.QtWidgets import (
    QAbstractItemView, QComboBox, QDialog, QHBoxLayout, QHeaderView, QLabel, QLineEdit,
    QPushButton, QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget,
)
from shiboken6 import isValid

from core import ui_tokens as T
from core.cluster_jobs import FAILURES, FINISHED, fetch_jobs, merge_jobs, queue_summary, status_text
from core.i18n import attach_retranslator, tr
from core.ssh_monitor import SSHError, remote_path
from core.tasks import run_in_background

_sessions = weakref.WeakValueDictionary()


def session_for(cluster):
    session = _sessions.get(cluster)
    if session is None:
        session = _sessions[cluster] = QueueSession(cluster)
    return session


class QueueSession(QObject):
    changed = Signal()

    def __init__(self, cluster):
        super().__init__()
        self.cluster = cluster
        self.jobs = {}  # Matches and individually watched jobs, including missing records.
        self.account = {}  # Current successful query only, without automatic promotion.
        self.warning = ""
        self.busy = False
        self.watchers = weakref.WeakSet()
        self.timer = QTimer(self)
        self.timer.setInterval(cluster.interval * 1000)
        self.timer.timeout.connect(self._tick)

    def start(self, widget):
        self.watchers.add(widget)
        if not self.timer.isActive():
            self.timer.start()
            self.refresh()

    def stop(self, widget):
        self.watchers.discard(widget)
        if not self.watchers:
            self.timer.stop()

    def _tick(self):
        if any(isValid(w) for w in self.watchers):
            self.refresh()
        else:
            self.timer.stop()

    def submitted(self, job):
        self.jobs[job.id] = job
        self.account[job.id] = job
        self.changed.emit()

    def refresh(self):
        if self.busy:
            return
        self.busy = True
        self.changed.emit()
        known = set(self.jobs)
        matches = {k for k, job in self.jobs.items() if job.match}
        requested = {getattr(w, "_queue_job_id", "") for w in self.watchers} - {""}

        def fetch():
            try:
                return fetch_jobs(self.cluster, matches, include_all=True)
            except SSHError as exc:
                return None, str(exc)

        def ready(result, err):
            if not isValid(self):
                return
            self.busy = False
            records, self.warning = result or (None, tr("查询失败。"))
            if records is not None:
                # A new submission can finish after this query started. Keep
                # stale jobs for the monitor only, never as current queue rows.
                added = {k: v for k, v in self.jobs.items() if k not in known and k not in records}
                tracked = {k: j for k, j in records.items() if j.match or k in requested}
                previous = {k: v for k, v in self.jobs.items() if k in known and
                            (k in tracked or k in requested or v.state not in FINISHED)}
                self.jobs = merge_jobs(previous, tracked) | added
                self.account = {k: self.jobs.get(k, job) for k, job in records.items()} | added
            else:
                self.warning = tr("队列未更新。") + self.warning
            self.changed.emit()
        run_in_background(fetch, on_done=ready, ssh=True)


class QueueView(QWidget):
    open_output = Signal(object, str, str)

    def __init__(self, cluster, parent=None):
        super().__init__(parent)
        self.session = session_for(cluster)
        self.session.changed.connect(self.render)
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        header = QHBoxLayout()
        heading = QLabel()
        heading.setTextFormat(Qt.TextFormat.PlainText)
        heading.setText(f"{cluster.kind} · {cluster.profile.host}")
        header.addWidget(heading, 1)
        self.scope = QComboBox()
        self.scope.addItems([tr("仅 ORCA 作业"), tr("当前账号全部作业")])
        self.scope.currentIndexChanged.connect(self.render)
        header.addWidget(self.scope)
        self.filter = QComboBox()
        self.filter.addItems([tr("全部状态"), tr("活动作业"), tr("异常作业"), tr("已结束"),
                              tr("仅队列查询"), tr("仅历史记录")])
        self.filter.currentIndexChanged.connect(self.render)
        header.addWidget(self.filter)
        self.refresh = QPushButton(tr("刷新"))
        self.refresh.clicked.connect(self.session.refresh)
        header.addWidget(self.refresh)
        root.addLayout(header)
        self.info = QLabel()
        self.info.setTextFormat(Qt.TextFormat.PlainText)
        self.info.setWordWrap(True)
        bar = QHBoxLayout()
        bar.addWidget(self.info, 1)
        self.prev_btn = QPushButton(tr("上一页"))
        self.next_btn = QPushButton(tr("下一页"))
        self.prev_btn.clicked.connect(lambda: self._turn_page(-1))
        self.next_btn.clicked.connect(lambda: self._turn_page(1))
        bar.addWidget(self.prev_btn)
        bar.addWidget(self.next_btn)
        self._page = 0
        root.addLayout(bar)
        self.table = QTableWidget(0, 5)
        self.table.setHorizontalHeaderLabels([tr("作业号"), tr("作业名称"), tr("调度状态"),
                                              tr("退出码与原因"), tr("识别依据")])
        self.table.verticalHeader().hide()
        self.table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.table.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.table.currentCellChanged.connect(self._selected)
        self.table.doubleClicked.connect(self._open)
        self.table.setMinimumHeight(120)
        self.table.setStyleSheet(f"QTableWidget {{ color: {T.TEXT}; background: {T.SURFACE}; }}")
        root.addWidget(self.table, 1)
        footer = QHBoxLayout()
        self.output = QLineEdit()
        self.output.setPlaceholderText(tr("选择作业后可指定对应的 .out 或 .log"))
        footer.addWidget(self.output, 1)
        browse = QPushButton(tr("浏览…"))
        browse.clicked.connect(self._browse)
        footer.addWidget(browse)
        action = QPushButton(tr("监控输出"))
        action.clicked.connect(self._open)
        footer.addWidget(action)
        root.addLayout(footer)
        self.render()
        attach_retranslator(self)

    def on_language_changed(self):
        self._rendered = None
        self.render()

    def showEvent(self, event):
        super().showEvent(event)
        self.session.start(self)
        self.render()

    def hideEvent(self, event):
        self.session.stop(self)
        super().hideEvent(event)

    def selected_id(self):
        cell = self.table.item(self.table.currentRow(), 0)
        return cell.text() if cell else ""

    def _selected(self, *_):
        job = self.session.account.get(self.selected_id())
        self.output.setText(job.output if job else "")

    def _browse(self):
        from display.ssh_profile import RemoteFileDialog
        job = self.session.account.get(self.selected_id())
        if job:
            dialog = RemoteFileDialog(self.session.cluster.profile,
                                      posixpath.dirname(self.output.text()) or job.directory, self)
            if dialog.exec():
                self.output.setText(dialog.selected)
                self.output.setModified(True)
            dialog.deleteLater()

    def _open(self, *_):
        if not self.selected_id():
            self.info.setText(tr("请先选择一个作业。"))
            return
        try:
            path = remote_path(self.output.text(), output=True)
        except SSHError as exc:
            self.info.setText(str(exc))
            return
        self.open_output.emit(self.session.cluster, path, self.selected_id())

    def _turn_page(self, delta):
        self._page += delta
        self.render()

    def render(self, *_):
        session = self.session
        self.refresh.setEnabled(not session.busy)
        self.info.setStyleSheet(f"color: {T.DANGER if session.warning else T.TEXT_2};")
        mode = self.filter.currentIndex()
        scope = self.scope.currentIndex()
        if getattr(self, "_filter", None) != (mode, scope):
            self._page = 0
            self._filter = (mode, scope)
        jobs = [job for job in session.account.values() if (scope or job.match) and
                (True, job.state not in FINISHED, job.state in FAILURES, job.state in FINISHED,
                 not job.historical, job.historical)[mode]]
        jobs.sort(key=lambda j: (j.state in FINISHED, j.historical))
        # Bound native item creation per refresh for large job arrays.
        size = 150
        pages = max(1, (len(jobs) + size - 1) // size)
        self._page = min(max(0, self._page), pages - 1)
        for btn in (self.prev_btn, self.next_btn):
            btn.setVisible(pages > 1)
        self.prev_btn.setEnabled(self._page > 0)
        self.next_btn.setEnabled(self._page + 1 < pages)
        message = [queue_summary(session.account)]
        if pages > 1:
            message.append(f"{self._page + 1}/{pages}")
        if session.busy:
            message.append(tr("正在查询…"))
        elif session.warning:
            message.append(session.warning)
        elif not scope and any(not j.match for j in session.account.values()):
            message.append(tr("切换到「当前账号全部作业」可查看未识别项。"))
        self.info.setText("  ".join(message))
        jobs = jobs[self._page * size:(self._page + 1) * size]
        signature = (mode, scope, tuple(jobs))
        if getattr(self, "_rendered", None) == signature:
            return
        self._rendered = signature
        labels = {"submitted": "OrcaView", "name": tr("作业名称"), "command": tr("执行命令"),
                  "pattern": tr("作业名匹配"), "directory": tr("工作目录"), "known": tr("已跟踪")}
        selected = self.selected_id()
        old = self.table.blockSignals(True)
        self.table.setRowCount(len(jobs))
        self.table.setCurrentCell(-1, -1)
        for i, job in enumerate(jobs):
            for col, value in enumerate((job.id, job.name, status_text(job.state),
                                         " · ".join(x for x in (job.code, job.reason) if x),
                                         labels.get(job.match, tr("未识别")))):
                cell = QTableWidgetItem(value)
                if col == 1 and job.directory:
                    cell.setToolTip(escape(job.directory))
                if col == 2 and job.state in FAILURES:
                    from PySide6.QtGui import QColor
                    cell.setForeground(QColor(T.DANGER))
                self.table.setItem(i, col, cell)
            if job.id == selected:
                self.table.setCurrentCell(i, 0)
        if self.table.currentRow() < 0 and jobs:
            self.table.setCurrentCell(0, 0)
        self.table.blockSignals(old)
        if self.selected_id() != selected or not self.output.isModified():
            self._selected()


class QueueDialog(QDialog):
    def __init__(self, cluster, parent):
        super().__init__(parent)
        self.setWindowTitle(tr("计算监控 · SSH 作业队列"))
        self.resize(800, 440)
        self.view = QueueView(cluster, self)
        self.switch_source = QPushButton(tr("切换到本机或其他输出…"), self)
        layout = QVBoxLayout(self)
        layout.addWidget(self.view, 1)
        layout.addWidget(self.switch_source, 0, Qt.AlignmentFlag.AlignRight)
        attach_retranslator(self, static=False)

    def on_language_changed(self):
        self.setWindowTitle(tr("计算监控 · SSH 作业队列"))
        self.switch_source.setText(tr("切换到本机或其他输出…"))
