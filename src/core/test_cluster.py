"""Offline scheduler fixtures. Never contact a real login node or batch system."""
import json
import re
import sys
import unittest
from dataclasses import replace
from unittest.mock import patch

from core.cluster import Cluster, SSHError, SSHProfile, _exchange, submitted_id, submit_input
from core.cluster_jobs import Job, fetch_jobs, merge_jobs, parse_jobs
from core.orca_scheduler import resource_peaks


class ClusterTests(unittest.TestCase):
    def setUp(self):
        self.p = SSHProfile("example.invalid", "tester")
        self.c = replace(Cluster.preset(self.p, "Slurm"), orca="/opt/ORCA suite/orca", queue="cpu")

    def test_roundtrip_and_endpoint_binding(self):
        self.assertEqual(Cluster.load(self.p, self.c.payload()), self.c)
        self.assertFalse(Cluster.load(replace(self.p, user="new"), self.c.payload()).kind)
        self.assertFalse(Cluster.load(replace(self.p, port=2222), self.c.payload()).kind)
        self.assertFalse(Cluster.load(replace(self.p, host="other.invalid"), self.c.payload()).kind)
        with self.assertRaises(SSHError):
            replace(self.c, query="secret=redacted").payload()

    def test_submit_validation_is_separate_from_query(self):
        replace(self.c, orca="").validate()
        for args in (dict(kind=""), dict(orca="orca"), dict(queue="cpu\ninvalid"), dict(walltime="00:00:00"),
                     dict(submit="qsub"), dict(query=""), dict(script="#!/bin/sh"),
                     dict(script=self.c.script + "{missing}")):
            with self.assertRaises(SSHError):
                replace(self.c, **args).validate(submit=True)

    def test_chain_peak_and_presets(self):
        data = "! HF PAL4\n%maxcore 3000\n$new_job\n%pal nprocs 8 end\n%maxcore 500\n"
        peaks = resource_peaks(data)
        self.assertEqual(peaks, (8, 3000, 12000))
        for kind in ("Slurm", "PBS", "LSF"):
            c = replace(Cluster.preset(self.p, kind), orca="/opt/orca", queue="cpu")
            c.validate(submit=True)
            script, command = c.render("ov_orca_x", peaks)
            self.assertIn("16000", script)
            self.assertIn("cpu", script)
            self.assertIn("submit.sh", command)
            self.assertIn("/opt/orca job.inp > job.out", script)

    def test_submission_receipts(self):
        for kind, result, jid in [("Slurm", "53;cluster", "53"), ("Slurm", "Submitted batch job 23", "23"),
                                  ("PBS", "71.server", "71.server"), ("LSF", "Job <45> is submitted.", "45"),
                                  ("Custom", "run-123", "run-123")]:
            self.assertEqual(submitted_id(kind, result), jid)
        with self.assertRaises(SSHError):
            submitted_id("Slurm", "site warning 5")

    def test_staging_is_exclusive_and_input_is_literal(self):
        text = "! HF\n# $HOME ' sample\n$new_job\n! HF\n"

        def reply(profile, program):
            tag = re.search(r"OV_DIR_\w+", program)[0]
            self.assertIn("cat > job.inp <<'OV_EOF_", program)
            self.assertIn("umask 077", program)
            self.assertIn("mkdir ov_orca_", program)
            self.assertIn(text, program)
            self.assertIn("'/opt/ORCA suite/orca'", program)
            self.assertNotIn("bad;name", program)
            return tag + "\n/base/work\n321\n"

        with patch("core.cluster.execute", side_effect=reply):
            job = submit_input(self.c, text, "bad;name")
        self.assertEqual((job.id, job.output), ("321", "/base/work/job.out"))
        with patch("core.cluster.execute", return_value="") as send, self.assertRaises(SSHError):
            submit_input(self.c, text, "sample")
        send.assert_called_once()

    def test_output_is_bounded_during_read(self):
        result = _exchange([sys.executable, "-c", "import sys; print(sys.stdin.read())"], b"ok")
        self.assertEqual(result.stdout.strip(), b"ok")
        with self.assertRaises(SSHError):
            _exchange([sys.executable, "-c", "print('x'*200000)"], b"", limit=256)

    def test_slurm_filter_and_partial_records(self):
        raw = ("1|RUNNING|other|/data|/bin/other|n04\n"
               "2|PENDING|ov_orca_x|/data|/data/job.sh|Priority\n"
               "3|RUNNING|test|/dir|/opt/bin/orca job.inp|node\n"
               "4|RUNNING|orca|/a|b|run|n2\n"
               "5|RUNNING|orcastra|/dir|orca_tool|node")
        warnings = []
        jobs = parse_jobs(self.c, raw, warnings=warnings)
        self.assertEqual(set(jobs), {"2", "3"})
        self.assertTrue(warnings)
        self.assertEqual(jobs["2"].output, "/data/job.out")
        self.assertEqual(jobs["2"].reason, "Priority")
        self.assertEqual(parse_jobs(replace(self.c, pattern="oth*", output="{job_name}.out"),
                                    raw)["1"].output, "/data/other.out")

    def test_account_scope_deduplicates_without_promoting_unmatched_jobs(self):
        def reply(profile, program):
            tag = re.search(r"OV_\w+", program)[0]
            return (f"banner\r\n{tag}\r\n"
                    "25_[1-4,6%2]|PENDING|opt|/work/orca611/demo|/bin/run.sh|Priority\r\n"
                    "27|RUNNING|water|/work/generic|/bin/run.sh|n1\r\n"
                    "28|RUNNING|other|/work/other|/bin/other.sh|n2\r\n"
                    "29|RUNNING|plain|/work/test|/opt/orca6.1 job.inp|n5\r\n"
                    f"{tag}\r\n27|PENDING|water|/work/generic|0:0\r\n"
                    "30|TIMEOUT|orca6-opt|/work/job|0:15\r\n"
                    "31|COMPLETED|sample|/work/model|0:0\r\n")
        with patch("core.cluster_jobs.execute", side_effect=reply) as run:
            records, warning = fetch_jobs(self.c, include_all=True)
            run.assert_called_once()
            recognized, _ = fetch_jobs(self.c)
        self.assertFalse(warning)
        self.assertEqual(len(records), 6)
        self.assertEqual(records["27"].state, "RUNNING")
        self.assertFalse(records["27"].historical)
        self.assertTrue(records["31"].historical)
        self.assertFalse(records["28"].match)
        self.assertEqual(set(recognized), {"25_[1-4,6%2]", "29", "30"})
        self.assertEqual(recognized["25_[1-4,6%2]"].match, "directory")
        self.assertEqual(recognized["30"].state, "TIMEOUT")

    def test_generic_jobs_do_not_disappear_or_change_scope(self):
        raw = ("7|RUNNING|plain|/a/orcastra|/bin/other|n04\n"
               "8|RUNNING|sim|/a|/bin/other|n01\n")
        self.assertFalse(parse_jobs(self.c, raw))
        self.assertEqual(set(parse_jobs(self.c, raw, include_all=True)), {"7", "8"})
        self.assertEqual(set(parse_jobs(self.c, raw, known={"7"})), {"7"})
        filtered = parse_jobs(replace(self.c, pattern="si*"), raw)
        self.assertEqual(filtered["8"].match, "pattern")

    def test_pbs_and_lsf_exit_code(self):
        raw = json.dumps({"Jobs": {"2.server": {"Job_Name": "ORCA", "job_state": "F",
                        "Output_Path": "node:/calc/x.out", "Exit_status": 137}}})
        job = parse_jobs(Cluster.preset(self.p, "PBS"), raw)["2.server"]
        self.assertEqual((job.state, job.code, job.output), ("FAILED", "137", "/calc/x.out"))
        raw = "6|EXIT|ov_orca_sample|/work|submit.sh|23|output.log"
        job = parse_jobs(Cluster.preset(self.p, "LSF"), raw)["6"]
        self.assertEqual((job.state, job.output), ("FAILED", "/work/job.out"))
        job = parse_jobs(Cluster.preset(self.p, "LSF"), raw + "|TERM_RUNLIMIT")["6"]
        self.assertEqual(job.state, "TIMEOUT")

    def test_custom_history_and_missing(self):
        c = Cluster.preset(self.p, "Custom")
        raw = "7|TIMEOUT|orca|/work|orca|9|x.out|limit\n8|DONE|orca|/work|orca|2\n9|UNKNOWN|orca"
        jobs = parse_jobs(c, raw)
        self.assertEqual(jobs["7"].output, "/work/x.out")
        self.assertEqual(jobs["8"].state, "FAILED")
        jobs["10"] = Job("10", "RUNNING", "orca")
        gone = merge_jobs(jobs, {})
        self.assertEqual(gone["10"].state, "UNKNOWN")
        self.assertEqual(gone["7"].state, "TIMEOUT")

    def test_accounting_precedence_and_partial_outage(self):
        for failure in (True, False):
            def reply(profile, program):
                tag = re.search(r"OV_\w+", program)[0]
                return (f"{tag}\n17|RUNNING|orca|/dir|/bin/orca|node\n{tag}\n" +
                        (tag + "_FAILED" if failure else "17|PENDING|orca|/dir|0:0\n18|OUT_OF_MEMORY|orca|/dir|0:9"))
            with patch("core.cluster_jobs.execute", side_effect=reply):
                jobs, warning = fetch_jobs(self.c)
            self.assertEqual(jobs["17"].state, "RUNNING")
            self.assertEqual(bool(warning), failure)
            if not failure:
                self.assertEqual(jobs["18"].state, "OUT_OF_MEMORY")
