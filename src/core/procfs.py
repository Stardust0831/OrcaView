# -*- coding: utf-8 -*-
"""core.procfs —— Linux `/proc` 只读采样工具（零第三方依赖，零业务依赖）。

存在理由：主线在 Windows 上通过 Win32 API（GetProcessTimes / GetProcessMemoryInfo /
GetProcessIoCounters / GlobalMemoryStatusEx）采集主机与 ORCA 进程树遥测；Linux 侧
若缺同等数据源，「作业监控」「进程管理」的 CPU / 内存 / 磁盘曲线会整片为空。
本模块把 `/proc` 解析收敛到一处，供 job_runner 与 process_manager 各自引用
（二者按架构约定互不 import，只能共用 core）。

Windows 或 `/proc` 不可用时，各函数返回 None / 空集合，调用方据此走原有 Win32 分支。
"""
from __future__ import annotations

import os
from pathlib import Path

_PROC = Path("/proc")

CLK_TCK = float(os.sysconf("SC_CLK_TCK")) if hasattr(os, "sysconf") else 100.0
PAGE_SIZE = int(os.sysconf("SC_PAGE_SIZE")) if hasattr(os, "sysconf") else 4096


def available() -> bool:
    """当前环境是否具备可用的 `/proc`（Linux）。"""
    return os.name == "posix" and (_PROC / "stat").is_file()


def list_pids() -> list[int]:
    if not available():
        return []
    out: list[int] = []
    try:
        for entry in _PROC.iterdir():
            if entry.name.isdigit():
                out.append(int(entry.name))
    except OSError:
        return []
    return out


def pid_stat(pid: int) -> dict | None:
    """读取 `/proc/<pid>/stat`。

    返回 ``{comm, ppid, utime, stime, starttime, rss_bytes}``；进程不存在或不可读返回 None。
    ``comm`` 可能含空格与括号，故先定位最后一个 ')' 再切分，避免朴素 split 错位。
    """
    path = _PROC / str(int(pid)) / "stat"
    try:
        data = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None
    close = data.rfind(")")
    if close < 0:
        return None
    opening = data.find("(")
    comm = data[opening + 1:close]
    rest = data[close + 2:].split()
    try:
        return {
            "comm": comm,
            "ppid": int(rest[1]),          # field 4
            "threads": int(rest[17]),      # field 20（线程数）
            "utime": int(rest[11]),        # field 14（用户态 jiffies）
            "stime": int(rest[12]),        # field 15（内核态 jiffies）
            "starttime": int(rest[19]),    # field 22（进程启动时的系统 jiffies，兼作防 PID 复用键）
            "rss_bytes": int(rest[21]) * PAGE_SIZE,  # field 24（RSS 页数）
        }
    except (IndexError, ValueError):
        return None


def pid_io(pid: int) -> tuple[int, int]:
    """读取 `/proc/<pid>/io` 的 (read_bytes, write_bytes)；无权限时返回 (0, 0)。"""
    try:
        txt = (_PROC / str(int(pid)) / "io").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return 0, 0
    read_b = write_b = 0
    for line in txt.splitlines():
        if line.startswith("read_bytes:"):
            read_b = int(line.split(":", 1)[1].strip() or 0)
        elif line.startswith("write_bytes:"):
            write_b = int(line.split(":", 1)[1].strip() or 0)
    return read_b, write_b


def pid_cmdline(pid: int) -> str:
    """读取 `/proc/<pid>/cmdline`（NUL 分隔 → 空格分隔）。"""
    try:
        raw = (_PROC / str(int(pid)) / "cmdline").read_bytes()
    except OSError:
        return ""
    return raw.replace(b"\x00", b" ").decode("utf-8", errors="replace").strip()


def cpu_times() -> tuple[int, int] | None:
    """整机 CPU 累计 (busy_jiffies, total_jiffies)，用于两次采样求差值利用率。"""
    try:
        line = (_PROC / "stat").read_text(encoding="utf-8", errors="replace").splitlines()[0]
    except (OSError, IndexError):
        return None
    try:
        vals = [int(x) for x in line.split()[1:]]
    except ValueError:
        return None
    if len(vals) < 4:
        return None
    idle = vals[3] + (vals[4] if len(vals) > 4 else 0)   # idle + iowait
    total = sum(vals)
    return total - idle, total


def meminfo() -> dict | None:
    """整机内存（单位 kB）：``{total_kb, available_kb}``。"""
    try:
        txt = (_PROC / "meminfo").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None
    values: dict[str, int] = {}
    for line in txt.splitlines():
        if ":" not in line:
            continue
        key, rest = line.split(":", 1)
        parts = rest.split()
        if parts:
            try:
                values[key.strip()] = int(parts[0])
            except ValueError:
                continue
    total = values.get("MemTotal", 0)
    avail = values.get("MemAvailable", values.get("MemFree", 0))
    if total <= 0:
        return None
    return {"total_kb": total, "available_kb": avail}
