"""Offline image export, including cooperative cancellation at tile boundaries."""

from __future__ import annotations

from concurrent.futures import CancelledError
import time

from PySide6.QtCore import Qt, QTimer
from PySide6.QtWidgets import QDialog, QLabel, QProgressBar, QPushButton, QVBoxLayout, QMessageBox
from shiboken6 import isValid
from core.cancellation import CancellationToken, cancellation_scope, checkpoint
from core.i18n import tr
from core.tasks import run_in_background
from vendor.orcaview.publication import capture, render, legend_image
from file_output import export_image


def start(host, canvas, doc, path, options, fmt, transparent):
    w, h = options["width"], options["height"]
    try:
        scene = capture(canvas, w, h, "white" if options.get("white") else None)
    except Exception as e:
        QMessageBox.warning(host, tr("导出失败"), str(e))
        return
    dialog = QDialog(host, Qt.Tool)
    title = tr("出版级光追")
    dialog.setWindowTitle(title)
    layout = QVBoxLayout(dialog)
    bar = QProgressBar()
    bar.setRange(0, 100)
    stage = QLabel()
    dialog.setMinimumWidth(320)
    cancel = QPushButton(tr("取消"))
    layout.addWidget(stage)
    layout.addWidget(bar)
    layout.addWidget(cancel)
    token = CancellationToken()
    dialog.rejected.connect(token.cancel)
    host.destroyed.connect(token.cancel)
    cancel.clicked.connect(dialog.reject)
    owner = (doc or {}).get("_load_token")
    generation = (doc or {}).get("_load_gen")
    status = [1]
    started = time.monotonic()
    timer = QTimer(dialog)

    def refresh():
        if not isValid(host) or not isValid(dialog):
            token.cancel()
            return
        if doc is not None and (
            not any(d is doc for d in host._docs)
            or doc.get("_load_token") is not owner
            or doc.get("_load_gen") != generation
        ):
            token.cancel()
        if token.cancelled():
            dialog.hide()
            return
        elapsed = int(time.monotonic() - started)
        stage.setText(f"{title}  ·  {w} × {h}  ·  {elapsed // 60:02d}:{elapsed % 60:02d}")
        bar.setValue(status[0])
        dialog.show()

    timer.timeout.connect(refresh)
    timer.start(200)

    def work():
        with cancellation_scope(token.cancelled):
            image, stats = render(
                scene,
                w,
                h,
                options["samples"],
                transparent,
                lambda pct: status.__setitem__(0, max(status[0], pct)),
            )
            image = legend_image(image, scene.legend, options["legend"], options["legend_size"])
            checkpoint()
            status[0] = 98
            saved = export_image(path, image, fmt=fmt, overwrite=True, dpi=300)
            saved.require_success()
            return stats

    def done(result, error):
        if isValid(dialog):
            timer.stop()
            dialog.hide()
            dialog.deleteLater()
        if not isValid(host) or token.cancelled() or isinstance(error, CancelledError):
            return
        if error or not result:
            QMessageBox.warning(host, tr("导出失败"), str(error or tr("写入失败")))
        else:
            host.lbl_status.setText(f"{title} · {w} × {h} · {result['seconds']:.1f} s · {path}")

    run_in_background(work, on_done=done)
