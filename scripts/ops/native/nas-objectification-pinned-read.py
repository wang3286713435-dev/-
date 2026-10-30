#!/usr/bin/env python3
"""Reuse the pinned descriptor reader with a separate 100 MiB recovery bound."""

import hashlib
from pathlib import Path
import sys


BASE_SHA256 = "7838a5cc9f89acb759023f5163c54fb8d542c18587ac20f85de08fac9f34b12d"
MAX_BYTES = 100 * 1024 * 1024


def load_reader():
    base = Path(__file__).resolve().with_name("nas-pinned-read.py")
    if base.is_symlink():
        raise ValueError("reader identity")
    source = base.read_bytes()
    if hashlib.sha256(source).hexdigest() != BASE_SHA256:
        raise ValueError("reader identity")
    scope = {"__name__": "pinned_objectification_source"}
    exec(compile(source, str(base), "exec"), scope)
    scope["MAX_BYTES"] = MAX_BYTES
    return scope


if __name__ == "__main__":
    try:
        load_reader()["main"]()
    except Exception:
        sys.stderr.write("PINNED_SOURCE_READ_REJECTED\n")
        sys.exit(2)
