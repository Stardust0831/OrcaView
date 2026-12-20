"""Synthetic GBW stand-ins; neither ORCA nor a live cluster is required."""
from contextlib import nullcontext
from dataclasses import replace
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from core import wave, wave_remote as remote
from core.cancellation import cancellation_scope
from core.cluster import Cluster
from core.ssh_monitor import SSHProfile
from core.wave_conversion import convert

SAMPLE = b"""[Molden Format]
[Atoms] Angs
H 1 1 0.0 0.0 0.0
[GTO]
1 0
s 1 1.0
 1.0 1.0
[MO]
 Sym= A
 Ene= -0.5
 Spin= Alpha
 Occup= 1
 1 1.0
"""


class LocalTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.source = self.root / "测试 file [1] O'Brien.gbw"
        self.source.write_bytes(b"wave")
        self.req = wave.Request(str(self.source), wave.Tool(path="synthetic", timeout=3))
        self.cache = self.root / "cache"

    def call(self, code, *, req=None, report=lambda *_: None):
        with patch.object(wave, "command", return_value=[sys.executable, "-c", code]) as cmd:
            output = convert(req or self.req, report, root=self.cache)
        self.calls = cmd.call_count
        return output

    def produce(self, content=SAMPLE, **kw):
        return self.call(f"open('input.molden.input','wb').write({content!r})", **kw)

    def test_conversion_revision_cache_and_stale_sibling(self):
        old = self.source.with_suffix(".molden.input")
        old.write_bytes(b"old")
        trace = []
        result = self.produce(report=lambda *r: trace.append(r[1]))
        self.assertTrue(result.ok, result)
        self.assertIsNotNone(result.parsed)
        self.assertEqual(trace, sorted(trace))
        self.assertLess(max(trace), 100)
        self.assertEqual(old.read_bytes(), b"old")
        cached = self.call("exit(2)")
        self.assertTrue(cached.cached)
        self.assertEqual(self.calls, 0)
        self.assertEqual(cached.path, result.path)
        stamp = self.source.stat().st_mtime_ns
        self.source.write_bytes(b"edit")
        os.utime(self.source, ns=(stamp, stamp))
        self.assertEqual(self.call("pass").category, "invalid")
        self.assertTrue(Path(result.path).is_file())
        self.assertEqual(self.produce(b"").category, "invalid")
        self.assertEqual(self.produce(SAMPLE[:-7]).category, "invalid")
        self.assertEqual(self.produce(SAMPLE.replace(b"s 1 ", b"h 1 ")).category, "unsupported")
        changed = replace(self.req, tool=replace(self.req.tool, version="7.0"))
        self.assertFalse(self.produce(req=changed).cached)

    def test_untrusted_tool_output_and_timeout(self):
        bad = self.call("print('version mismatch account@host /private/file');exit(7)")
        self.assertEqual((bad.category, bad.code), ("version", 7))
        self.assertNotIn("private", bad.detail)
        self.assertNotIn("@", bad.detail)
        self.assertEqual(self.call("open('input.molden.input','wb').write(b'old');exit(3)").category, "exit")
        self.assertEqual(self.call("import time;time.sleep(2)", req=replace(
            self.req, tool=replace(self.req.tool, timeout=1))).category, "timeout")
        cancelled = iter((False, True, False))
        with cancellation_scope(lambda: next(cancelled)):
            self.assertEqual(self.produce().category, "cancelled")
        self.assertEqual(convert(self.req, root=self.cache).category, "missing")

    def test_exports_and_spaced_wsl_mapping(self):
        self.source.with_suffix(".out").write_text("Program Version 7.0.0")
        self.assertEqual(wave.calc_version(self.source), "7.0.0")
        self.assertEqual(wave.arguments(".qro", "molden"), ["input.qro", "input.molden.input", "-molden", "-anyorbs"])
        tool = wave.Tool(mode="wsl", distro="Ubuntu Test", path="/opt/own path/orca_2mkl")
        with patch("shutil.which", return_value="wsl.exe"):
            cmd = wave.command(tool, self.root / "some path", ["input", "-emolden"])
            self.assertEqual(cmd[-3:], [tool.path, "input", "-emolden"])
            self.assertIn(str(self.root / "some path"), cmd)
        self.req.save = str(self.root / "save copy.molden")
        self.assertTrue(self.produce().ok)
        self.assertEqual(Path(self.req.save).read_bytes(), SAMPLE)
        self.assertTrue(convert(wave.Request(self.req.save, existing=True), root=self.cache).ok)

    def test_explicit_default_and_detected_tool(self):
        tool = self.root / "orca_2mkl.exe"
        tool.write_bytes(b"mock")
        known = wave.Tool("known", path=str(tool), version="7.0.0")
        known = replace(known, verified=wave.tool_stamp(known))
        cfg = {"wave_tools": [known.payload(), wave.Tool("other", mode="ssh").payload()], "wave_default": "other"}
        with patch.object(wave.settings, "get", side_effect=cfg.get):
            self.assertEqual(wave.select_tool("7.0.0"), known)
            self.assertEqual(wave.select_tool("").name, "other")
            self.assertEqual(convert(wave.Request(str(self.source)), root=self.cache).category, "consent")
            tool.write_bytes(b"changed exe")
            self.assertEqual(wave.select_tool("7.0.0").name, "other")


class FakeIO:
    def __init__(self):
        self.data = {"/results/test.gbw": b"wave", "/results/test.molden": SAMPLE}
        self.uploads = 0

    def operation(self):
        return nullcontext(self)

    def open_output(self, path):
        return path, len(self.data[path]), 123

    def read(self, path, offset, length):
        return self.data[path][offset:offset+length]

    def close_handle(self, handle):
        pass

    def upload(self, folder, source, progress):
        self.data[folder+"/input.gbw"] = source.read_bytes()
        self.uploads += 1


class RemoteTests(unittest.TestCase):
    def setUp(self):
        self.io = FakeIO()
        self.cluster = Cluster.preset(SSHProfile("example.invalid", "test"), "Slurm")
        self.req = wave.Request("/results/test.gbw", wave.Tool(mode="ssh", path="/opt/o/orca_2mkl"),
                                remote=True, confirmed=True, cluster=self.cluster)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.submits = 0
        self.lost = False

    def execute(self, cluster, cmd):
        if "mkdir submitting" in cmd:
            self.submits += 1
            folder = cmd.splitlines()[0][6:]
            self.io.data[folder + "/input.molden.input"] = SAMPLE
            if self.lost:
                raise wave.Failure("ssh")
            return "Submitted batch job 712"
        if "if test -s finish" in cmd:
            return "DONE 0"
        if "for f in " in cmd:
            return "input.molden.input"
        return ""

    def call(self):
        with patch.object(remote, "channel", return_value=nullcontext(self.io)), \
                patch.object(remote, "_command", side_effect=self.execute):
            return convert(self.req, root=self.root)

    def test_remote_only_and_download_only(self):
        a = self.call()
        self.assertTrue(a.ok, a)
        self.assertEqual(self.submits, 1)
        self.assertEqual(self.io.uploads, 0)
        self.assertTrue(self.call().cached)
        self.req = replace(self.req, existing=True, source="/results/test.molden",
                           cluster=Cluster(self.cluster.profile))
        self.assertTrue(self.call().ok)
        self.assertEqual(self.submits, 1)
        self.assertEqual(self.io.uploads, 0)

    def test_decline_then_upload_and_recover_without_submit(self):
        source = self.root / "data.gbw"
        source.write_bytes(b"wave")
        self.req = replace(self.req, remote=False, confirmed=False, source=str(source))
        self.assertEqual(self.call().category, "consent")
        self.assertEqual((self.submits, self.io.uploads), (0, 0))
        self.req.confirmed = True
        self.lost = True
        self.assertEqual(self.call().category, "receipt")
        self.assertEqual((self.submits, self.io.uploads), (1, 1))
        self.lost = False
        answer = self.call()
        self.assertTrue(answer.ok, answer)
        self.assertEqual((self.submits, self.io.uploads), (1, 1))

    def test_monitored_site_does_not_run_another_sites_initialization(self):
        other = Cluster(SSHProfile("other.invalid", "test"))
        tools = [wave.Tool(name="other", mode="ssh", site="other", init="module load demo"),
                 wave.Tool(name="current", mode="ssh")]
        with patch.object(wave, "tools", return_value=tools), \
                patch.object(wave, "site_config", side_effect=lambda site: other if site else self.cluster):
            self.assertEqual(wave.for_site(self.cluster), [tools[1]])

    def test_scheduler_scripts_and_identity_confirmation(self):
        for kind in ("Slurm", "PBS", "LSF", "Custom"):
            cluster = Cluster.preset(self.cluster.profile, kind)
            if kind == "Custom":
                cluster = replace(cluster, query="list", submit="submit {script}")
            self.req.cluster = cluster
            run, script, submit = remote._scripts(self.req, "1"*32)
            self.assertIn("input -molden", run)
            self.assertIn("run.sh", script)
            self.assertIn("submit.sh", submit)
            self.assertNotIn(self.req.source, script+submit)
        self.req.cluster = self.cluster
        with patch.object(remote, "_job", return_value=None), patch.object(remote, "_command") as execute:
            with self.assertRaises(wave.Failure):
                remote.cancel_job(self.req, "99", self.root)
            execute.assert_not_called()

    def test_resume_checks_bytes_and_changed_file(self):
        part = self.root / "part"
        self.io.data["p"] = b"a"*wave.BLOCK + b"b"*100
        def cut(*args):
            raise wave.Failure("ssh")
        with self.assertRaises(wave.Failure):
            remote.download(self.io, "p", part, cut)
        self.assertEqual(part.stat().st_size, wave.BLOCK)
        part.write_bytes(b"stale")
        remote.download(self.io, "p", part, lambda *_: None)
        self.assertEqual(part.read_bytes(), self.io.data["p"])
        with self.assertRaises(wave.Failure):
            remote.download(self.io, "p", part, cut)
        self.io.data["p"] = SAMPLE
        remote.download(self.io, "p", part, lambda *_: None)
        self.assertEqual(part.read_bytes(), SAMPLE)


    def test_confirmed_cancel_rechecks_live_identity(self):
        from core.cluster_jobs import Job
        record = remote._record(self.req, self.root)
        nonce = "1"*32
        remote._write(record, dict(nonce=nonce, id="123"))
        with patch.object(remote, "fetch_jobs", return_value=({"123": Job("123", "RUNNING", "other")}, "")), \
                patch.object(remote, "_command") as run:
            with self.assertRaises(wave.Failure):
                remote.cancel_job(self.req, "123", self.root)
            run.assert_not_called()
        current = Job("123", "RUNNING", "ov_wave_" + nonce[:10])
        with patch.object(remote, "fetch_jobs", return_value=({"123": current}, "")), \
                patch.object(remote, "_command") as run:
            remote.cancel_job(self.req, "123", self.root)
            run.assert_called_once_with(self.cluster, "scancel 123")

    def test_separate_queue_timeout_and_transport_failure(self):
        from core.ssh_monitor import SSHError, _connection_error
        self.assertEqual(remote.ssh_failure(SSHError(_connection_error(b"Host key verification failed"))).category, "host")
        self.assertEqual(remote.ssh_failure(SSHError(_connection_error(b"Permission denied"))).category, "auth")
        self.req.tool = replace(self.req.tool, wait=1, timeout=40)
        with patch.object(remote, "_command", return_value="WAIT"), \
                patch.object(remote, "_job", return_value=None), \
                patch.object(remote.time, "monotonic", side_effect=[0, 2]):
            with self.assertRaises(wave.Failure) as failure:
                remote._wait(self.req, {"nonce":"1"*32, "id":"123"}, self.root/"receipt",
                             wave.Result(), lambda *_: None)
        self.assertEqual(failure.exception.category, "waiting")

    def test_tool_rejection_cannot_succeed(self):
        with patch.object(remote, "_command", return_value="OV_REJECTED"):
            with self.assertRaises(wave.Failure) as failure:
                remote._submit(self.req, self.root/"pending", {"nonce":"2"*32}, ("", "", ""))
            self.assertEqual(failure.exception.category, "rejected")
