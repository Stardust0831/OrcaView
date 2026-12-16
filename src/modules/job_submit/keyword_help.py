"""Search, explain and insert ORCA keywords."""
from __future__ import annotations

from core.i18n import option_text, tr
from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication, QTableWidgetItem, QMessageBox
from .orca_keywords_help import CATEGORY_LABEL_BY_KEY, OrcaKeywordEntry, filter_orca_keywords
from .form_rules import _mono_font


class KeywordHelpMixin:
    def _refresh_help_table(self) -> None:
        query = self.kw_search_edit.text() if hasattr(self, "kw_search_edit") else ""
        cat = str(self.kw_cat_combo.currentData() or "all") if hasattr(self, "kw_cat_combo") else "all"
        entries = filter_orca_keywords(query, cat)
        self._filtered_help_entries = entries
        self.lbl_kw_count.setText(tr("共 {n} 条").format(n=len(entries)))
        self.kw_table.blockSignals(True)
        self.kw_table.setRowCount(len(entries))
        for r, entry in enumerate(entries):
            it_kw = QTableWidgetItem(entry.keyword)
            it_kw.setFont(_mono_font(8.8))
            it_cat = QTableWidgetItem(option_text(CATEGORY_LABEL_BY_KEY.get(entry.category, entry.category)))
            it_sum = QTableWidgetItem(entry.summary)
            self.kw_table.setItem(r, 0, it_kw)
            self.kw_table.setItem(r, 1, it_cat)
            self.kw_table.setItem(r, 2, it_sum)
        self.kw_table.blockSignals(False)
        if entries:
            self.kw_table.selectRow(0)
            self._on_help_row_selected(0)
        else:
            self._on_help_row_selected(-1)

    def _selected_help_entry(self) -> OrcaKeywordEntry | None:
        row = self.kw_table.currentRow()
        if 0 <= row < len(self._filtered_help_entries):
            return self._filtered_help_entries[row]
        return None

    def _on_help_row_selected(self, row: int) -> None:
        if not (0 <= row < len(self._filtered_help_entries)):
            self.lbl_kw_title.setText(tr("未找到匹配的关键词"))
            self.lbl_kw_badge.setText("")
            self.lbl_kw_detail.setText(tr("请尝试更换搜索词或切换至「全部分类」。"))
            self.lbl_kw_syntax.setText("")
            self.btn_kw_insert.setEnabled(False)
            self.btn_kw_copy.setEnabled(False)
            return
        entry = self._filtered_help_entries[row]
        self.lbl_kw_title.setText(entry.keyword)
        self.lbl_kw_badge.setText(
            tr("行内关键词") if entry.placement == "bang" else tr("输入块指令")
        )
        self.lbl_kw_detail.setText(entry.detail)
        syntax_preview = f"! ... {entry.insert_text}" if entry.placement == "bang" else entry.insert_text
        self.lbl_kw_syntax.setText(syntax_preview)
        self.btn_kw_insert.setEnabled(True)
        self.btn_kw_copy.setEnabled(True)

    def _copy_selected_help_keyword(self) -> None:
        entry = self._selected_help_entry()
        if entry is None:
            return
        cb = QApplication.clipboard()
        if cb is not None:
            cb.setText(entry.insert_text)
            self._sync_badge.setText(tr("已复制关键词"))

    def _insert_selected_help_keyword(self) -> None:
        entry = self._selected_help_entry()
        if entry is None:
            return
        if entry.placement == "bang":
            toks = self.extra_kw_edit.text().split()
            if entry.insert_text not in toks:
                toks.append(entry.insert_text)
                self.extra_kw_edit.setText(" ".join(toks))
        else:
            if not self.chk_adv_res.isChecked():
                self.chk_adv_res.setChecked(True)
            cur_blk = self.extra_blocks_edit.toPlainText().strip()
            if entry.insert_text not in cur_blk:
                joined = f"{cur_blk}\n\n{entry.insert_text}".strip() if cur_blk else entry.insert_text
                self.extra_blocks_edit.setPlainText(joined)
        self._refresh_summary()
        self._sync_badge.setText(tr("已插入关键词"))
