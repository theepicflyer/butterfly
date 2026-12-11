"""The keyboard's language model runtime (app/src/main/cpp/lm.c) from Python, through ctypes.

Compiles lm.c for this machine on first use (cached in ~/.cache/butterfly-lm) and runs the same
arithmetic as the phone: the plain kernel here gives the same bits as the ARM dot-product kernel
there.
"""
import ctypes
import hashlib
import os
import subprocess

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.normpath(os.path.join(HERE, "../../app/src/main/cpp"))
FILES = ["lm.c", "lm_dot.c", "lm.h"]
# No fused multiply-adds (see lm.c); -march=native lets the compiler vectorize the plain kernel's
# integer sums, which doesn't change the result.
FLAGS = ["-O3", "-march=native", "-ffp-contract=off"]


def library():
    h = hashlib.sha256(" ".join(FLAGS).encode())
    for f in FILES:
        h.update(open(os.path.join(SRC, f), "rb").read())
    out = os.path.expanduser(f"~/.cache/butterfly-lm/lmrt-{h.hexdigest()[:16]}.so")
    if not os.path.exists(out):
        os.makedirs(os.path.dirname(out), exist_ok=True)
        tmp = f"{out}.{os.getpid()}.tmp"
        subprocess.check_call(["cc", *FLAGS, "-shared", "-fPIC", "-o", tmp,
                               os.path.join(SRC, "lm.c"), os.path.join(SRC, "lm_dot.c"), "-lm"])
        os.replace(tmp, out)
    lib = ctypes.CDLL(out)
    lib.lm_open.restype = ctypes.c_void_p
    lib.lm_open.argtypes = [ctypes.c_char_p, ctypes.c_char_p, ctypes.c_int]
    lib.lm_close.argtypes = [ctypes.c_void_p]
    lib.lm_vocab.argtypes = [ctypes.c_void_p]
    lib.lm_run.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_int), ctypes.c_int, ctypes.c_int,
                           ctypes.POINTER(ctypes.c_float), ctypes.c_char_p, ctypes.c_int]
    return lib


class Runtime:
    """One model file. run(tokens, pos) -> log-probabilities of the next token (numpy)."""

    def __init__(self, path):
        self.m = None
        self.lib = library()
        err = ctypes.create_string_buffer(256)
        self.m = self.lib.lm_open(path.encode(), err, 256)
        if not self.m:
            raise RuntimeError(err.value.decode())
        self.vocab = self.lib.lm_vocab(self.m)
        self.out = np.zeros(self.vocab, np.float32)
        self.kept = []

    def run(self, tokens, pos=0):
        t = (ctypes.c_int * len(tokens))(*tokens)
        err = ctypes.create_string_buffer(256)
        rc = self.lib.lm_run(self.m, t, len(tokens), pos, self.out.ctypes.data_as(ctypes.POINTER(ctypes.c_float)), err, 256)
        if rc != 0:
            raise RuntimeError(err.value.decode())
        self.kept = self.kept[:pos] + list(tokens)
        return self.out.copy()

    def next(self, ids):
        """Like the app's LanguageModel.next: reuses the longest prefix shared with the last call."""
        common = 0
        while common < min(len(ids), len(self.kept)) and ids[common] == self.kept[common]:
            common += 1
        if common == len(ids):
            common -= 1
        return self.run(ids[common:], common)

    def close(self):
        if self.m:
            self.lib.lm_close(self.m)
            self.m = None

    def __del__(self):
        self.close()
