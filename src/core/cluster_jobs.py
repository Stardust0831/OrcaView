"""Normalize account-scoped scheduler records without evaluating their contents."""
from __future__ import annotations

from dataclasses import dataclass, replace
import fnmatch
import json
import posixpath
import re
import uuid

from core.cluster import JOB_ID, execute
from core.i18n import tr
from core.ssh_monitor import SSHError

FAILURES = {"FAILED", "CANCELLED", "TIMEOUT", "OUT_OF_MEMORY", "NODE_FAIL", "PREEMPTED"}
FINISHED = FAILURES | {"COMPLETED"}
_STATES = {
    "PENDING": "PD Q W PEND WAIT QUEUED PENDING CONFIGURING REQUEUED RESV_DEL_HOLD",
    "RUNNING": "R RUN RUNNING B BEG",
    "FINISHING": "CG COMPLETING E EXITING STAGE_OUT",
    "SUSPENDED": "S T H HELD STOPPED SUSPENDED PSUSP USUSP SSUSP",
    "COMPLETED": "CD COMPLETED DONE SUCCESS",
    "CANCELLED": "CA CANCELLED CANCELED KILLED DELETED",
    "TIMEOUT": "TO TIMEOUT DEADLINE WALLTIME",
    "OUT_OF_MEMORY": "OOM OUT_OF_MEMORY",
    "NODE_FAIL": "NF NODE_FAIL BOOT_FAIL",
    "PREEMPTED": "PR PREEMPTED",
    "FAILED": "F FAILED EXIT ERROR SPECIAL_EXIT REVOKED",
}
_STATES = {alias: key for key, aliases in _STATES.items() for alias in aliases.split()}


def status_text(status):
    return {"SUBMITTED": tr("已提交"), "PENDING": tr("排队中"), "RUNNING": tr("运行中"),
            "FINISHING": tr("正在收尾"), "SUSPENDED": tr("已挂起"), "COMPLETED": tr("调度已结束"),
            "CANCELLED": tr("已取消"), "TIMEOUT": tr("超出时限"), "OUT_OF_MEMORY": tr("内存不足"),
            "NODE_FAIL": tr("节点故障"), "PREEMPTED": tr("被抢占"), "FAILED": tr("异常结束"),
            "UNKNOWN": tr("状态未知")}.get(status, tr("状态未知"))


@dataclass(frozen=True, repr=False)
class Job:
    id: str
    state: str
    name: str
    directory: str = ""
    output: str = ""
    code: str = ""
    reason: str = ""
    match: str = "known"
    historical: bool = False

    @property
    def description(self):
        return " · ".join(x for x in (status_text(self.state),
                         tr("退出码 {code}", code=self.code) if self.code else "", self.reason) if x)


def _state(kind, raw, code):
    key = raw.upper().split("+")[0].split(" ")[0]
    if kind == "PBS" and key in {"F", "C", "X"}:
        if key == "X":
            return "CANCELLED"
        if not code:
            return "UNKNOWN"
        key = "COMPLETED"
    state = _STATES.get(key, "UNKNOWN")
    if state == "COMPLETED" and code and not re.fullmatch("0(:0)?", code):
        return "FAILED"
    return state


def _rows(kind, raw, historical, warnings):
    if not raw.strip():
        return
    if kind == "PBS":
        for jid, d in json.loads(raw)["Jobs"].items():
            env = d.get("Variable_List", {})
            cwd = env.get("PBS_O_WORKDIR", "") if isinstance(env, dict) else ""
            output = d.get("Output_Path", "").split(":", 1)[-1]
            yield (jid, d["job_state"], d.get("Job_Name", ""), cwd, d.get("Submit_arguments", ""),
                   str(d.get("Exit_status", "")), output, d.get("comment", ""))
        return
    for line in raw.splitlines():
        if not line.strip():
            continue
        parts = [s.strip() for s in line.split("|")]
        if kind == "LSF" and line.startswith(("No unfinished job", "No job found")):
            continue
        expected = {"Slurm": {5 if historical else 6}, "LSF": {7, 8}}.get(kind, range(3, 9))
        if len(parts) not in expected:
            warnings.append(tr("部分队列记录的列数不符，已跳过。"))
            continue
        if kind == "Slurm":
            if historical:
                jid, state, name, cwd, code = parts
                yield jid, state, name, cwd, "", code, "", ""
            else:
                jid, state, name, cwd, cmd, reason = parts
                yield jid, state, name, cwd, cmd, "", "", reason
        elif kind == "LSF":
            jid, state, name, cwd, cmd, code, output = parts[:7]
            reason = parts[7] if len(parts) == 8 and parts[7] != "-" else ""
            if state == "EXIT":
                for tag, result in (("TERM_RUNLIMIT", "TIMEOUT"), ("TERM_MEMLIMIT", "OUT_OF_MEMORY"),
                                    ("TERM_OWNER", "CANCELLED"), ("TERM_PREEMPT", "PREEMPTED")):
                    if tag in reason:
                        state = result
                        break
            yield jid, state, name, cwd, cmd, code, output, reason
        else:
            yield tuple(parts + [""] * (8 - len(parts)))


# Version suffixes are common in module names and batch script names.
_ORCA = re.compile(r"(?<![a-z0-9])orca(?:[0-9]+(?:\.[0-9]+)*)?(?![a-z0-9])", re.I)
_ORCA_CMD = re.compile(r"""(?:^|[\s/'"])orca(?:[0-9]+(?:\.[0-9]+)*)?(?:\.exe|\.sh|\.slurm|\.sbatch)?(?=$|[\s'"])""", re.I)


def _match(cluster, name, cwd, cmd):
    if name.startswith("ov_orca_"):
        return "submitted"
    if _ORCA.search(name):
        return "name"
    if _ORCA_CMD.search(cmd):
        return "command"
    if cluster.pattern and fnmatch.fnmatchcase(name.lower(), cluster.pattern.lower()):
        return "pattern"
    if _ORCA.search(cwd):
        return "directory"
    return ""


def queue_summary(records):
    total = len(records)
    past = sum(j.historical for j in records.values())
    matched = sum(bool(j.match) for j in records.values())
    return tr("队列 {live} · 仅历史 {past} · 识别为 ORCA {matched}/{total}",
              live=total - past, past=past, matched=matched, total=total)


def parse_jobs(cluster, raw, *, historical=False, known=(), warnings=None, include_all=False):
    jobs = {}
    warnings = [] if warnings is None else warnings
    before = len(warnings)
    any_rows = False
    try:
        for jid, state, name, cwd, cmd, code, path, reason in _rows(cluster.kind, raw, historical, warnings):
            if not JOB_ID.fullmatch(jid) or len(jid) > 128:
                warnings.append(tr("部分记录的作业号无效，已跳过。"))
                continue
            any_rows = True
            match = _match(cluster, name, cwd, cmd)
            if not match and jid in known:
                match = "known"
            if not match and not include_all:
                continue
            if code in {"-", "N/A"}:
                code = ""
            if name.startswith("ov_orca_"):
                path = "job.out"
            elif cluster.output:
                path = cluster.output.replace("{job_name}", name).replace("{job_id}", jid)
            elif not path.lower().endswith((".out", ".log")):
                path = ""
            if path and not path.startswith(("/", "~/")):
                path = posixpath.join(cwd, path) if cwd else ""
            normalized = _state(cluster.kind, state, code)
            if normalized == "UNKNOWN":
                reason = state + " " + reason
            jobs[jid] = Job(jid, normalized, name, cwd, path, code, reason.strip()[:200], match, historical)
    except (ValueError, TypeError, KeyError, AttributeError):
        raise SSHError(tr("无法解析调度器返回的队列，请核对预设和字段顺序。")) from None
    if len(warnings) > before and not any_rows:
        raise SSHError(warnings[-1])
    return jobs


def fetch_jobs(cluster, known=(), *, include_all=False):
    cluster.validate()
    tag = "OV_" + uuid.uuid4().hex
    program = f"""printf '%s\\n' '{tag}'
(
{cluster.query}
) </dev/null || exit 1
"""
    if cluster.history:
        program += f"""printf '\\n%s\\n' '{tag}'
(
{cluster.history}
) </dev/null || printf '\\n%s\\n' '{tag}_FAILED'
"""
    reply = execute(cluster.profile, program)
    chunks = reply.replace("\r\n", "\n").split(tag + "\n")
    if len(chunks) != (3 if cluster.history else 2):
        raise SSHError(tr("队列响应不完整，请刷新。"))
    warnings = []
    live = parse_jobs(cluster, chunks[1], known=known, warnings=warnings, include_all=True)
    history = {}
    warning = ""
    if cluster.history:
        try:
            if tag + "_FAILED" in chunks[2]:
                raise SSHError()
            history = parse_jobs(cluster, chunks[2], historical=True, known=known, warnings=warnings, include_all=True)
        except SSHError:
            warning = tr("历史查询不可用，离队作业可能无法确认终态。")
    # Live state wins, including when only the accounting record gave a match.
    for jid in history.keys() & live.keys():
        job, other = live[jid], history[jid]
        if not job.match and other.match and job.name == other.name:
            live[jid] = replace(job, match=other.match)
    records = {**live, **{k: v for k, v in history.items() if k not in live}}
    if not include_all:
        records = {k: j for k, j in records.items() if j.match}
    return records, warning + (warnings[0] if warnings else "")


def merge_jobs(previous, current):
    """Missing records are never evidence of a successful calculation."""
    result = {}
    for jid, old in previous.items():
        if jid not in current:
            result[jid] = old if old.state in FINISHED else replace(
                old, state="UNKNOWN", reason=tr("队列中未找到，等待历史记录"))
    for jid, job in current.items():
        old = previous.get(jid)
        if (old and not job.output and job.name == old.name
                and (not job.directory or job.directory == old.directory)
                and not (old.state in FINISHED and job.state not in FINISHED)):
            job = replace(job, output=old.output, directory=job.directory or old.directory)
        result[jid] = job
    return result
