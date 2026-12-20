"""Local and SSH job-monitor launch, registration and reuse."""
from __future__ import annotations

import os
from core import settings
from core.i18n import tr


class MonitoringMixin:
    def _choose_monitor_source(self, *, launch=False, force_choose=False):
        from core.cluster import Cluster
        from display.ssh_profile import MonitorSourceDialog
        if not launch and not force_choose:
            config = Cluster.load()
            if config.kind and config.auto:
                self._open_cluster_queue(config)
                return False
        dialog = MonitorSourceDialog(self, launch=launch)
        try:
            if not dialog.exec():
                return False
            if dialog.queue_config:
                self._open_cluster_queue(dialog.queue_config)
                return False
            if not dialog.remote:
                return True
            profile, path = dialog.remote
            self._open_remote_output(dialog.monitor_config, path, dialog.job_id.text().strip(), profile)
            return False
        finally:
            dialog.deleteLater()

    def _open_cluster_queue(self, config):
        from display.cluster_queue import QueueDialog
        for win in list(self._child_windows):
            if isinstance(win, QueueDialog) and win.view.session.cluster == config:
                win.show()
                win.raise_()
                win.activateWindow()
                return
        win = QueueDialog(config, self)
        win.view.open_output.connect(self._open_remote_output)
        win.switch_source.clicked.connect(lambda: self._open_job_monitor(force_choose=True))
        self._track_child_window(win)
        win.show()

    def _open_remote_output(self, config, path, job_id="", profile=None):
        from modules.job_runner import JobRunnerWindow, RemoteOutput
        profile = config.profile if config else profile
        for window in list(self._child_windows):
            if (isinstance(window, JobRunnerWindow) and not window._closed
                    and window.remote is not None and window.remote.identity == (profile, path)):
                if config:
                    window.attach_queue(config, job_id, self._open_cluster_queue)
                window.show()
                window.raise_()
                window.activateWindow()
                return
        try:
            remote = RemoteOutput(profile, path)
        except OSError:
            from PySide6.QtWidgets import QMessageBox
            QMessageBox.warning(self, tr("提示"), tr("本地临时文件写入失败，请检查可用空间。"))
            return
        win = JobRunnerWindow(
            str(remote.local), parent=self, auto_start=False, remote=remote,
            on_open_result=self.open_file, on_sync_result=self._sync_from_job_monitor,
            on_select_step=self._select_step_from_job_monitor,
        )
        from app.wave_tasks import remote_dialog
        from core.cluster import Cluster
        win.wave_button.clicked.connect(lambda: remote_dialog(self, cluster=config or Cluster.load(profile), output=path))
        if config:
            win.attach_queue(config, job_id, self._open_cluster_queue)
        self._track_child_window(win)
        win.show()
        self.lbl_status.setText(tr("正在监控远程输出 {name}", name=remote.name))

    def _launch_and_monitor_orca(self) -> None:
        """无黑框启动 ORCA 计算并实时监控收敛信息、内存与磁盘读写。"""
        if not self._choose_monitor_source(launch=True):
            return
        from pathlib import Path
        from PySide6.QtWidgets import QFileDialog, QMessageBox

        start_dir = settings.get("last_dir", "")
        active = self._doc_by_path(None) or {}
        cur_path = "" if active.get("_ssh_mirror") else str(active.get("path") or "")
        if cur_path and os.path.isfile(cur_path):
            start_dir = os.path.dirname(cur_path)

        path, _ = QFileDialog.getOpenFileName(
            self,
            tr("选择 ORCA 输入文件以启动计算"),
            cur_path if cur_path.lower().endswith(".inp") and os.path.isfile(cur_path) else start_dir,
            tr("ORCA 输入文件 (*.inp);;所有文件 (*)"),
        )
        if not path:
            return
        settings.set("last_dir", os.path.dirname(os.path.abspath(path)))

        p = Path(path).resolve()
        out_p = p.with_suffix(".out")
        gbw_p = p.with_suffix(".gbw")
        if gbw_p.exists() and not out_p.exists():
            self._show_job_monitor(str(out_p))
            return
        if out_p.exists():
            ans = QMessageBox.question(
                self,
                tr("检测到已有计算文件"),
                tr("目录中已存在同名 .out 或 .gbw 文件：\n{name}\n\n"
                   "选择「是」直接打开已有输出实时监控；选择「否」取消，以免误覆盖已有计算结果。").format(
                    name=p.name
                ),
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                QMessageBox.StandardButton.Yes,
            )
            if ans == QMessageBox.StandardButton.Yes:
                self._show_job_monitor(str(out_p if out_p.exists() else p), require_start=False)
            return

        try:
            self._show_job_monitor(str(p), require_start=True)
        except Exception as exc:  # noqa: BLE001
            QMessageBox.warning(
                self,
                tr("启动 ORCA 计算失败"),
                str(exc),
            )

    def _open_job_monitor(self, *, force_choose=False) -> None:
        """作业监控（4.8）：选 .inp 启动 ORCA 并监控，或选 .out 仅监控。"""
        if not self._choose_monitor_source(force_choose=force_choose):
            return
        from PySide6.QtWidgets import QFileDialog
        last = settings.get("last_dir", "")
        path, _ = QFileDialog.getOpenFileName(
            self, tr("选择作业输入 / 输出"), last,
            tr("ORCA 文件 (*.inp *.out *.log);;所有文件 (*)"))
        if not path:
            return
        self._show_job_monitor(path)

    def _show_job_monitor(self, path, *, require_start=False, overwrite=None):
        from modules.job_runner import JobRunnerWindow
        from pathlib import Path

        path = str(Path(path).resolve())
        output = str(Path(path).with_suffix(".out")) if path.lower().endswith(".inp") else path
        for window in list(self._child_windows):
            if isinstance(window, JobRunnerWindow):
                # 清理已关闭且非运行状态的旧监控窗，避免定时器停转复用与内存滞留
                if not window.isVisible() and not window._is_running():
                    self._untrack_child_window(window)
                    window.deleteLater()
                    continue
                if window.output_path == output:
                    if require_start:
                        if overwrite and not window._is_running():
                            window.close()
                            self._untrack_child_window(window)
                            continue
                        raise FileExistsError(tr("此任务已打开，请先停止活动作业。"))
                    window.show()
                    window.raise_()
                    window.activateWindow()
                    return
        if not require_start and (Path(output).is_file() or Path(output).with_suffix(".gbw").exists()):
            path = output
        if path.lower().endswith(".inp"):
            if not self._ensure_orca_dir(require_2mkl=False, reason=f"提交 ORCA 计算 {os.path.basename(path)}"):
                self.lbl_status.setText("已取消提交计算：未指定 ORCA 安装目录")
                return
        win = JobRunnerWindow(
            path,
            parent=self,
            auto_start=False,
            on_open_result=self.open_file,
            on_sync_result=self._sync_from_job_monitor,
            on_select_step=self._select_step_from_job_monitor,
        )
        def handle_wave():
            from app.wave_tasks import start
            if win.wave_result:
                request, result = win.wave_result
                if result.ok:
                    self.open_file(result.path)
                else:
                    start(self, request, error=result)
        win.wave_button.clicked.connect(handle_wave)
        if require_start:
            try:
                from core.job_files import reserve
                with reserve(path, overwrite):
                    win.start_orca(raise_error=True)
                    if overwrite and win._proc is None:
                        raise OSError(tr("同名任务正在排队或运行，请等待结束或另存文件。"))
            except OSError:
                win.close()
                win.deleteLater()
                raise
        elif path.lower().endswith(".inp"):
            win.start_orca()
        self._track_child_window(win, delete_on_close=False)
        win.show()
        win.raise_()
        self.lbl_status.setText(tr("已打开作业监控 {name}", name=os.path.basename(path)))

    def _run_generated_job(self, path, *, overwrite=None):
        self._show_job_monitor(path, require_start=True, overwrite=overwrite)
