# -*- coding: utf-8 -*-
"""optviewer —— 几何优化收敛可视化模块（移植自独立工具 optviewer）。

对 UI 壳暴露的唯一入口：parse(path) -> dict（中间 JSON 合同）。
render(path, output) 额外把六分图写成 PNG，并返回含 image 路径的合同。

- 输入：ORCA（多版本）或 Gaussian 09/16 的 .out/.log
- 输出：JSON 合同（schema_version=1）+ 六分图 PNG
- 依赖：交互曲线纯 Qt 绘制；只有 render() 六分图 PNG 需要可选的 matplotlib
"""
from __future__ import annotations

from pathlib import Path

from .parse import Result, Step, parse_output

__version__ = "1.0.0"

__all__ = ["parse", "render", "Result", "Step", "plot_result", "save",
           "OptViewerWindow"]


def _plot_module():
    """动态加载 matplotlib 六分图模块（importlib 让打包器不要把它拖进 exe）。"""
    from importlib import import_module
    return import_module(f"{__name__}.plot")


def __getattr__(name: str):
    """懒加载：GUI 窗口和 matplotlib 六分图都不在 import 时加载。

    这样"看曲线"不依赖 matplotlib；只有显式调用 render/plot_result/save
    时才会拉起它（任务书 3.10：按需 import，不整包拖进来）。
    """
    if name == "OptViewerWindow":
        from .ui import OptViewerWindow
        return OptViewerWindow
    if name in ("plot_result", "save"):
        return getattr(_plot_module(), name)
    raise AttributeError(f"module {__name__!r} has no attribute {name!r}")


def _result(path: str | Path) -> Result:
    from core.textio import JOB_MARKER_RE, detect_encoding, read_text
    from core.optimization import orca_curve_text
    import mmap
    p = Path(path)
    if p.stat().st_size > 1024 * 1024:
        with p.open("rb") as fh, mmap.mmap(fh.fileno(), 0, access=mmap.ACCESS_READ) as mm:
            enc, search, _ = detect_encoding(mm[:4096])
            head = mm[:65536].decode(enc, errors="replace")
            if "Program Version" in head or "O   R   C   A" in head:
                selected = orca_curve_text(mm, search, split_jobs=True)
                return parse_output(selected, str(path), orca=True)
    text, _ = read_text(p)
    starts = [m.start() for m in JOB_MARKER_RE.finditer(text) if int(m[1]) > 1]
    if starts:
        text = text[starts[-1]:]
    return parse_output(text, str(path))


def parse(path: str | Path) -> dict:
    return _result(path).to_dict()


def render(path: str | Path, output: str | Path | None = None,
           dpi: float = 180, title: str | None = None) -> dict:
    """解析并绘制收敛六分图；返回合同（含 image 路径）。"""
    src = Path(path)
    result = _result(src)
    out = Path(output) if output else src.with_suffix(".png")
    image = _plot_module().save(result, out, title=title, dpi=dpi)
    data = result.to_dict()
    data["image"] = image
    return data
