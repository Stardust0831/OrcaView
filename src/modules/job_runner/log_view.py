"""Bounded log rendering and history search."""
from __future__ import annotations

from PySide6.QtGui import QTextCursor
from core.tasks import run_in_background

import re

_KEY_LOG_RE = re.compile(
    r"GEOMETRY OPTIMIZATION CYCLE|FINAL SINGLE POINT ENERGY|SCF CONVERGED|"
    r"SCF NOT CONVERGED|Geometry convergence|Energy change|RMS gradient|"
    r"MAX gradient|RMS step|MAX step|HURRAY|OPTIMIZATION HAS CONVERGED|"
    r"VIBRATIONAL FREQUENCIES|STATE\s+\d+:|ORCA TERMINATED|"
    r"TOTAL RUN TIME|Maximum memory|FATAL ERROR|error termination|"
    r"RELAXED SURFACE SCAN|NEB",
    re.I,
)

_ALERT_LOG_RE = re.compile(
    r"WARNING|FATAL ERROR|error termination|SCF NOT CONVERGED|ABORTING|"
    r"did not converge|Error calling|Memory allocation",
    re.I,
)


class LogViewMixin:
    def _refresh_log(self, *, force: bool = False) -> None:
        if force:
            self._log_request += 1
        if self._reading is self._monitor:
            self._log_last_len = -1
            return
        delta_text, cur_len, was_reset = self._monitor.consume_log_delta()
        if was_reset:
            self._log_request += 1
        if not force and not was_reset and cur_len == self._log_last_len:
            return
        self._log_last_len = cur_len

        query = self._log_search.text().strip().lower() if hasattr(self, "_log_search") else ""
        sb = self._log_view.verticalScrollBar()
        old_val = sb.value()
        at_bottom = old_val >= sb.maximum() - 4

        # 无筛选且未重置时：配合 setMaximumBlockCount(4000) 始终走 O(ΔN) 增量游标追加（彻底移除 4500 行上限）
        can_append = (
            not force
            and not was_reset
            and self._log_mode == "all"
            and not query
            and self._log_rendered_mode == "all"
            and not self._log_rendered_query
            and self._log_appended_chars > 0
            and len(delta_text) > 0
        )
        if can_append:
            if len(delta_text) > 200_000:
                tail_lines = delta_text[-280_000:].splitlines()[-4000:]
                self._log_view.setPlainText("\n".join(tail_lines))
            else:
                cur = QTextCursor(self._log_view.document())
                cur.movePosition(QTextCursor.MoveOperation.End)
                cur.insertText(delta_text)
            self._log_appended_chars = cur_len
            if self._chk_autoscroll.isChecked() and at_bottom:
                self._scroll_log_bottom()
            else:
                sb.setValue(min(old_val, sb.maximum()))
            return

        if (query or self._log_mode != "all") and cur_len > 512_000:
            self._search_history(query)
            return
        full_text = self._monitor.tail_text
        if self._log_mode == "all" and not query:
            tail_src = full_text[-512_000:] if len(full_text) > 512_000 else full_text
            lines = tail_src.splitlines()
            if len(full_text) > 512_000 and len(lines) > 1:
                lines = lines[1:]
            if len(lines) > 4000:
                shown = "\n".join(lines[-4000:])
            else:
                shown = tail_src if len(full_text) <= 512_000 else "\n".join(lines)
        else:
            out_lines: list[str] = []
            for ln in full_text.splitlines():
                if self._log_mode == "key" and not _KEY_LOG_RE.search(ln):
                    continue
                if self._log_mode == "alert" and not _ALERT_LOG_RE.search(ln):
                    continue
                if query and query not in ln.lower():
                    continue
                out_lines.append(ln)
            if len(out_lines) > 4000:
                out_lines = out_lines[-4000:]
            shown = "\n".join(out_lines)

        self._log_view.setPlainText(shown)
        self._log_rendered_mode = self._log_mode
        self._log_rendered_query = query
        self._log_appended_chars = len(full_text) if (self._log_mode == "all" and not query) else 0
        if self._chk_autoscroll.isChecked() and (at_bottom or force):
            self._scroll_log_bottom()
        else:
            sb.setValue(min(old_val, sb.maximum()))

    def _search_history(self, query):
        """Stream the original file on demand, never queue a scan per keystroke."""
        from collections import deque
        if self._search_active:
            self._search_again = True
            return
        self._search_again = False
        self._search_active = True
        monitor, token = self._monitor, self._log_request
        encoding = monitor._encoding or "utf-8"
        end = monitor.offset
        pattern = {"key": _KEY_LOG_RE, "alert": _ALERT_LOG_RE}.get(self._log_mode)

        def scan():
            matches = deque(maxlen=4000)
            with open(monitor.path, encoding=encoding, errors="replace") as stream:
                while stream.tell() < end:
                    line = stream.readline()
                    if not line or token != self._log_request or self._closed:
                        break
                    if pattern and not pattern.search(line):
                        continue
                    if not query or query in line.lower():
                        matches.append(line.rstrip())
            return "\n".join(matches)

        def ready(shown, err):
            self._search_active = False
            from shiboken6 import isValid
            if self._closed or not isValid(self):
                return
            if token != self._log_request:
                self._refresh_log(force=True)
            elif err is None:
                self._log_appended_chars = 0
                self._log_view.setPlainText(shown)
                if self._chk_autoscroll.isChecked():
                    self._scroll_log_bottom()

                if self._search_again:
                    self._refresh_log(force=True)

        run_in_background(scan, on_done=ready)
