"""Protocol tests use in-memory packets. No live cluster or local keys required."""
from io import BytesIO
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import MagicMock, patch

from core.ssh_monitor import (
    FilePending, SFTP, SSHConfigurationError, SSHError, SSHProfile,
    _Packet, _command, _connection_error, _string, _uint, remote_path,
)


class TestProfile(unittest.TestCase):
    def test_persistence_whitelist(self):
        self.assertEqual(SSHProfile().payload(), {})
        p = SSHProfile.load({"host": "cluster.invalid", "user": "tester",
                             "port": "2200", "password": "not-for-settings", "secret": "private"})
        self.assertEqual(set(p.payload()), {"host", "user", "port", "key_path", "protect_copy"})
        self.assertNotIn(p.user, repr(p))
        self.assertNotIn("invalid", _connection_error(b"permission denied cluster.invalid"))

    def test_reject_invalid_metadata(self):
        for args in [("-o", "user"), ("bad\nhost", "u"), ("host", "-x"), ("host", "u", 0),
                     ("host", "u", 22, "not a file"), ("host", "u", 22, "//drive/test"),
                     ("host", "u", 22, "-----BEGIN PRIVATE KEY-----"),
                     ("host", "u", 22, "aaaaaa/xyz==")]:
            with self.subTest(args=args), self.assertRaises(SSHConfigurationError):
                SSHProfile(*args).payload()

    def test_key_validation_and_noninteractive_command(self):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder, "sample key.txt")
            p = SSHProfile("::1", "demo", 2210, str(file))
            p.payload()
            with self.assertRaises(SSHConfigurationError):
                p.validate()
            file.write_bytes(b"placeholder")
            p.validate()
            with patch("os.path.isfile", return_value=True), patch("shutil.which", return_value="ssh"):
                command = _command(p, p.key_path)
            self.assertIn("StrictHostKeyChecking=yes", command)
            self.assertIn("ForwardAgent=no", command)
            self.assertIn("BatchMode=yes", command)
            self.assertIn(str(file), command)
            self.assertEqual(command[-3:], ["-s", "::1", "sftp"])

    def test_path(self):
        self.assertEqual(remote_path("~/dir/a b.log", output=True), "dir/a b.log")
        self.assertEqual(remote_path("/data//a.out", output=True), "/data/a.out")
        for bad in ["", "x.exe", "file.out\nx.log", "a\x00b.out"]:
            with self.assertRaises(SSHError):
                remote_path(bad, output=True)


class TestSFTP(unittest.TestCase):
    def setUp(self):
        self.io = SFTP(SSHProfile("cluster.invalid", "tester"))

    def test_packet_bounds(self):
        with self.assertRaises(SSHError):
            _Packet(_uint(10) + b"a").string()
        self.io.proc = MagicMock(stdout=BytesIO(_uint(2**30)))
        with self.assertRaises(SSHError):
            self.io._receive()

    def test_request_order_and_partial_eof(self):
        self.io._send = lambda _: None
        self.io._response = MagicMock(side_effect=[
            (2, _Packet(_string(b"b"))), (1, _Packet(_string(b"a" * 32768))),
            (3, None)])
        self.assertEqual(self.io.read(b"handle", 60, 32770), b"a" * 32768 + b"b")
        self.io._response = MagicMock(return_value=(3, None))
        with self.assertRaises(SSHError):
            self.io.read(b"h", 0, 4)

    def test_opens_read_only(self):
        io = self.io
        io._call = MagicMock(side_effect=[_Packet(_string(b"id")),
                                         _Packet(_uint(1) + struct.pack(">Q", 512))])
        self.assertEqual(io.open_output("a b.out"), (_string(b"id"), 512, None))
        self.assertEqual(io._call.call_args_list[0].args, (3, _string("a b.out") + _uint(1) + _uint(0), 102))

    def test_missing_not_forbidden(self):
        io = self.io
        io._receive = MagicMock(return_value=_Packet(bytes([101]) + _uint(1) + _uint(2)))
        with self.assertRaises(FilePending):
            io._response(103)

    def test_deadline_during_launch_and_reconnect(self):
        io = self.io
        proc = MagicMock()
        proc.poll.return_value = None

        def launch():
            self.assertTrue(io._expired.wait(2))
            io.proc = proc

        io._connect = launch
        with self.assertRaises(SSHError):
            with io.operation(seconds=0.01):
                self.fail("expired operation must not start an SFTP request")
        proc.kill.assert_called()
        self.assertIsNone(io.proc)
        io.proc = MagicMock()
        with io.operation():
            self.assertFalse(io._expired.is_set())
        io.cancel()
        with self.assertRaises(SSHError):
            with io.operation():
                self.fail("cancelled")
