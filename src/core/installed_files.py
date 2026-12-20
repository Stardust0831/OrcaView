"""Record only payload files for later removal, never a tree of user data."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def _digest(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def _manifest(target: Path, exe: Path, internal: Path, created: bool) -> dict:
    """Enumerate the source, not the destination. Support both SFX and ZIP."""
    root = target.resolve(strict=True)
    if root.parent == root:
        raise ValueError("Installation in a drive root is not supported")
    flat = exe.parent.resolve() == internal.resolve()
    main = internal / "_install_main.exe"
    files = {"ORCA-View.exe": _digest(main if flat and main.is_file() else exe),
             "ov.cmd": _digest(root / "ov.cmd")}
    for path in internal.rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(internal)
        if flat and rel.name.lower() in ("orca-view.exe", "_install_main.exe", ".ov_sfx_manifest"):
            continue
        files[str(Path("_internal") / rel)] = _digest(path)
    for name in ("LICENSE", "THIRD_PARTY_NOTICES.md"):
        src = exe.parent / name
        if not src.is_file():
            src = internal / name
        if src.is_file():
            files[name] = _digest(src)
    return dict(root=str(root), created=created,
                files=[dict(path=k, hash=v) for k, v in sorted(files.items())])


# A single non-interpolated JSON literal. No path is evaluated as PowerShell code.
# The files-only path is used by the isolated installation test without HKCU access.
_SCRIPT = r"""param([switch]$FilesOnly)
$ErrorActionPreference = 'Stop'
$data = @'
__MANIFEST__
'@ | ConvertFrom-Json
$root = [IO.Path]::GetFullPath($data.root)
if ($root -ne $data.root -or $root -eq [IO.Path]::GetPathRoot($root)) {
    throw "Invalid installation directory"
}
$key = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\ORCAView'
if (!$FilesOnly -and (Get-ItemProperty -LiteralPath $key).InstallLocation -ne $root) {
    throw "This uninstaller no longer matches the registered installation."
}
$prefix = $root + '\'
$directories = @{}
$verified = [Collections.Generic.List[string]]::new()
foreach ($entry in $data.files) {
    $path = [IO.Path]::GetFullPath([IO.Path]::Combine($root, $entry.path))
    if (!$path.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or
        $entry.path -notmatch '^(ORCA-View\.exe|ov\.cmd|LICENSE|THIRD_PARTY_NOTICES\.md|_internal\\.+)$') {
        throw "Invalid payload path"
    }
    if (![IO.File]::Exists($path)) { continue }
    $item = Get-Item -LiteralPath $path -Force
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Unexpected file type in installation"
    }
    $dir = $item.Directory
    while ($dir) {
        if ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "Unexpected link in installation path"
        }
        if ($dir.FullName.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
            $directories[$dir.FullName] = $true
        }
        $dir = $dir.Parent
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($path)
    try {
        $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '')
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    if ($hash -eq $entry.hash) {
        $verified.Add($path)
    }
}
foreach ($file in $verified) {
    [IO.File]::Delete($file)
}
if ($data.created) { $directories[$root] = $true }
foreach ($dir in ($directories.Keys | Sort-Object Length -Descending)) {
    if (![IO.Directory]::Exists($dir)) { continue }
    if ([IO.File]::GetAttributes($dir) -band [IO.FileAttributes]::ReparsePoint) { continue }
    if ([IO.Directory]::GetFileSystemEntries($dir).Length -eq 0) {
        [IO.Directory]::Delete($dir, $false)
    }
}
if (!$FilesOnly) {
    Remove-Item -LiteralPath $key -Force
}
"""


def write_uninstaller(folder: Path, target: Path, exe: Path, internal: Path, *, created: bool) -> str:
    """Return the Windows uninstall command. The script lives outside the payload."""
    payload = json.dumps(_manifest(target, exe, internal, created), ensure_ascii=True)
    folder.mkdir(parents=True, exist_ok=True)
    script = folder / "uninstall_orcaview.ps1"
    with tempfile.NamedTemporaryFile(dir=folder, delete=False, mode="w", encoding="utf-8-sig") as f:
        f.write(_SCRIPT.replace("__MANIFEST__", payload))
    try:
        os.replace(f.name, script)
    finally:
        Path(f.name).unlink(missing_ok=True)
    powershell = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
    return subprocess.list2cmdline([str(powershell), "-NoProfile", "-ExecutionPolicy", "Bypass",
                                    "-File", str(script)])


def prepare_manifest_update(folder: Path, target: Path, payload: Path) -> Path | None:
    """Build a replacement receipt only for this registered installation."""
    receipt = folder / "uninstall_orcaview.ps1"
    if not receipt.is_file():
        return None
    try:
        previous = json.loads(receipt.read_text("utf-8-sig").split("$data = @'\n", 1)[1].split("\n'@", 1)[0])
        if Path(previous["root"]).resolve() != target.resolve():
            return None
    except (IndexError, ValueError, KeyError, TypeError):
        return None
    record = _manifest(target, payload / "ORCA-View.exe", payload / "_internal",
                       created=bool(previous.get("created")))
    # Preserve unrelated files. Never include user additions in the new receipt.
    owned = {Path(row["path"]) for row in previous["files"]}
    for src in (target / "_internal").rglob("*"):
        rel = src.relative_to(target)
        if rel in owned or not src.is_file() or src.is_symlink():
            continue
        src.resolve().relative_to(target.resolve())
        dst = payload / rel
        if dst.exists():
            raise FileExistsError(str(dst))
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    (payload.parent / "receipt.ps1").write_text(
        _SCRIPT.replace("__MANIFEST__", json.dumps(record, ensure_ascii=True)), encoding="utf-8-sig")
    return receipt
