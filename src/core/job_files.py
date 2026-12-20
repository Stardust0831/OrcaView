"""A one-use approval covers only unchanged output files for this exact input."""

from contextlib import contextmanager
from pathlib import Path
import tempfile
from .i18n import tr


def snapshot(path):
    target = Path(path).absolute()
    result = {}
    for ext in (".out", ".gbw"):
        f = target.with_suffix(ext)
        if f.exists():
            if f.is_symlink() or not f.is_file():
                raise FileExistsError(str(f))
            st = f.stat()
            result[f] = (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns)
    return result


@contextmanager
def reserve(path, approval=None):
    """Archive only after confirmation. Restore on failure before a process starts."""
    path = Path(path).absolute()
    moved = []
    if approval and snapshot(path) != approval:
        raise FileExistsError(tr("确认后同名文件已变化，请重新核对。"))
    try:
        if approval:
            history = path.parent / ".OrcaView-history"
            if history.is_symlink():
                raise FileExistsError(str(history))
            history.mkdir(exist_ok=True)
            archive = Path(tempfile.mkdtemp(prefix="run-", dir=history))
            for src in approval:
                backup = archive / src.name
                src.rename(backup)
                moved.append((src, backup))
        yield
    except Exception:
        for original, saved in reversed(moved):
            if not original.exists():
                saved.rename(original)
        raise
