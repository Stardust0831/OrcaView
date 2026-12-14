"""Minimal OpenCL 1.2 host for compiled-in computational kernels.

Only used by background numerical jobs. Driver discovery and compiler failures
are optional. Host buffers live through the blocking read, temporary device
buffers are released after each bounded submission.
"""
from __future__ import annotations

from contextlib import ExitStack
import ctypes as ct
import ctypes.util
import os
import threading

import numpy as np

from core.cancellation import checkpoint
from .device_budget import scratch

P, U, I, N, L = ct.c_void_p, ct.c_uint, ct.c_int, ct.c_size_t, ct.c_uint64
_APIS = {
    "GetPlatformIDs": (I, U, P, P),
    "GetDeviceIDs": (I, P, L, U, P, P),
    "GetDeviceInfo": (I, P, U, N, P, P),
    "CreateContext": (P, P, U, P, P, P, P),
    "CreateCommandQueue": (P, P, P, L, P),
    "CreateProgramWithSource": (P, P, U, P, P, P),
    "BuildProgram": (I, P, U, P, ct.c_char_p, P, P),
    "CreateKernel": (P, P, ct.c_char_p, P),
    "CreateBuffer": (P, P, L, N, P, P),
    "SetKernelArg": (I, P, U, N, P),
    "EnqueueNDRangeKernel": (I, P, P, U, P, P, P, U, P, P),
    "EnqueueReadBuffer": (I, P, P, U, N, N, P, U, P, P),
    **{"Release" + name: (I, P) for name in
       ("Context", "CommandQueue", "Program", "Kernel", "MemObject")},
}


class Unavailable(RuntimeError):
    pass


def _check(status):
    if status:
        raise Unavailable(f"OpenCL error {status}")


class Compute:
    def __init__(self, source: str):
        self._resources = ExitStack()
        try:
            self._init(source)
        except BaseException:
            self._resources.close()
            raise

    def _init(self, source):
        if os.name == "nt":
            self.lib = ct.WinDLL("OpenCL.dll", winmode=0x800)  # System32 only
        else:
            lib = ct.util.find_library("OpenCL")
            if not lib:
                raise Unavailable("No OpenCL loader")
            self.lib = ct.CDLL(lib)
        for name, (res, *args) in _APIS.items():
            fn = getattr(self.lib, "cl" + name)
            fn.argtypes, fn.restype = args, res
            setattr(self, name, fn)
        platforms, count = (P * 16)(), U()
        _check(self.GetPlatformIDs(len(platforms), platforms, ct.byref(count)))
        devices = []
        for platform in platforms[:count.value]:
            found = (P * 16)()
            if not self.GetDeviceIDs(platform, 4, len(found), found, ct.byref(count)):  # GPU
                devices.extend(found[:count.value])
        if not devices:
            raise Unavailable("No OpenCL GPU device")
        index = int(os.environ.get("OV_OPENCL_DEVICE", "0"))
        if not 0 <= index < len(devices):
            raise Unavailable("Invalid OpenCL device")
        dev = P(devices[index])
        maximum, memory = L(), L()
        name = ct.create_string_buffer(512)
        for field, value in ((0x1010, maximum), (0x101F, memory), (0x102B, name)):
            _check(self.GetDeviceInfo(dev, field, ct.sizeof(value), ct.byref(value), None))
        self.name = name.value.decode("utf-8", "replace")
        self.budget = min(memory.value // 8, maximum.value, 512 << 20)
        self.lock = threading.Lock()
        self.ctx = self._create("Context", None, 1, ct.byref(dev), None, None)
        self.queue = self._create("CommandQueue", self.ctx, dev, 0)
        code = ct.c_char_p(source.encode("ascii"))
        self.program = self._create("ProgramWithSource", self.ctx, 1, ct.byref(code), None)
        _check(self.BuildProgram(self.program, 1, ct.byref(dev), b"-cl-std=CL1.2", None, None))
        self._kernels = {}

    def _create(self, kind, *args):
        status = I()
        handle = getattr(self, "Create" + kind)(*args, ct.byref(status))
        _check(status.value)
        self._resources.callback(getattr(self, "Release" + kind.replace("WithSource", "")), handle)
        return handle

    def run(self, name, count, args, outputs):
        """Serialize use of mutable kernel arguments on the shared queue."""
        checkpoint()
        if count <= 0 or len(outputs) == 0:
            raise ValueError("Empty OpenCL work")
        arrays = [x for x in args if isinstance(x, np.ndarray)] + list(outputs)
        if any(not a.flags.c_contiguous or a.nbytes == 0 or a.dtype not in (np.int32, np.float32)
               for a in arrays):
            raise ValueError("Expected contiguous 32-bit arrays")
        size = sum(a.nbytes for a in arrays)
        if size > self.budget:
            raise Unavailable("Working set exceeds device budget")
        with self.lock, ExitStack() as buffers:
            checkpoint()
            scratch.constrain(self.budget)
            if not scratch.claim(self, size):
                raise Unavailable("GPU scratch space in use by other views")
            buffers.callback(scratch.release, self)
            if name not in self._kernels:
                self._kernels[name] = self._create("Kernel", self.program, name.encode("ascii"))
            kernel = self._kernels[name]
            reads = []
            for i, data in enumerate((*args, *outputs)):
                if isinstance(data, np.ndarray):
                    status = I()
                    # Output counters are initialized host-side before submission.
                    writable = i >= len(args)
                    arg = P(self.CreateBuffer(self.ctx, (1 if writable else 4) | 32,
                                             data.nbytes, data.ctypes.data, ct.byref(status)))
                    _check(status.value)
                    buffers.callback(self.ReleaseMemObject, arg)
                    if writable:
                        reads.append((arg, data))
                else:
                    arg = ct.c_float(data) if isinstance(data, float) else I(int(data))
                _check(self.SetKernelArg(kernel, i, ct.sizeof(arg), ct.byref(arg)))
            size = N(count)
            _check(self.EnqueueNDRangeKernel(self.queue, kernel, 1, None, ct.byref(size), None, 0, None, None))
            for handle, target in reads:
                _check(self.EnqueueReadBuffer(self.queue, handle, 1, 0, target.nbytes, target.ctypes.data, 0, None, None))
        checkpoint()

    def close(self):
        self._resources.close()
