"""Process-wide admission control for optional GPU scratch allocations."""
from threading import RLock
from weakref import WeakKeyDictionary


class DeviceBudget:
    """Track logical bytes. Never block the GUI on a compute job or evict a live target."""

    def __init__(self, limit=512 << 20):
        self._limit = limit
        self._lock = RLock()
        self._sizes = WeakKeyDictionary()

    def constrain(self, limit):
        with self._lock:
            self._limit = min(self._limit, limit)

    @property
    def available(self):
        with self._lock:
            return max(0, self._limit - sum(self._sizes.values()))

    def claim(self, owner, size):
        with self._lock:
            if size < 0 or sum(self._sizes.values()) - self._sizes.get(owner, 0) + size > self._limit:
                return False
            self._sizes[owner] = size
            return True

    def release(self, owner):
        with self._lock:
            self._sizes.pop(owner, None)


scratch = DeviceBudget()
