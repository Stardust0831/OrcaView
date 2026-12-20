# -*- coding: utf-8 -*-
"""core.test_updater —— 在线检查更新、安全下载校验与便携版更新脚本单元测试（全离线）。"""
from __future__ import annotations

import hashlib
import io
from pathlib import Path
import tempfile
import subprocess
import os
import threading
import unittest
from unittest.mock import patch
import zipfile

from core import updater


def _make_zip_bytes(entries: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in entries.items():
            zf.writestr(name, data)
    return buf.getvalue()


class UpdaterTests(unittest.TestCase):
    def test_win_rebuild_and_platform_selection(self):
        import sys
        def release(ver, name, stamp):
            return dict(tag_name=ver, body=f"<!-- ov-win-build:{stamp} -->", assets=[dict(
                name=name, browser_download_url="https://github.com/supereigen/OrcaView/releases/download/"+ver+"/"+name)])
        items = [release("v1.1.2", "ov-linux64-setup.tar.gz", 2),
                 release("v1.1.1", "ov-win64-portable.zip", 7)]
        with tempfile.TemporaryDirectory() as td, patch.object(sys, "frozen", True, create=True), \
                patch.object(sys, "_MEIPASS", td, create=True):
            for stamp, expected in [(6, True), (7, False), (8, False)]:
                Path(td, "BUILD_ID").write_text(str(stamp))
                r = updater.select_release_from_payload(items, "1.1.1", platform="win32")
                self.assertEqual(r.latest_version, "1.1.1")
                self.assertEqual(r.has_update, expected)
            self.assertTrue(updater.is_newer_version("1.1.1", "1.10.1"))
            self.assertFalse(updater.select_release_from_payload(items[:1], "1.0.9", platform="win32").has_update)

    def test_settings_read_failure_cannot_replace_other_preferences(self):
        from core import settings
        with tempfile.TemporaryDirectory() as td, patch.object(settings, "_PATH", str(Path(td,"settings.json"))):
            self.assertTrue(settings.update({"startup_preferences_seen": True, "editor_toolbar_confirmed": True}))
            with patch("builtins.open", side_effect=PermissionError), patch.dict(settings._CACHE, key=None):
                self.assertFalse(settings.update({"last_dir":"x"}))
            self.assertTrue(settings.get("startup_preferences_seen"))
            self.assertTrue(settings.get("editor_toolbar_confirmed"))

    def test_version_parsing_and_comparison(self):
        self.assertTrue(updater.is_newer_version("1.0.6", "1.0.5"))
        self.assertTrue(updater.is_newer_version("v1.0.10", "1.0.9"))
        self.assertTrue(updater.is_newer_version("1.1", "1.0.9"))
        self.assertTrue(updater.is_newer_version("1.0.5", "1.0.5-beta1"))
        self.assertFalse(updater.is_newer_version("v1.0.5", "1.0.5"))
        self.assertFalse(updater.is_newer_version("1.0.4", "1.0.5"))
        self.assertFalse(updater.is_newer_version("1.0.5-rc1", "1.0.5"))
        self.assertFalse(updater.is_newer_version("invalid", "1.0.5"))

    def test_validate_github_url_security(self):
        self.assertEqual(
            updater.validate_github_url("https://api.github.com/repos/supereigen/OrcaView/releases"),
            "https://api.github.com/repos/supereigen/OrcaView/releases",
        )
        self.assertEqual(
            updater.validate_github_url("https://objects.githubusercontent.com/github-production/pkg.zip"),
            "https://objects.githubusercontent.com/github-production/pkg.zip",
        )
        for bad in (
            "",
            "http://github.com/supereigen/OrcaView/releases",
            "file:///C:/Windows/win.ini",
            "https://evil.example.com/payload.exe",
            "https://evil@github.com/payload.exe",
        ):
            with self.assertRaises(updater.UpdateError, msg=f"Should reject {bad!r}"):
                updater.validate_github_url(bad)

    def test_detect_install_mode_and_asset_selection(self):
        self.assertEqual(updater.detect_install_mode(frozen=False), "source")
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            self.assertEqual(updater.detect_install_mode(d, frozen=True), "installed")
            (d / updater._PORTABLE_README_NAME).write_text("readme", encoding="utf-8")
            self.assertEqual(updater.detect_install_mode(d, frozen=True), "portable")
            (d / "ov.cmd").write_text("@echo off\n", encoding="utf-8")
            self.assertEqual(updater.detect_install_mode(d, frozen=True), "installed")

        payload = [
            {
                "tag_name": "v1.0.7-rc1",
                "name": "OrcaView v1.0.7-rc1",
                "draft": True,
                "prerelease": True,
                "assets": [],
            },
            {
                "tag_name": "v1.0.6",
                "name": "OrcaView v1.0.6 (Pre-release)",
                "draft": False,
                "prerelease": True,
                "published_at": "2026-12-15T08:00:00Z",
                "body": "- Feature X",
                "html_url": "https://github.com/supereigen/OrcaView/releases/tag/v1.0.6",
                "assets": [
                    {
                        "name": "ORCA-View-v1.0.6-linux64-setup.tar.gz",
                        "browser_download_url": "https://github.com/supereigen/OrcaView/releases/download/v1.0.6/ORCA-View-v1.0.6-linux64-setup.tar.gz",
                        "size": 70000000,
                        "digest": "sha256:" + ("a" * 64),
                    },
                    {
                        "name": "ORCA-View-v1.0.6-win64-portable.zip",
                        "browser_download_url": "https://github.com/supereigen/OrcaView/releases/download/v1.0.6/ORCA-View-v1.0.6-win64-portable.zip",
                        "size": 50000000,
                        "digest": "sha256:" + ("b" * 64),
                    },
                    {
                        "name": "ORCA-View-v1.0.6-win64-setup.exe",
                        "browser_download_url": "https://github.com/supereigen/OrcaView/releases/download/v1.0.6/ORCA-View-v1.0.6-win64-setup.exe",
                        "size": 53000000,
                        "digest": "sha256:" + ("c" * 64),
                    },
                ],
            },
            {
                "tag_name": "v1.0.4",
                "name": "OrcaView v1.0.4",
                "draft": False,
                "prerelease": False,
                "html_url": "https://github.com/supereigen/OrcaView/releases/tag/v1.0.4",
                "assets": [
                    {
                        "name": "ORCA-View-v1.0.4-win64-setup.exe",
                        "browser_download_url": "https://github.com/supereigen/OrcaView/releases/download/v1.0.4/ORCA-View-v1.0.4-win64-setup.exe",
                        "size": 53000000,
                    },
                ],
            },
        ]

        res_pre = updater.select_release_from_payload(
            payload, "1.0.5", include_prerelease=True, platform="win32", install_mode="portable"
        )
        self.assertTrue(res_pre.has_update)
        self.assertEqual(res_pre.latest_version, "1.0.6")
        self.assertTrue(res_pre.is_prerelease)
        self.assertEqual(res_pre.preferred_asset.name, "ORCA-View-v1.0.6-win64-portable.zip")
        self.assertEqual(res_pre.preferred_asset.sha256, "b" * 64)

        res_inst = updater.select_release_from_payload(
            payload, "1.0.5", include_prerelease=True, platform="win32", install_mode="installed"
        )
        self.assertEqual(res_inst.preferred_asset.name, "ORCA-View-v1.0.6-win64-portable.zip")

        res_linux = updater.select_release_from_payload(
            payload, "1.0.5", include_prerelease=True, platform="linux", install_mode="installed"
        )
        self.assertEqual(res_linux.preferred_asset.name, "ORCA-View-v1.0.6-linux64-setup.tar.gz")

        res_stable = updater.select_release_from_payload(
            payload, "1.0.5", include_prerelease=False, platform="win32", install_mode="installed"
        )
        self.assertFalse(res_stable.has_update)
        self.assertEqual(res_stable.latest_version, "1.0.4")

    def test_download_asset_verification_and_cancel(self):
        zip_bytes = _make_zip_bytes({"ORCA-View/ORCA-View.exe": b"MZstub", "ORCA-View/_internal/V": b"1.0.6"})
        sha_hex = hashlib.sha256(zip_bytes).hexdigest()
        asset = updater.ReleaseAsset(
            name="ORCA-View-v1.0.6-win64-portable.zip",
            download_url="https://github.com/supereigen/OrcaView/releases/download/v1.0.6/ORCA-View-v1.0.6-win64-portable.zip",
            size=len(zip_bytes),
            sha256=sha_hex,
        )

        with tempfile.TemporaryDirectory() as td:
            dest = Path(td)

            def _fake_get_ok(url, *, stream_file=None, progress_cb=None, cancel_event=None, **_kw):
                mid = len(zip_bytes) // 2
                stream_file.write(zip_bytes[:mid])
                if progress_cb:
                    progress_cb(mid, len(zip_bytes))
                stream_file.write(zip_bytes[mid:])
                if progress_cb:
                    progress_cb(len(zip_bytes), len(zip_bytes))
                return 200, {"content-length": str(len(zip_bytes))}, b""

            prog_events: list[tuple[int, int]] = []
            with patch.object(updater, "_http_get", side_effect=_fake_get_ok):
                out = updater.download_asset(asset, dest, progress_cb=lambda d, t: prog_events.append((d, t)))
            self.assertEqual(out, dest / asset.name)
            self.assertEqual(out.read_bytes(), zip_bytes)
            self.assertGreaterEqual(len(prog_events), 2)
            self.assertFalse(list(dest.glob("*.part")))

            # 大小不匹配
            bad_size_asset = updater.ReleaseAsset(
                name=asset.name, download_url=asset.download_url, size=len(zip_bytes) + 10, sha256=sha_hex
            )
            with patch.object(updater, "_http_get", side_effect=_fake_get_ok):
                with self.assertRaises(updater.UpdateError):
                    updater.download_asset(bad_size_asset, dest)
            self.assertFalse(list(dest.glob("*.part")))

            # SHA-256 不匹配
            bad_sha_asset = updater.ReleaseAsset(
                name=asset.name, download_url=asset.download_url, size=len(zip_bytes), sha256="0" * 64
            )
            with patch.object(updater, "_http_get", side_effect=_fake_get_ok):
                with self.assertRaises(updater.UpdateError):
                    updater.download_asset(bad_sha_asset, dest)
            self.assertFalse(list(dest.glob("*.part")))

            # 无效 MZ 头
            bad_exe = updater.ReleaseAsset(
                name="ORCA-View-v1.0.6-win64-setup.exe",
                download_url="https://github.com/supereigen/OrcaView/releases/download/v1.0.6/ORCA-View-v1.0.6-win64-setup.exe",
                size=5,
                sha256="",
            )
            def _fake_bad_exe(url, *, stream_file=None, **_kw):
                stream_file.write(b"NOTMZ")
                return 200, {}, b""
            with patch.object(updater, "_http_get", side_effect=_fake_bad_exe):
                with self.assertRaises(updater.UpdateError):
                    updater.download_asset(bad_exe, dest)
            self.assertFalse(list(dest.glob("*.part")))

            # 取消下载清理临时文件
            evt = threading.Event()
            evt.set()
            def _fake_cancel(url, *, stream_file=None, cancel_event=None, **_kw):
                if cancel_event and cancel_event.is_set():
                    raise updater.UpdateError("cancelled")
                return 200, {}, b""
            with patch.object(updater, "_http_get", side_effect=_fake_cancel):
                with self.assertRaises(updater.UpdateError):
                    updater.download_asset(asset, dest, cancel_event=evt)
            self.assertFalse(list(dest.glob("*.part")))

    @unittest.skipUnless(os.name == "nt", "Windows portable updater")
    def test_installed_in_place_refreshes_receipt_and_preserves_extras(self):
        from core.installed_files import write_uninstaller
        from core import settings
        import json
        with tempfile.TemporaryDirectory() as name, patch.dict(os.environ, LOCALAPPDATA=name):
            root = Path(name)
            app = root / "installed"
            (app / "_internal").mkdir(parents=True)
            exe = app / "ORCA-View.exe"
            exe.write_bytes(b"old")
            (app / "ov.cmd").write_bytes(b"launch")
            (app / "_internal/old").write_bytes(b"old")
            folder = root / "data"
            write_uninstaller(folder, app, exe, app / "_internal", created=True)
            (app / "_internal/user.dat").write_bytes(b"mine")
            archive = root / "portable.zip"
            with zipfile.ZipFile(archive, "w") as z:
                z.write(Path(os.environ["SystemRoot"]) / "System32/hostname.exe", "app/ORCA-View.exe")
                z.writestr("app/_internal/new", b"new")
                z.writestr("app/" + updater._PORTABLE_README_NAME, b"portable")
            with patch.object(settings, "data_root", return_value=str(folder)):
                pending = updater.begin_portable_update(archive, app_dir=app, current_pid=99999999)
                pending.apply()
                self.assertEqual(pending.process.wait(timeout=15), 0, pending.log_path.read_bytes())
            self.assertEqual(updater.detect_install_mode(app, frozen=True), "installed")
            self.assertEqual((app / "ov.cmd").read_bytes(), b"launch")
            self.assertEqual((app / "_internal/user.dat").read_bytes(), b"mine")
            self.assertFalse((app / updater._PORTABLE_README_NAME).exists())
            text = (folder / "uninstall_orcaview.ps1").read_text("utf-8-sig")
            data = json.loads(text.split("$data = @'\n")[1].split("\n'@")[0])
            files = {f["path"]: f["hash"] for f in data["files"]}
            self.assertNotIn(str(Path("_internal/user.dat")), files)
            self.assertEqual(files["ORCA-View.exe"], hashlib.sha256(exe.read_bytes()).hexdigest())

    @unittest.skipUnless(os.name == "nt", "Windows portable updater")
    def test_hidden_updater_handshake_long_paths_and_cancel(self):
        with tempfile.TemporaryDirectory() as td, patch.dict(os.environ, LOCALAPPDATA=td):
            root = Path(td).resolve()
            app = root / ("旧版 [test] O'Brien " + "x" * max(0, 107 - len(str(root))))
            (app / "_internal").mkdir(parents=True)
            (app / "ORCA-View.exe").write_bytes(b"original")
            (app / "own.xyz").write_bytes(b"preserve")
            # The former backup/staged/Copy-Item path was longer than MAX_PATH.
            deep = "_internal/numpy-2.5.5.dist-info/licenses/numpy/_core/src/npysort/x86-simd-sort/LICENSE.md"
            self.assertGreater(len(str(app / "_old_update_12345_portable_stage_12345678/staged" / deep)), 259)
            archive = root / "portable.zip"
            with zipfile.ZipFile(archive, "w") as z:
                z.write(Path(os.environ["SystemRoot"]) / "System32/hostname.exe", "app/ORCA-View.exe")
                z.writestr("app/" + deep, b"license")
                z.writestr("app/_internal/VERSION", b"new")
                z.writestr("app/own.xyz", b"ignore")

            pending = updater.begin_portable_update(archive, app_dir=app)
            self.assertIsNone(pending.process.poll())
            self.assertEqual((app / "ORCA-View.exe").read_bytes(), b"original")
            pending.cancel()
            self.assertEqual(pending.process.wait(timeout=15), 0)
            self.assertFalse(list(app.glob(".ov-*")))
            self.assertEqual((app / "ORCA-View.exe").read_bytes(), b"original")

            pending = updater.begin_portable_update(archive, app_dir=app, current_pid=99999999)
            pending.apply()
            self.assertEqual(pending.process.wait(timeout=15), 0, pending.log_path.read_bytes())
            self.assertIn("Update complete.", pending.log_path.read_text(encoding="utf-8"))
            self.assertEqual((app / deep).read_bytes(), b"license")
            self.assertEqual((app / "_internal/VERSION").read_bytes(), b"new")
            self.assertEqual((app / "own.xyz").read_bytes(), b"preserve")
            self.assertFalse(list(app.glob(".ov-*")))

    @unittest.skipUnless(os.name == "nt", "Windows portable updater")
    def test_zero_exit_before_readiness_is_an_error(self):
        with tempfile.TemporaryDirectory() as td, patch.dict(os.environ, LOCALAPPDATA=td):
            root = Path(td).resolve()
            archive = root / "portable.zip"
            (root / "ORCA-View.exe").write_bytes(b"old")
            archive.write_bytes(_make_zip_bytes({"ORCA-View.exe": b"new", "_internal/VERSION": b"new"}))
            with patch("core.updater.subprocess.Popen") as launch:
                launch.return_value.poll.return_value = 0
                with self.assertRaises(updater.UpdateError) as failure:
                    updater.begin_portable_update(archive, app_dir=root)
            self.assertFalse(launch.call_args.kwargs["creationflags"] & subprocess.DETACHED_PROCESS)
            log = next((root / "OrcaView/updates").glob("*.log"))
            self.assertIn(log.name, str(failure.exception))
            self.assertIn(b"Exit code: 0", log.read_bytes())
            self.assertEqual((root / "ORCA-View.exe").read_bytes(), b"old")
            self.assertFalse(list(root.glob(".ov-*")))

    @unittest.skipUnless(os.name == "nt", "PowerShell rollback")
    def test_partial_upgrade_restores_all_old_files(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            app = root / "旧版 [test]"
            (app / "_internal").mkdir(parents=True)
            (app / "_internal" / "VERSION").write_bytes(b"old")
            (app / "ORCA-View.exe").write_bytes(b"old-exe")
            (app / "user.xyz").write_bytes(b"keep")
            zip_path = root / "test.zip"
            zip_path.write_bytes(_make_zip_bytes({
                "ORCA-View.exe": b"new-exe", "_internal/VERSION": b"new", "user.xyz": b"unsafe",
            }))
            script = updater.prepare_portable_update_script(
                zip_path, app, current_pid=99999999, staging_dir=root / "stage")
            body = script.read_text(encoding="utf-8-sig")
            injection = "if ($n -eq '_internal') { throw 'Injected failure' }"
            script.write_text(body.replace("Move-Item -LiteralPath $next -Destination $cur", injection +
                              "\n        Move-Item -LiteralPath $next -Destination $cur"), encoding="utf-8-sig")
            result = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                                     "-File", str(script)], capture_output=True, timeout=20)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(b"Injected failure", result.stderr)
            self.assertEqual((app / "ORCA-View.exe").read_bytes(), b"old-exe")
            self.assertEqual((app / "_internal" / "VERSION").read_bytes(), b"old")
            self.assertEqual((app / "user.xyz").read_bytes(), b"keep")

    def test_prepare_portable_update_script_and_zip_slip_guard(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            app_dir = root / "app"
            (app_dir / "_internal").mkdir(parents=True)
            (app_dir / "ORCA-View.exe").write_bytes(b"OLD")

            zip_path = root / "update.zip"
            zip_path.write_bytes(
                _make_zip_bytes({
                    "ORCA-View-v1.0.6-win64-portable/ORCA-View.exe": b"NEW_EXE",
                    "ORCA-View-v1.0.6-win64-portable/_internal/VERSION": b"1.0.6\n",
                    f"ORCA-View-v1.0.6-win64-portable/{updater._PORTABLE_README_NAME}": b"README",
                })
            )
            script = updater.prepare_portable_update_script(
                zip_path, app_dir, current_pid=999999, staging_dir=root / "staging"
            )
            self.assertTrue(script.is_file())
            txt = script.read_text(encoding="utf-8-sig")
            self.assertIn("$targetPid = 999999", txt)
            self.assertIn("ORCA-View.exe", txt)
            self.assertNotIn("Copy-Item", txt)
            self.assertTrue(next(app_dir.glob(".ov-*/new/ORCA-View.exe")).is_file())

            bad_zip = root / "evil.zip"
            bad_zip.write_bytes(_make_zip_bytes({"../escape.txt": b"boom"}))
            with self.assertRaises(updater.UpdateError):
                updater.prepare_portable_update_script(
                    bad_zip, app_dir, current_pid=999999, staging_dir=root / "staging_bad"
                )


if __name__ == "__main__":
    unittest.main()
