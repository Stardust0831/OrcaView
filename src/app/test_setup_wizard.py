# -*- coding: utf-8 -*-
"""app.test_setup_wizard —— 交互式安装向导（滚动协议解锁 + 开源确认选择题 + 可跳过 ORCA + 文件关联）单测。"""
from __future__ import annotations

import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from PySide6.QtWidgets import QApplication


@unittest.skipUnless(
    os.name == "nt",
    "Windows 安装向导（PowerShell / winreg / Program Files 路径）；"
    "Linux 发行包改用 linux-build/setup.sh + install.sh，不加载本向导",
)
class SetupWizardTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._app = QApplication.instance() or QApplication([])

    def setUp(self):
        from core import settings
        self.temp = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.enterContext(mock.patch.dict(os.environ, LOCALAPPDATA=str(self.temp / "local"),
                                         USERPROFILE=str(self.temp / "user"), APPDATA=str(self.temp / "roaming")))
        self.enterContext(mock.patch.object(settings, "_PATH", None))

    def test_skipping_setup_keeps_late_directory_probes_from_refilling_fields(self):
        from app.setup_wizard import SetupWizard
        with mock.patch("app.setup_wizard.run_in_background") as run:
            wizard = SetupWizard()
            self.addCleanup(wizard.close)
            wizard._go_to(2)
            local = run.call_args.kwargs["on_done"]
            wizard._auto_detect_wsl_orca()
            wsl = run.call_args.kwargs["on_done"]
            wizard._on_skip_orca()
            local("fake", None)
            wsl("/opt/fake", None)
            self.assertEqual(wizard.edit_orca_dir.text(), "")
            self.assertEqual(wizard.edit_wsl_orca_dir.text(), "")

    @unittest.skipUnless(os.name == "nt", "Windows shell integration")
    def test_isolated_setup_copy_script_shortcuts_and_registry_contract(self):
        """Run the actual worker in a temp profile with an in-memory registry and no elevation."""
        import contextlib
        import subprocess
        import sys
        from app import setup_wizard as setup
        from core import settings
        payload = self.temp / "payload"
        internal = payload / "_internal"
        internal.mkdir(parents=True)
        (internal / "resource.bin").write_bytes(b"test")
        (payload / "ORCA-View.exe").write_bytes(b"test")
        target = self.temp / "application space"
        wizard = setup.SetupWizard(str(payload))
        self.addCleanup(wizard.close)
        wizard.edit_install_dir.setText(str(target))
        wizard.chk_desktop.setChecked(True)
        wizard.chk_startmenu.setChecked(True)
        wizard.chk_add_path.setChecked(True)
        for ext, cb in wizard._assoc_checks.items():
            cb.setChecked(ext == ".xyz")
        records = {}
        registry = mock.Mock()
        registry.CreateKey.side_effect = lambda root, path: contextlib.nullcontext(path)
        registry.QueryValueEx.return_value = (r"C:\Existing", 2)
        registry.SetValueEx.side_effect = lambda key, name, _, kind, data: records.update({(key, name): data})

        def run_copy(script):
            self.assertIn(str(target), script.read_text(encoding="utf-8-sig"))
            return subprocess.run(["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                                   "-File", str(script)], capture_output=True, timeout=30,
                                  creationflags=subprocess.CREATE_NO_WINDOW).returncode

        with (mock.patch.dict(sys.modules, winreg=registry),
              mock.patch("ctypes.WinDLL"),
              mock.patch.object(setup, "threading") as threads,
              mock.patch.object(setup, "_dir_is_writable", return_value=False),
              mock.patch.object(setup, "_run_elevated_powershell", side_effect=run_copy) as copy):
            wizard._start_install()
            threads.Thread.call_args.kwargs["target"]()
            copy.assert_called_once()
        exe = target / "ORCA-View.exe"
        self.assertEqual(wizard._installed_exe, str(exe), wizard.lbl_prog_status.text())
        self.assertEqual((target / "_internal/resource.bin").read_bytes(), b"test")
        self.assertEqual(records[(r"Software\Classes\.xyz", "")], setup._PROG_ID)
        self.assertEqual(records[(rf"Software\Classes\{setup._PROG_ID}\shell\open\command", "")],
                         f'"{exe}" "%1"')
        self.assertEqual(records[("Environment", "Path")], "C:\\Existing;" + str(target))
        key = r"Software\Microsoft\Windows\CurrentVersion\Uninstall\ORCAView"
        self.assertEqual(records[(key, "InstallLocation")], str(target))
        uninstaller = Path(settings.data_root()) / "uninstall_orcaview.ps1"
        self.assertIn(str(uninstaller), records[(key, "UninstallString")])
        links = list(self.temp.rglob("*.lnk"))
        self.assertEqual(len(links), 2)
        for link in links:
            shortcut = setup._ps_quote(str(link))
            check = (f"$s = (New-Object -ComObject WScript.Shell).CreateShortcut({shortcut});"
                     f"if ($s.TargetPath -ne {setup._ps_quote(str(exe))}) {{exit 1}}")
            subprocess.run(["powershell.exe", "-NoProfile", "-Command", check], timeout=20,
                           check=True, creationflags=subprocess.CREATE_NO_WINDOW)
        subprocess.run(["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                        "-File", str(uninstaller), "-FilesOnly"], timeout=30, check=True,
                       creationflags=subprocess.CREATE_NO_WINDOW)
        self.assertFalse(target.exists())

    def test_agreement_scroll_and_quiz_gate_and_oobe_flow(self):
        from app.setup_wizard import SUPPORTED_FILE_ASSOCS, SetupWizard, default_install_dir
        from app.splash import EMAIL_GUAN, EMAIL_HAN, LEGAL_AGREEMENT_TEXT

        self.assertIn("Mengyang Han", LEGAL_AGREEMENT_TEXT)
        self.assertIn("Haozong Guan", LEGAL_AGREEMENT_TEXT)
        self.assertNotIn("MengYang", LEGAL_AGREEMENT_TEXT)
        self.assertIn(EMAIL_HAN, LEGAL_AGREEMENT_TEXT)
        self.assertIn(EMAIL_GUAN, LEGAL_AGREEMENT_TEXT)
        self.assertIn("侵权", LEGAL_AGREEMENT_TEXT)

        wiz = SetupWizard()
        self.addCleanup(wiz.close)
        self.assertTrue(hasattr(wiz, 'ssh_editor'))
        self.assertFalse(hasattr(wiz, 'edit_nbo_path'))

        # 第 1 页：初始时「下一步」禁用、协议勾选框在未滚到底前禁用
        self.assertEqual(wiz.stack.currentIndex(), 0)
        self.assertFalse(wiz.btn_next.isEnabled())
        self.assertFalse(wiz.chk_agree.isEnabled())

        # 滚到底部解锁勾选框，但未答对确认题前仍不允许进入下一步
        sb = wiz.txt_legal.verticalScrollBar()
        wiz._on_legal_scrolled(max(0, sb.maximum()))
        self.assertTrue(wiz.chk_agree.isEnabled())
        wiz.chk_agree.setChecked(True)
        self.assertFalse(wiz.btn_next.isEnabled())

        # 选错（“是，官方程序”）仍禁用并提示错误
        wiz.rb_quiz_yes.setChecked(True)
        self.assertFalse(wiz.btn_next.isEnabled())
        self.assertIn("不正确", wiz.lbl_quiz_feedback.text())

        # 选对（“否，第三方免费开源程序”）解锁下一步
        wiz.rb_quiz_no.setChecked(True)
        self.assertTrue(wiz.btn_next.isEnabled())

        # 第 2 页：默认安装路径位于 Program Files\ORCA View
        wiz._on_next()
        self.assertEqual(wiz.stack.currentIndex(), 1)
        self.assertEqual(wiz.edit_install_dir.text(), default_install_dir())
        self.assertIn("Program", wiz.edit_install_dir.text())

        # 第 3 页：ORCA 路径支持「暂时跳过」（类 Win11 初始化）
        wiz._on_next()
        self.assertEqual(wiz.stack.currentIndex(), 2)
        self.assertFalse(wiz.btn_skip.isHidden())
        wiz.edit_orca_dir.setText(r"C:\FakeORCA")
        wiz._on_skip_orca()
        self.assertEqual(wiz.stack.currentIndex(), 3)
        self.assertEqual(wiz.edit_orca_dir.text(), "")

        # 第 4 页：完整列出支持的文件扩展名（含 .out / .inp / .com / .log / .xyz / .molden / .cube / .gbw / .hess）
        exts = set(wiz.selected_extensions())
        for expected in (".out", ".inp", ".xyz", ".molden", ".cube", ".gbw", ".hess", ".com", ".log"):
            self.assertIn(expected, exts)
        self.assertGreaterEqual(len(SUPPORTED_FILE_ASSOCS), 12)

        wiz._set_assoc_preset("none")
        self.assertEqual(wiz.selected_extensions(), [])
        wiz._set_assoc_preset("all")
        self.assertEqual(len(wiz.selected_extensions()), len(SUPPORTED_FILE_ASSOCS))

    @unittest.skipUnless(os.name == "nt", "Windows installer")
    def test_install_and_remove_only_unmodified_payload(self):
        import subprocess
        from app.installed_files import write_uninstaller
        from app.setup_wizard import _copy_payload_files
        for flat in (True, False):
            with self.subTest(flat=flat), tempfile.TemporaryDirectory() as td:
                root = Path(td).resolve()
                src = root / "payload"
                internal = src if flat else src / "_internal"
                (internal / "vendor").mkdir(parents=True)
                (internal / "vendor" / "example.bin").write_bytes(b"runtime")
                (src / "LICENSE").write_bytes(b"notice")
                exe = src / "ORCA-View.exe"
                exe.write_bytes(b"launcher" if flat else b"application")
                if flat:
                    (src / "_install_main.exe").write_bytes(b"application")
                target = root / "本地 [test] & user's app"
                if not flat:
                    (target / "_internal").mkdir(parents=True)
                    (target / "_internal" / "existing.out").write_bytes(b"old")
                self.assertTrue(target.resolve().is_relative_to(root))
                _copy_payload_files(exe, internal, target)
                self.assertEqual((target / exe.name).read_bytes(), b"application")
                script = root / "config" / "uninstall_orcaview.ps1"
                command = write_uninstaller(script.parent, target, exe, internal, created=flat)
                self.assertIn(str(script), command)
                if not flat:
                    (target / "user.xyz").write_bytes(b"new")
                    (target / "LICENSE").write_bytes(b"modified")
                result = subprocess.run(
                    ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                     "-File", str(script), "-FilesOnly"], timeout=30, capture_output=True,
                    creationflags=subprocess.CREATE_NO_WINDOW)
                self.assertEqual(result.returncode, 0, result.stderr.decode("oem", errors="replace"))
                if flat:
                    self.assertFalse(target.exists())
                else:
                    self.assertFalse((target / exe.name).exists())
                    self.assertFalse((target / "_internal" / "vendor").exists())
                    self.assertEqual((target / "_internal" / "existing.out").read_bytes(), b"old")
                    self.assertEqual((target / "user.xyz").read_bytes(), b"new")
                    self.assertEqual((target / "LICENSE").read_bytes(), b"modified")

    def test_pack_setup_zip_contains_setup_exe_and_payload(self):
        import zipfile
        import sys
        tools_rel = Path(__file__).resolve().parents[2] / "tools" / "release"
        if str(tools_rel) not in sys.path:
            sys.path.insert(0, str(tools_rel))
        from pack_sfx import pack_setup_zip

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            bdir = root / "build"
            (bdir / "_internal").mkdir(parents=True)
            (bdir / "ORCA-View.exe").write_bytes(b"MZ_APP")
            (bdir / "_internal" / "ov_iso.dll").write_bytes(b"DLL")
            (bdir / "LICENSE").write_text("MIT", encoding="utf-8")
            setup_exe = root / "ORCA-View-Setup.exe"
            setup_exe.write_bytes(b"MZ_SETUP")
            out_zip = root / "ORCA-View-v1.0.1-win64-setup.zip"

            info = pack_setup_zip(bdir, setup_exe, out_zip, root_folder="ORCA-View-v1.0.1-Setup")
            self.assertGreaterEqual(info["file_count"], 4)
            with zipfile.ZipFile(out_zip, "r") as zf:
                names = set(zf.namelist())
                self.assertIn("ORCA-View-v1.0.1-Setup/ORCA-View-Setup.exe", names)
                self.assertIn("ORCA-View-v1.0.1-Setup/_payload/ORCA-View.exe", names)
                self.assertIn("ORCA-View-v1.0.1-Setup/_payload/_internal/ov_iso.dll", names)


if __name__ == "__main__":
    unittest.main()
