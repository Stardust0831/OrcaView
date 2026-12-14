"""Worker cancellation before dispatch, while executing, and after queuing results."""
from concurrent.futures import CancelledError, ThreadPoolExecutor
import unittest
from unittest.mock import Mock, patch

from core.cancellation import CancellationToken, capture_checkpoint, checkpoint, cancellation_scope
from core import tasks


class CancellationTests(unittest.TestCase):
    def test_scope_resets_after_cancel(self):
        token = CancellationToken()
        with self.assertRaises(CancelledError):
            with cancellation_scope(token.cancelled):
                check = capture_checkpoint()
                token.cancel()
                with ThreadPoolExecutor(max_workers=1) as pool:
                    pool.submit(check).result()
        checkpoint()

    def test_queued_and_returning_workers(self):
        token = CancellationToken()
        work, done = Mock(), Mock()
        with patch.object(tasks._POOL, "submit") as submit:
            tasks.run_in_background(work, on_done=done, token=token)
            token.cancel()
            submit.call_args.args[0]()
        work.assert_not_called()
        tasks._dispatch((1, None, done, None, token))
        done.assert_not_called()

    def test_cancel_during_job(self):
        token = CancellationToken()
        with patch.object(tasks._POOL, "submit", side_effect=lambda worker: worker()), \
                patch.object(tasks, "_BRIDGE") as bridge:
            tasks.run_in_background(token.cancel, on_done=Mock(), token=token)
            bridge.done.emit.assert_not_called()
