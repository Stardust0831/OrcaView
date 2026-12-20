"""Opt-in transfers and resumable, single-submission remote conversions."""
from __future__ import annotations

from contextlib import contextmanager
from dataclasses import replace
import hashlib
import json
import os
from pathlib import PurePosixPath
import re
from shlex import quote
import struct
import time
from uuid import uuid4

from .cancellation import checkpoint
from .cluster import JOB_ID, execute, submitted_id
from .cluster_jobs import FAILURES, FINISHED, fetch_jobs
from .ssh_monitor import (SFTP, FilePending, SSHError, _string, _uint, remote_path)
from .wave import BLOCK, Failure, FORMATS, MOLDEN, arguments, classify, identity, site_config


def endpoint(cluster):
    p = cluster.profile
    return identity((p.host, p.port, p.user))


def ssh_failure(exc):
    from .ssh_monitor import _connection_error
    if str(exc) == _connection_error(b"host key verification"):
        return Failure("host")
    if str(exc) in (_connection_error(b"permission denied"), _connection_error(b"bad permissions")):
        return Failure("auth")
    from .i18n import tr
    if str(exc) == tr("无权读取该远程路径。"):
        return Failure("permission")
    if str(exc) == tr("SSH 连接超时。"):
        return Failure("timeout")
    return Failure("ssh")


class UploadChannel(SFTP):
    """No write API on the monitoring client. Only write our private input file."""
    def upload(self, folder, source, progress):
        if not re.fullmatch(r"ov_wave_[a-f0-9]{32}", PurePosixPath(folder).name):
            raise Failure("permission")
        dest = folder + "/input" + source.suffix.lower()
        size = source.stat().st_size
        offset = 0
        with source.open("rb") as stream:
            try:
                with self.operation():
                    reader, offset, _ = self.open_output(dest)
            except FilePending:
                reader = None
            if reader is not None:
                if offset > size:
                    raise Failure("changed")
                for pos in range(0, offset, BLOCK):
                    checkpoint()
                    with self.operation():
                        chunk = stream.read(min(BLOCK, offset - pos))
                        if self.read(reader, pos, len(chunk)) != chunk:
                            raise Failure("changed")
                with self.operation():
                    self.close_handle(reader)
                    attrs = self._call(7, _string(dest), 105).attrs()
                    import stat
                    if not attrs[1] or not stat.S_ISREG(attrs[1]) or attrs[0] != offset:
                        raise Failure("changed")
            # WRITE plus CREAT|EXCL on first open. Never truncate or follow a link on resume.
            with self.operation():
                flags = 2 if reader is not None else (2 | 8 | 32)
                handle = _string(self._call(3, _string(dest) + _uint(flags) + _uint(0), 102).string())
            while offset < size:
                checkpoint()
                with self.operation():
                    pending = set()
                    for _ in range(16):
                        block = stream.read(min(32768, size - offset))
                        if not block:
                            if offset < size:
                                raise Failure("changed")
                            break
                        pending.add(self._request(6, handle + struct.pack(">Q", offset) + _string(block)))
                        offset += len(block)
                    while pending:
                        serial, _ = self._response(101)
                        if serial not in pending:
                            raise Failure("ssh")
                        pending.remove(serial)
                progress("upload", 8 + 27 * offset / size, offset, size)
            with self.operation():
                self.close_handle(handle)


@contextmanager
def channel(cluster, *, upload=False):
    client = (UploadChannel if upload else SFTP)(cluster.profile)
    try:
        yield client
    except SSHError as exc:
        raise ssh_failure(exc) from None
    finally:
        client.close()


def _command(cluster, program):
    checkpoint()
    try:
        return execute(cluster.profile, "set -e\numask 077\n" + program + "\n")
    except SSHError as exc:
        raise ssh_failure(exc) from None


def _stamp(io, path):
    with io.operation():
        handle, size, mtime = io.open_output(path)
        if not size:
            raise Failure("source")
        sample = hashlib.sha256()
        for pos in sorted({0, max(0, size // 2 - 32768), max(0, size - 65536)}):
            sample.update(io.read(handle, pos, min(65536, size - pos)))
        io.close_handle(handle)
        return [path, size, mtime, sample.hexdigest()]


def revision(req):
    path = remote_path(req.source)
    with channel(req.cluster) as io:
        if req.existing:
            stamp = _stamp(io, path)
        else:
            # Keep the entire GBW on the cluster, including its fingerprint calculation.
            with io.operation():
                handle, size, modified = io.open_output(path)
                io.close_handle(handle)
            if not size:
                raise Failure("source")
            digest = _command(req.cluster, f"if command -v sha256sum >/dev/null; then sha256sum < {quote(path)}; fi")
            match = re.search(r"(?m)^([a-f0-9]{64})\s", digest)
            stamp = [path, size, modified, match[1] if match else ""]
        req.size = stamp[1]
        return stamp


def download(io, path, part, progress):
    stamp = _stamp(io, path)
    size = stamp[1]
    meta = part.with_suffix(".stamp")
    token = identity(stamp)
    if (not meta.exists() or meta.read_text() != token or
            (part.exists() and part.stat().st_size > size)):
        part.unlink(missing_ok=True)
        meta.write_text(token)
    with io.operation():
        handle, actual, modified = io.open_output(path)
        if (actual, modified) != tuple(stamp[1:3]):
            raise Failure("changed")
    existing = part.stat().st_size if part.exists() else 0
    with part.open("r+b" if existing else "wb") as out:
        pos = 0
        while pos < size:
            checkpoint()
            count = min(BLOCK, size-pos, existing-pos if pos < existing else BLOCK)
            with io.operation():
                data = io.read(handle, pos, count)
            if len(data) != count:
                raise Failure("changed")
            if pos < existing:
                if out.read(count) != data:
                    out.seek(pos)
                    out.truncate()
                    out.write(data)
                    existing = pos
            else:
                out.write(data)
            pos += count
            progress("download", 55 + 21 * pos / size, pos, size)
    with io.operation():
        io.close_handle(handle)
    if _stamp(io, path) != stamp:
        part.unlink(missing_ok=True)
        raise Failure("changed")
    meta.unlink(missing_ok=True)


def _tool_path(tool):
    if not tool.path.startswith("/") or any(ord(ch) < 32 for ch in tool.path):
        raise Failure("missing")
    return quote(tool.path)


def check_tool(tool, connection_only=False, cluster=None):
    cluster = cluster or site_config(tool.site)
    with channel(cluster) as io:
        with io.operation():
            io.listdir(io.home(), waves=True)
    if connection_only:
        return ""
    exe = _tool_path(tool)
    reply = _command(cluster, f"{tool.init}\nif test -x {exe}; then printf 'OV_READY\\n'; else exit 0; fi")
    if "OV_READY" not in reply:
        raise Failure("missing")
    return reply


def _folder(req, record):
    return remote_path(req.tool.workdir or req.cluster.workdir) + "/ov_wave_" + record["nonce"]


def _owned(folder, nonce):
    return (f"cd -- {quote(folder)}\ntest ! -L .owner\n"
            f'test "$(cat .owner)" = {quote(nonce)}\n')


def _write(path, record):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(record), encoding="utf8")
    os.replace(tmp, path)


def _read(path):
    if not path.exists():
        return {}
    entry = json.loads(path.read_text("utf8"))
    if not re.fullmatch("[a-f0-9]{32}", entry["nonce"]) or (
            entry.get("id") and not JOB_ID.fullmatch(entry["id"])):
        raise Failure("receipt")
    return entry


def _record(req, root):
    # Exclude time limits and tool selection so changing them cannot submit twice.
    name = identity((endpoint(req.cluster), req.source, req.remote, req.fmt))
    return root / (name + ".remote")


def pending_result(req):
    from pathlib import Path
    from . import settings
    from .wave import Result
    try:
        row = _read(_record(req, Path(settings.cache_dir("wave"))))
        if row:
            return Result(mode="ssh", stage="queue", category="waiting", retry=row["nonce"], job=row.get("id", ""))
    except (ValueError, Failure, OSError, KeyError):
        pass
    return None


def _scripts(req, nonce):
    tool = req.tool
    suffix = PurePosixPath(req.source.replace("\\", "/")).suffix.lower()
    args = arguments(suffix, req.fmt)
    exe = _tool_path(tool)
    run = f"""#!/bin/bash
umask 077
printf 'running\\n' > started
(
set -e
{tool.init}
test -x {exe} || exit 127
timeout {max(1,int(tool.timeout))} {exe} {' '.join(map(quote,args))}
) > tool.log 2>&1
rc=$?
printf '%s\\n' "$rc" > finish.tmp
mv finish.tmp finish
exit "$rc"
"""
    if tool.direct:
        return run, "", "nohup /bin/bash run.sh </dev/null > job.out 2>&1 &\necho DIRECT"
    cluster = replace(req.cluster, queue=tool.queue or req.cluster.queue, orca="/bin/bash",
                      workdir=tool.workdir or req.cluster.workdir)
    try:
        cluster.validate(submit=True, check_file=False)
        # Reuse the user's scheduler header and launch environment, but no ORCA/MPI invocation.
        script = cluster.script
        lines = script.splitlines()
        matches = [i for i, line in enumerate(lines) if "{orca}" in line and not line.lstrip().startswith("#")]
        if len(matches) != 1:
            raise Failure("scheduler")
        lines[matches[0]] = '/bin/bash run.sh > job.out 2>&1'
        script, submit = replace(cluster, script="\n".join(lines)).render("ov_wave_" + nonce[:10], (1, 1536, 1536))
        return run, script, submit
    except SSHError:
        raise Failure("scheduler") from None


def _submit(req, path, row, scripts):
    folder = _folder(req, row)
    run, script, command = scripts
    tag = "OV_" + row["nonce"]
    if tag in script or tag in run:
        raise Failure("scheduler")
    body = _owned(folder, row["nonce"]) + f"""mkdir submitting
cat > run.sh <<'{tag}'
{run}
{tag}
cat > submit.sh <<'{tag}'
{script}
{tag}
chmod 700 submit.sh run.sh
(
{command}
) </dev/null > receipt 2>&1 || {{ echo OV_REJECTED; exit 0; }}
cat receipt
"""
    row["state"] = "uncertain"
    _write(path, row)
    try:
        answer = _command(req.cluster, body)
        if answer.strip().endswith("OV_REJECTED"):
            path.unlink(missing_ok=True)
            raise Failure("rejected")
        row["id"] = "DIRECT" if req.tool.direct else submitted_id(req.cluster.kind, answer)
        row["state"] = "submitted"
        _write(path, row)
    except (Failure, SSHError) as exc:
        if isinstance(exc, Failure) and exc.category in ("host", "auth", "rejected"):
            raise
        raise Failure("receipt") from None


def _job(req, row):
    if req.tool.direct:
        return None
    name = "ov_wave_" + row["nonce"][:10]
    try:
        records, _ = fetch_jobs(req.cluster, include_all=True)
    except SSHError as exc:
        raise ssh_failure(exc) from None
    return next((j for j in records.values() if j.name == name and
                 (not row.get("id") or j.id == row["id"])), None)


def cancel_job(req, job, root):
    """Only called after explicit confirmation. Recheck the live ID and unique job name."""
    path = _record(req, root)
    row = _read(path)
    if not row or row.get("id") != job or not JOB_ID.fullmatch(job):
        raise Failure("receipt")
    live = _job(req, row)
    cmd = {"Slurm": "scancel", "PBS": "qdel", "LSF": "bkill"}.get(req.cluster.kind)
    if not cmd or not live or live.historical or live.state in FINISHED:
        raise Failure("receipt")
    _command(req.cluster, f"{cmd} {quote(job)}")


def _wait(req, row, path, result, progress):
    prefix = _owned(_folder(req, row), row["nonce"])
    start = time.monotonic()
    running = None
    while True:
        checkpoint()
        state = _command(req.cluster, prefix + """
if test -s finish; then printf 'DONE '; cat finish
elif test -f started; then echo RUNNING
elif test -s receipt; then cat receipt
else echo WAIT; fi""").strip().splitlines()[-1]
        if state.startswith("DONE "):
            result.code = int(state.split()[1])
            if result.code:
                tail = _command(req.cluster, prefix + "tail -c 4096 tool.log || :")
                path.unlink(missing_ok=True)
                raise classify(tail, result.code)
            return
        if state == "RUNNING":
            running = running or time.monotonic()
            progress("convert", 49)
            if time.monotonic() - running > req.tool.timeout + 30:
                live = _job(req, row)
                if live and live.state in FAILURES:
                    path.unlink(missing_ok=True)
                    raise Failure("timeout" if live.state == "TIMEOUT" else "rejected")
                raise Failure("waiting")
        else:
            if not row.get("id") and state != "WAIT":
                try:
                    row["id"] = "DIRECT" if req.tool.direct else submitted_id(req.cluster.kind, state)
                except SSHError:
                    pass
            live = _job(req, row)
            if live:
                row["id"] = live.id
                if live.state in FAILURES:
                    path.unlink(missing_ok=True)
                    raise Failure("timeout" if live.state == "TIMEOUT" else "rejected")
            if not row.get("id"):
                raise Failure("receipt")
            result.job = row["id"]
            _write(path, row)
            progress("queue", 42)
            if time.monotonic() - start > req.tool.wait:
                raise Failure("waiting")
        for _ in range(40):
            checkpoint()
            time.sleep(.1)


def perform(req, result, root, key, stamp, target, progress):
    if not req.confirmed:
        raise Failure("consent")
    path = _record(req, root)
    part = root / (key + ".part")
    if req.existing:
        if not req.remote or not req.source.lower().endswith(MOLDEN):
            raise Failure("source")
        with channel(req.cluster) as io:
            download(io, remote_path(req.source), part, progress)
        os.replace(part, target)
        return
    row = _read(path)
    config = identity((req.tool.path, req.tool.workdir or req.cluster.workdir, req.tool.init,
                       req.tool.direct, req.cluster.kind, req.tool.queue))
    if row and (row["stamp"] != identity(stamp) or row["config"] != config):
        if row["state"] != "staging":
            raise Failure("receipt")
        row = {}
    if not row:
        row = dict(nonce=uuid4().hex, stamp=identity(stamp), state="staging", config=config)
        folder = _folder(req, row)
        _scripts(req, row["nonce"])
        if req.tool.direct:
            check_tool(req.tool, False, req.cluster)
        base = remote_path(req.tool.workdir or req.cluster.workdir)
        _command(req.cluster, f"mkdir -p -- {quote(base)}\nmkdir -- {quote(folder)}\n"
                 f"cd -- {quote(folder)}\necho {row['nonce']} > .owner")
        _write(path, row)
    folder = _folder(req, row)
    prefix = _owned(folder, row["nonce"])
    result.retry = row["nonce"]
    if row["state"] == "staging":
        scripts = _scripts(req, row["nonce"])
        if req.remote:
            if revision(req) != stamp:
                raise Failure("changed")
            source = remote_path(req.source)
            _command(req.cluster, f"cp -- {quote(source)} {quote(folder + '/input.gbw')}")
            if revision(req) != stamp:
                raise Failure("changed")
        else:
            from pathlib import Path
            _command(req.cluster, prefix + "test ! -e submitting")
            try:
                with channel(req.cluster, upload=True) as io:
                    io.upload(folder, Path(req.source), progress)
            except Failure as exc:
                if exc.category == "changed":
                    path.unlink(missing_ok=True)
                raise
            if Path(req.source).stat().st_mtime_ns != stamp[2] or Path(req.source).stat().st_size != stamp[1]:
                raise Failure("changed")
        progress("submit", 39)
        _submit(req, path, row, scripts)
    result.job = row.get("id", "")
    _wait(req, row, path, result, progress)
    ext = FORMATS[req.fmt]
    allowed = [ext] if req.fmt == "mkl" else list(MOLDEN)
    found = _command(req.cluster, prefix + "for f in " + " ".join("input"+s for s in allowed)
                     + '; do if test -s "$f" && ! test -L "$f"; then echo "$f"; break; fi; done')
    name = found.strip().splitlines()[-1] if found.strip() else ""
    if name not in {"input"+s for s in allowed}:
        path.unlink(missing_ok=True)
        raise Failure("invalid")
    with channel(req.cluster) as io:
        download(io, folder + "/" + name, part, progress)
    os.replace(part, target)


def completed(req, root):
    """Forget only validated transfers. Leave active/uncertain jobs and original data alone."""
    if req.existing:
        return
    path = _record(req, root)
    row = _read(path)
    if not row:
        return
    if not req.tool.keep:
        prefix = _owned(_folder(req, row), row["nonce"])
        # Explicit file list, never recursive. Preserve scheduler logs and unknown files.
        _command(req.cluster, prefix + 'test "$(cat finish)" = 0\n'
                 'rm -f -- input.gbw input.uno input.qro input.uco input.molden.input input.molden input.emolden input.mkl')
    path.unlink(missing_ok=True)
