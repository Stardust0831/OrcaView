"""Read-only SFTP v3 and shared system OpenSSH connection options."""
from __future__ import annotations

from contextlib import contextmanager
from dataclasses import asdict, dataclass
import ipaddress
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import struct
import subprocess
import tempfile
import threading

from core.i18n import tr


class SSHError(Exception):
    """A user-facing error that does not expose stderr or credentials."""


class SSHConfigurationError(SSHError):
    """Retry only after checking host trust, credentials or configuration."""


@dataclass(frozen=True, repr=False)
class SSHProfile:
    host: str = ""
    user: str = ""
    port: int = 22
    key_path: str = ""
    protect_copy: bool = False

    @classmethod
    def load(cls, data):
        data = data if isinstance(data, dict) else {}
        try:
            port = int(data.get("port", 22))
        except (ValueError, TypeError):
            port = 22
        return cls(*(str(data.get(k) or "").strip() for k in ("host", "user")),
                   port, str(data.get("key_path") or "").strip(), data.get("protect_copy") is True)

    def payload(self):
        if not any((self.host, self.user, self.key_path)):
            return {}
        self.validate(check_file=False)
        return asdict(self)

    def validate(self, *, check_file=True):
        # Whitelist only connection metadata. Never persist pasted key material.
        for field in (self.host, self.user, self.key_path):
            if any(ord(c) < 32 for c in field) or "PRIVATE KEY" in field.upper():
                raise SSHConfigurationError(tr("请填写密钥文件路径，勿粘贴密钥内容。"))
        try:
            ipaddress.ip_address(self.host)
        except ValueError:
            if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,252}", self.host):
                raise SSHConfigurationError(tr("请输入 SSH 主机名或 IP 地址。")) from None
        if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.@+-]{0,126}", self.user):
            raise SSHConfigurationError(tr("请填写集群登录用户名。"))
        if not 1 <= self.port <= 65535:
            raise SSHConfigurationError(tr("SSH 端口应在 1 至 65535 之间。"))
        if self.key_path:
            path = Path(self.key_path)
            if (not path.is_absolute() or self.key_path.startswith(("\\\\", "//"))
                    or (os.name == "nt" and (len(path.drive) != 2 or ":" in self.key_path[2:]))):
                raise SSHConfigurationError(tr("请选择本机有效的 SSH 私钥文件。"))
            if not check_file:
                return
            try:
                valid = path.is_file() and 0 < path.stat().st_size <= 1024 * 1024
            except OSError:
                valid = False
            if not valid:
                raise SSHConfigurationError(tr("请选择本机有效的 SSH 私钥文件。"))


def remote_path(text: str, *, output=False) -> str:
    text = text.strip()
    if not text or any(ord(c) < 32 for c in text) or len(text.encode("utf-8")) > 4096:
        raise SSHError(tr("请填写集群上的文件路径。"))
    if text.startswith("~/"):
        text = text[2:]
    elif text == "~":
        text = "."
    if output and PurePosixPath(text).suffix.lower() not in {".out", ".log"}:
        raise SSHError(tr("请选择远程 .out 或 .log 输出文件。"))
    return str(PurePosixPath(text))


_NO_WIN = getattr(subprocess, "CREATE_NO_WINDOW", 0)
_SYSTEM = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32"


@contextmanager
def _identity(profile):
    if not (profile.protect_copy and profile.key_path and os.name == "nt"):
        yield profile.key_path
        return
    # Some downloaded keys inherit readable ACLs. Restrict the empty directory
    # before creating a private copy. Remove the copy after the handshake.
    with tempfile.TemporaryDirectory(prefix="ov-identity-") as td:
        try:
            opts = dict(creationflags=_NO_WIN, timeout=6, check=True, capture_output=True)
            user = subprocess.run([str(_SYSTEM / "whoami.exe"), "/user", "/fo", "csv", "/nh"], **opts)
            sid = re.search(rb"S-1-[0-9-]+", user.stdout)
            if sid is None:
                raise OSError
            subprocess.run([str(_SYSTEM / "icacls.exe"), td, "/inheritance:r", "/grant:r",
                            "*" + sid.group().decode("ascii") + ":(OI)(CI)F"], **opts)
            key = Path(td) / "identity"
            key.touch(exist_ok=False)
            subprocess.run([str(_SYSTEM / "icacls.exe"), str(key), "/inheritance:r", "/grant:r",
                            "*" + sid.group().decode("ascii") + ":F"], **opts)
            with open(profile.key_path, "rb") as src, key.open("wb") as dst:
                shutil.copyfileobj(src, dst)
        except (OSError, subprocess.SubprocessError):
            raise SSHConfigurationError(tr("无法创建仅当前用户可读的临时密钥。")) from None
        yield str(key)


def _command(profile, identity, *, batch=False):
    exe = str(_SYSTEM / "OpenSSH" / "ssh.exe") if os.name == "nt" else shutil.which("ssh")
    if not exe or not os.path.isfile(exe):
        raise SSHConfigurationError(tr("未找到系统 OpenSSH 客户端，请安装后重试。"))
    args = [exe, "-F", "none", "-T", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10",
            "-o", "StrictHostKeyChecking=yes", "-o", "UpdateHostKeys=no",
            "-o", "ClearAllForwardings=yes", "-o", "ForwardAgent=no",
            "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=2",
            "-o", "PreferredAuthentications=publickey"]
    if identity:
        args += ["-o", "IdentitiesOnly=yes", "-o", "IdentityAgent=none", "-i", identity]
    args += ["-p", str(profile.port), "-l", profile.user]
    if batch:
        return args + [profile.host, "sh -s"]
    return args + ["-s", profile.host, "sftp"]


def _connection_error(stderr):
    text = stderr.lower()
    if b"host key verification" in text or b"host identification has changed" in text:
        return tr("主机尚未验证或指纹已变化。请向管理员核对指纹，在系统 SSH 中确认后重试。")
    if b"unprotected private key" in text or b"bad permissions" in text:
        return tr("私钥权限过宽。请限制为当前用户可读，或启用受保护的临时副本。")
    if b"permission denied" in text or b"load key" in text:
        return tr("身份验证失败。请检查用户名和密钥。加密密钥请先加入 SSH 代理，密钥路径留空。")
    if b"subsystem request failed" in text:
        return tr("集群未启用 SFTP，请联系管理员。")
    return tr("SSH 连接中断，请检查网络、主机和端口。")


def _uint(n):
    return struct.pack(">I", n)


def _string(data):
    if isinstance(data, str):
        data = data.encode("utf-8")
    return _uint(len(data)) + data


class _Packet:
    def __init__(self, data):
        self.data, self.pos = data, 0

    def take(self, count):
        if count > len(self.data) - self.pos:
            raise SSHError(tr("SFTP 响应无效。"))
        start, self.pos = self.pos, self.pos + count
        return self.data[start:self.pos]

    def u32(self):
        return int.from_bytes(self.take(4), "big")

    def string(self):
        return self.take(self.u32())

    def attrs(self):
        flags = self.u32()
        size = int.from_bytes(self.take(8), "big") if flags & 1 else None
        if flags & 2:
            self.take(8)
        mode = self.u32() if flags & 4 else 0
        mtime = None
        if flags & 8:
            self.u32()
            mtime = self.u32()
        if flags & 0x80000000:
            for _ in range(self.u32()):
                self.string()
                self.string()
        return size, mode, mtime


class SFTP:
    """One caller at a time. A window may abort the transport from the UI thread."""
    def __init__(self, profile: SSHProfile):
        self.profile = profile
        self.proc = None
        self.serial = 0
        self.cancelled = threading.Event()
        self._expired = threading.Event()

    def _kill(self):
        p = self.proc
        if p is not None and p.poll() is None:
            try:
                p.kill()
            except OSError:
                pass

    def cancel(self):
        self.cancelled.set()
        self._kill()

    def close(self):
        self._kill()
        p, self.proc = self.proc, None
        if p is not None:
            try:
                p.communicate(timeout=3)
            except (OSError, ValueError, subprocess.SubprocessError):
                for stream in (p.stdin, p.stdout, p.stderr):
                    stream.close()

    def _connect(self):
        self.profile.validate()
        with _identity(self.profile) as key:
            self.proc = subprocess.Popen(_command(self.profile, key), stdin=subprocess.PIPE,
                                         stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                         creationflags=_NO_WIN)
            self._check_active()
            self._send(b"\x01" + _uint(3))
            version = self._receive()
            if version.take(1) != b"\x02" or version.u32() != 3:
                raise SSHError(tr("集群未启用 SFTP，请联系管理员。"))

    def _check_active(self):
        if self._expired.is_set():
            raise SSHError(tr("SSH 连接超时。"))
        if self.cancelled.is_set():
            raise SSHError(tr("连接已取消。"))

    @contextmanager
    def operation(self, seconds=25):
        if self.cancelled.is_set():
            raise SSHError(tr("连接已取消。"))
        self._expired.clear()

        def expire():
            self._expired.set()
            self._kill()

        deadline = threading.Timer(seconds, expire)
        deadline.daemon = True
        deadline.start()
        try:
            if self.proc is None:
                self._connect()
            self._check_active()
            yield self
            self._check_active()
        except SSHError:
            self.close()
            raise
        except (OSError, EOFError, ValueError, subprocess.SubprocessError):
            self._kill()
            err = b""
            if self.proc is not None:
                try:
                    err = self.proc.stderr.read(16384)
                except OSError:
                    pass
            self.close()
            self._check_active()
            if any(s in err.lower() for s in (b"host key verification", b"host identification",
                                               b"private key", b"bad permissions", b"permission denied",
                                               b"load key", b"subsystem request failed")):
                raise SSHConfigurationError(_connection_error(err)) from None
            raise SSHError(_connection_error(err)) from None
        finally:
            deadline.cancel()
            deadline.join()  # A late timeout must never kill a newer connection.

    def _send(self, packet):
        self.proc.stdin.write(_string(packet))
        self.proc.stdin.flush()

    def _receive(self):
        def read(n):
            data = self.proc.stdout.read(n)
            if len(data) != n:
                raise EOFError
            return data
        n = int.from_bytes(read(4), "big")
        if not 5 <= n <= 1024 * 1024:
            raise SSHError(tr("SFTP 响应无效。"))
        return _Packet(read(n))

    def _request(self, code, body):
        self.serial = (self.serial + 1) & 0xFFFFFFFF
        self._send(bytes([code]) + _uint(self.serial) + body)
        return self.serial

    def _response(self, expected, *, eof=False):
        packet = self._receive()
        kind, serial = packet.take(1)[0], packet.u32()
        if kind == 101:
            status = packet.u32()
            if status == 1 and eof:
                return serial, None
            if status == 2:
                raise FilePending(tr("远程路径不存在，正在等待输出文件。"))
            if status == 3:
                raise SSHError(tr("无权读取该远程路径。"))
            if status or expected != 101:
                raise SSHError(tr("集群拒绝了文件读取请求。"))
        elif kind != expected:
            raise SSHError(tr("SFTP 响应无效。"))
        return serial, packet

    def _call(self, code, body, expected, **kwargs):
        serial = self._request(code, body)
        reply, packet = self._response(expected, **kwargs)
        if reply != serial:
            raise SSHError(tr("SFTP 响应无效。"))
        return packet

    def home(self):
        p = self._call(16, _string("."), 104)
        if p.u32() != 1:
            raise SSHError(tr("SFTP 响应无效。"))
        return p.string().decode("utf-8")

    def listdir(self, path, *, waves=False):
        handle = _string(self._call(11, _string(remote_path(path)), 102).string())
        entries = []
        for _ in range(256):
            p = self._call(12, handle, 104, eof=True)
            if p is None:
                break
            for _ in range(p.u32()):
                name = p.string().decode("utf-8", "replace")
                p.string()
                size, mode, modified = p.attrs()
                if name.startswith(".") or "/" in name:
                    continue
                extensions = (".gbw", ".molden", ".molden.input") if waves else (".out", ".log")
                if stat.S_ISDIR(mode) or name.lower().endswith(extensions):
                    item = (name, stat.S_ISDIR(mode), size)
                    entries.append((*item, modified) if waves else item)
        else:
            raise SSHError(tr("目录过大，请直接输入完整输出路径。"))
        self._call(4, handle, 101)
        return sorted(entries, key=lambda item: (not item[1], item[0].casefold()))

    def open_output(self, path):
        # OPEN, SSH_FXF_READ only, no create/truncate/append flags or attributes.
        handle = _string(self._call(3, _string(path) + _uint(1) + _uint(0), 102).string())
        size, mode, mtime = self._call(8, handle, 105).attrs()
        if size is None or (mode and not stat.S_ISREG(mode)):
            raise SSHError(tr("请选择可读取的普通输出文件。"))
        return handle, size, mtime

    def read(self, handle, offset, length):
        """Pipeline a small batch to bound memory and avoid one round trip per block."""
        data = bytearray()
        while len(data) < length:
            pending, parts = {}, {}
            base = offset + len(data)
            end = min(base + 16 * 32768, offset + length)
            for pos in range(base, end, 32768):
                n = min(32768, end - pos)
                request = self._request(5, handle + struct.pack(">QI", pos, n))
                pending[request] = (pos, n)
            while pending:
                serial, packet = self._response(103, eof=True)
                if serial not in pending:
                    raise SSHError(tr("SFTP 响应无效。"))
                pos, n = pending.pop(serial)
                block = packet.string() if packet is not None else b""
                if len(block) > n:
                    raise SSHError(tr("SFTP 响应无效。"))
                parts[pos] = block
            for pos in sorted(parts):
                block = parts[pos]
                data.extend(block)
                if not block:
                    return bytes(data)
                if len(block) < min(32768, end - pos):
                    break
        return bytes(data)

    def close_handle(self, handle):
        self._call(4, handle, 101)


class FilePending(SSHError):
    pass
