"""Bounded in-process reuse of immutable numerical inputs and computed arrays."""
from collections import OrderedDict
from hashlib import sha256
from threading import RLock

from core.cancellation import checkpoint


def digest(path):
    hasher = sha256()
    with open(path, "rb") as stream:
        while block := stream.read(1 << 20):
            checkpoint()
            hasher.update(block)
    return hasher.digest()


class FieldCache:
    def __init__(self, limit=192*1024**2):
        self.limit = limit
        self.bytes = 0
        self._items = OrderedDict()
        self._lock = RLock()

    def get(self, key):
        checkpoint()
        with self._lock:
            if key in self._items:
                self._items.move_to_end(key)
                return self._items[key][0]
        return None

    def put(self, key, value, size):
        checkpoint()
        cost = int(size) + 1024
        if cost > self.limit:
            return
        with self._lock:
            if key in self._items:
                self.bytes -= self._items.pop(key)[1]
            self._items[key] = (value,cost)
            self.bytes += cost
            while self.bytes > self.limit or len(self._items)>64:
                self.bytes -= self._items.popitem(last=False)[1][1]

    def clear(self):
        with self._lock:
            self._items.clear()
            self.bytes=0


cache = FieldCache()
