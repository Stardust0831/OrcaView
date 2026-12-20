"""Job previews, input validation and serial selection."""
from __future__ import annotations

from core import ui_tokens as T
from core.i18n import tr
from .builder import build_multi_job_summary, format_input_layout
from modules.job_submit.form_rules import TASK_KEYWORDS


class JobPreviewMixin:
    def _on_summary_text_changed(self, *_a) -> None:
        if self._updating_summary:
            return
        self._user_modified_any = True
        self._memory_cleared_by_reset = False
        self._echo_conflict = False
        self._echo_baseline = None
        self._summary_user_edited = True
        self._sync_badge.setText(tr("已手动编辑"))
        self._sync_badge.setStyleSheet(
            f"background: {T.WARNING_SOFT}; color: {T.ORANGE_ACCENT}; border-radius: 9px; padding: 1px 7px;"
        )
        self._btn_resync.setEnabled(True)

    def _on_compact_changed(self, checked: bool) -> None:
        if not self._summary_user_edited:
            self._refresh_summary()
            return
        # A style switch must not resync over hand edits or a restored input.
        self._user_modified_any = True
        text = self.summary_edit.toPlainText()
        formatted = format_input_layout(text, compact=checked)
        if text != formatted:
            baseline = self._echo_baseline
            conflict = getattr(self, "_echo_conflict", False)
            cursor = self.summary_edit.textCursor()
            cursor.select(cursor.SelectionType.Document)
            cursor.insertText(formatted)
            self.summary_edit.moveCursor(cursor.MoveOperation.Start)
            self._echo_conflict = conflict
            if baseline is not None:
                self._echo_baseline = baseline
                self._sync_badge.setText(tr("还原原文"))

    def _force_refresh(self) -> None:
        self._echo_conflict = False
        self._echo_baseline = None
        self._verbatim_input = False
        self._geom_card.show()
        self._sync_badge.setToolTip("")
        self._active_raw_template = None
        self._summary_user_edited = False
        self._sync_badge.setText(tr("实时同步"))
        self._sync_badge.setStyleSheet(
            f"background: {T.SUCCESS_SOFT}; color: {T.SUCCESS}; border-radius: 9px; padding: 1px 7px;"
        )
        self._btn_resync.setEnabled(False)
        self._refresh_summary()

    def _refresh_summary(self, *_a) -> None:
        if self._syncing_controls:
            return
        self.method_options.refresh()
        self._sync_keyword_options()
        self._update_aux_label()
        self._user_modified_any = True
        self._memory_cleared_by_reset = False
        settings = self._sync_active_job()
        self._update_geom_preview(settings)
        if self._summary_user_edited:
            baseline = getattr(self, "_echo_baseline", None)
            if baseline is not None and settings != baseline:
                from .builder import patch_restored
                try:
                    patched = patch_restored(self.summary_edit.toPlainText(), self._active_job_idx,
                                             dict(baseline,_full_geometry=self._verbatim_input), settings, self.n_atoms)
                except (ValueError, IndexError, KeyError, TypeError):
                    self._echo_conflict = True
                    self._sync_badge.setText(tr("请核对原文"))
                    self._sync_badge.setToolTip(tr("无法无损同步。请手动编辑原文，或重新同步以按表单生成。"))
                    return
                self._updating_summary = True
                self.summary_edit.setPlainText(patched)
                self._updating_summary = False
                self._echo_baseline = settings
                if not getattr(self, "_echo_conflict", False):
                    self._sync_badge.setText(tr("已同步"))
            return
        self._updating_summary = True
        self.summary_edit.setPlainText(build_multi_job_summary(
            self._jobs, self.n_atoms, compact=self.chk_compact.isChecked()))
        self._updating_summary = False

    # ------------------------------------------------------------ 多任务串联（$new_job）

    def _job_display_label(self, idx: int, cfg: dict) -> str:
        task_key = cfg.get("task") or "sp"
        task_kw = TASK_KEYWORDS.get(task_key) or (task_key.upper() if task_key else "SP")
        method = (cfg.get("method") or "B3LYP").strip()
        basis = (cfg.get("basis") or "").strip()
        lvl = f"{method}/{basis}" if basis else method
        return tr("任务 {idx} · {task} ({lvl})").format(idx=idx + 1, task=task_kw, lvl=lvl)

    def _sync_active_job(self) -> dict:
        settings = self.collect_settings()
        if not self._jobs:
            self._jobs = [settings]
            self._active_job_idx = 0
        else:
            idx = max(0, min(self._active_job_idx, len(self._jobs) - 1))
            self._active_job_idx = idx
            self._jobs[idx] = settings
        if self.job_selector.count() == len(self._jobs):
            lbl = self._job_display_label(self._active_job_idx, settings)
            self.job_selector.setItemText(self._active_job_idx, lbl)
            if self.serial_step_list.count() == len(self._jobs):
                it = self.serial_step_list.item(self._active_job_idx)
                if it is not None:
                    it.setText(lbl)
        return settings

    def _rebuild_job_selector(self) -> None:
        self.job_selector.blockSignals(True)
        self.serial_step_list.blockSignals(True)
        self.job_selector.clear()
        self.serial_step_list.clear()
        for i, cfg in enumerate(self._jobs):
            lbl = self._job_display_label(i, cfg)
            self.job_selector.addItem(lbl, i)
            self.serial_step_list.addItem(lbl)
        if self._jobs:
            self._active_job_idx = max(0, min(self._active_job_idx, len(self._jobs) - 1))
            self.job_selector.setCurrentIndex(self._active_job_idx)
            self.serial_step_list.setCurrentRow(self._active_job_idx)
        self.serial_step_list.blockSignals(False)
        self.job_selector.blockSignals(False)

    def _on_serial_list_clicked(self, row: int) -> None:
        if 0 <= row < self.job_selector.count() and row != self.job_selector.currentIndex():
            self.job_selector.setCurrentIndex(row)
