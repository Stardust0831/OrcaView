from concurrent.futures import CancelledError
import unittest

from core.cancellation import cancellation_scope
from parsing.orca_out import _find_all


class ScanTests(unittest.TestCase):
    def test_overlapping_boundary_and_cancel(self):
        edge = 8 * 1024 * 1024
        data = b" " * (edge - 1) + b"aaaa"
        self.assertEqual(_find_all(data, b"aaa"), [edge - 1, edge])
        calls = iter([False, False, True])
        with self.assertRaises(CancelledError):
            with cancellation_scope(lambda: next(calls)):
                _find_all(data, b"absent")
