"""Keep the saved input, queue, and run-now paths on the same confirmation policy."""

from pathlib import Path
from PySide6.QtWidgets import QApplication, QMessageBox
from core.job_files import snapshot
from core.i18n import tr


def confirm(parent, path, *, run, save=True):
    path = Path(path).absolute()
    scheduler = getattr(parent, "_scheduler", None)
    windows = QApplication.topLevelWidgets()
    if (scheduler and scheduler.find_active(path)) or any(
        str(getattr(win, "output_path", "")).casefold() == str(path.with_suffix(".out")).casefold()
        and getattr(win, "_is_running", lambda: False)()
        for win in windows
    ):
        QMessageBox.warning(
            parent, tr("作业文件已存在"), tr("同名任务正在排队或运行，请等待结束或另存文件。")
        )
        return None
    try:
        results = snapshot(path) if run else {}
    except OSError as exc:
        QMessageBox.warning(parent, tr("作业文件已存在"), str(exc))
        return None
    existing = ([path] if save and path.exists() else []) + list(results)
    if not existing:
        return results
    box = QMessageBox(
        QMessageBox.Warning, tr("作业文件已存在"), tr("以下文件已存在，是否覆盖？"), parent=parent
    )
    from PySide6.QtCore import Qt

    box.setTextFormat(Qt.PlainText)
    box.setInformativeText("\n".join(str(f) for f in existing))
    if results:
        box.setText(box.text() + "\n" + tr("启动前将旧结果备份至 .OrcaView-history。"))
    yes = box.addButton(tr("确认覆盖"), QMessageBox.AcceptRole)
    cancel = box.addButton(tr("取消"), QMessageBox.RejectRole)
    box.setDefaultButton(cancel)
    box.setEscapeButton(cancel)
    box.exec()
    return results if box.clickedButton() == yes else None
