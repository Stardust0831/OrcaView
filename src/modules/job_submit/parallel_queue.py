"""Parallel scheduler controls and queue table."""
from __future__ import annotations

import copy
import os
from pathlib import Path
from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication, QFileDialog, QMessageBox, QTableWidgetItem
from core.i18n import tr
from core.orca_scheduler import find_orca_exe, set_shared_scheduler_running
from .data import DEFAULT_BASIS, OPT_PRESET_THRESHOLDS, method_is_composite
from modules.job_submit.form_rules import TASK_KEYWORDS, _OPT_TASKS, _mono_font


class ParallelQueueMixin:
    def _enqueue_current_input_to_scheduler(self) -> None:
        if not self._validate_all_jobs():
            return
        text = self._final_text()
        suggested = self.structure.get("suggested_input", "job.inp")
        sug_p = Path(suggested)
        seq = 2
        while self._scheduler.find_active(sug_p):
            sug_p = Path(suggested).with_name(f"{Path(suggested).stem}_{seq}{Path(suggested).suffix or '.inp'}")
            seq += 1
        path, _ = QFileDialog.getSaveFileName(
            self, tr("保存输入文件并加入动态调度队列"), str(sug_p), tr("ORCA 输入 (*.inp);;所有文件 (*)")
        )
        if not path:
            return
        if not path.lower().endswith(".inp"):
            path += ".inp"
        if self._scheduler.find_active(path):
            QMessageBox.warning(
                self,
                tr("文件已在调度队列中"),
                tr("该输入文件正处于排队或运行状态，请另存为新文件名以免覆盖待运行输入。"),
            )
            return
        import file_output
        res = file_output.export_inp(Path(path), text, overwrite=True)
        if not res.ok:
            QMessageBox.warning(self, tr("写入失败"), res.message)
            return
        self._persist_job_memory(extra_paths=[path])
        self._scheduler.add_job(
            path,
            override=self.chk_sched_override.isChecked(),
            nprocs=self.spin_sched_job_cores.value(),
            maxcore_mb=self.spin_sched_job_mem.value(),
        )
        self._refresh_parallel_queue_table()

    def _add_files_to_scheduler(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(
            self, tr("选择要加入动态调度队列的输入文件"), "", tr("ORCA 输入 (*.inp);;所有文件 (*)")
        )
        for p in paths:
            self._scheduler.add_job(
                p,
                override=self.chk_sched_override.isChecked(),
                nprocs=self.spin_sched_job_cores.value(),
                maxcore_mb=self.spin_sched_job_mem.value(),
            )
        self._refresh_parallel_queue_table()

    def _toggle_parallel_scheduler(self) -> None:
        from core import settings as _settings
        if not self._scheduler.is_running:
            if not find_orca_exe():
                exe, _ = QFileDialog.getOpenFileName(
                    self, tr("指定 ORCA 可执行文件"), "", "ORCA (orca.exe orca);;All Files (*)"
                )
                if not exe:
                    return
                _settings.set("orca_exe", exe)
            set_shared_scheduler_running(True)
        else:
            set_shared_scheduler_running(False)
        self._refresh_parallel_queue_table()

    def _move_sched_row(self, delta: int) -> None:
        row = self.sched_table.currentRow()
        if row < 0:
            return
        new_row = self._scheduler.move_job(row, delta)
        self._refresh_parallel_queue_table()
        if 0 <= new_row < self.sched_table.rowCount():
            self.sched_table.selectRow(new_row)

    def _cancel_sched_row(self) -> None:
        row = self.sched_table.currentRow()
        if row < 0:
            return
        if os.environ.get("QT_QPA_PLATFORM") != "offscreen":
            ans = QMessageBox.question(
                self, tr("终止作业"), tr("确定终止所选作业吗？正在运行的进程将被停止。"),
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.Cancel,
                QMessageBox.StandardButton.Cancel,
            )
            if ans != QMessageBox.StandardButton.Yes:
                return
        self._scheduler.cancel_job(row)
        self._refresh_parallel_queue_table()

    def _remove_sched_row(self) -> None:
        row = self.sched_table.currentRow()
        if row < 0:
            return
        self._scheduler.remove_job(row)
        self._refresh_parallel_queue_table()

    def _refresh_parallel_queue_table(self) -> None:
        if not hasattr(self, "sched_table"):
            return
        self.btn_sched_toggle.setText(
            tr("暂停动态调度") if self._scheduler.is_running else tr("启动动态调度")
        )
        used_c, used_m = self._scheduler.used_resources()
        self.lbl_sched_usage.setText(
            tr("占用：{uc}/{mc} 核 · {um}/{mm} MB").format(
                uc=used_c, mc=self._scheduler.max_cores,
                um=used_m, mm=self._scheduler.max_memory_mb,
            )
        )
        self.sched_table.setRowCount(len(self._scheduler.jobs))
        for i, job in enumerate(self._scheduler.jobs):
            vals = (
                job.inp_path.name,
                f"{job.nprocs}",
                f"{job.maxcore_mb} MB",
                f"{job.total_mem_mb} MB",
                self._scheduler.status_text(job),
            )
            for c, txt in enumerate(vals):
                it = QTableWidgetItem(txt)
                it.setTextAlignment(
                    Qt.AlignmentFlag.AlignCenter if c > 0
                    else (Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter)
                )
                self.sched_table.setItem(i, c, it)

    # ------------------------------------------------------------ 使用帮助（第 6 标签页）
