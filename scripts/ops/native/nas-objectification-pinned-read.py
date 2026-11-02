#!/usr/bin/env python3
"""Keep the 100 MiB recovery bound; intake uses its explicit integrity capacity."""

import hashlib
from pathlib import Path
import sys


BASE_SHA256 = "b5855f6754fdb4ef596dbea9e0bb1756707a5e75ab1feea0f80f27e18debba26"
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
