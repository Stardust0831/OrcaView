"""Cooperative checkpoints shared by parsers, computational jobs and UI workers."""
from __future__ import annotations

from concurrent.futures import CancelledError
from contextlib import contextmanager
from contextvars import ContextVar
from threading import Event

_current = ContextVar("orca_cancelled", default=None)


def checkpoint() -> None:
    cancelled = _current.get()
    if cancelled is not None and cancelled():
        raise CancelledError()


def capture_checkpoint():
    """Propagate only the cancellation predicate to numeric worker threads."""
    cancelled = _current.get()

    def check():
        if cancelled is not None and cancelled():
            raise CancelledError()

    return check


@contextmanager
def cancellation_scope(cancelled):
    token = _current.set(cancelled)
    try:
        checkpoint()
        yield
        checkpoint()
    finally:
        _current.reset(token)


class CancellationToken:
    def __init__(self):
        self._event = Event()

    def cancel(self):
        self._event.set()

    def cancelled(self):
        return self._event.is_set()
