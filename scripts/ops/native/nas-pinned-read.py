#!/usr/bin/env python3
"""Read one bounded source through directory-relative, no-follow descriptors."""

import json
import os
from pathlib import PurePosixPath
import signal
import stat
import sys


MAX_BYTES = 10 * 1024 * 1024
REQUEST_KEYS = frozenset(("root", "path", "size", "mtimeMillis", "rootDev", "rootIno", "fileDev", "fileIno"))
INTAKE_REQUEST_KEYS = REQUEST_KEYS | {"purpose", "maxBytes"}


def require_size_scope(request):
    if set(request) == REQUEST_KEYS:
        if not 0 < int(request["size"]) <= MAX_BYTES:
            raise ValueError("source scope")
    elif set(request) == INTAKE_REQUEST_KEYS and request["purpose"] == "PROJECT_INTAKE":
        # Only the explicit intake entry point may read empty or larger files.
        # maxBytes comes from the server's qualified intake policy, not the path.
        if (type(request["size"]) is not int or type(request["maxBytes"]) is not int
                or not 0 < request["maxBytes"] <= (1 << 63) - 1
                or not 0 <= request["size"] <= request["maxBytes"]):
            raise ValueError("source scope")
    else:
        raise ValueError("request shape")


def open_source(request, after_root_open=None):
    require_size_scope(request)
    if not hasattr(os, "O_DIRECTORY") or not hasattr(os, "O_NOFOLLOW"):
        raise ValueError("required filesystem primitives unavailable")
    root = PurePosixPath(request["root"])
    file = PurePosixPath(request["path"])
    if not root.is_absolute() or not file.is_absolute() or ".." in root.parts or ".." in file.parts:
        raise ValueError("source scope")
    relative = file.relative_to(root)
    if not relative.parts:
        raise ValueError("source scope")
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | getattr(os, "O_CLOEXEC", 0)
    directory = os.open("/", flags)
    source = None
    try:
        for segment in root.parts[1:]:
            child = os.open(segment, flags, dir_fd=directory)
            os.close(directory)
            directory = child
        root_stat = os.fstat(directory)
        if (root_stat.st_dev, root_stat.st_ino) != (int(request["rootDev"]), int(request["rootIno"])):
            raise ValueError("root identity")
        if after_root_open is not None:
            after_root_open()
        for segment in relative.parts[:-1]:
            child = os.open(segment, flags, dir_fd=directory)
            os.close(directory)
            directory = child
        source = os.open(relative.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                         | getattr(os, "O_CLOEXEC", 0), dir_fd=directory)
        current = os.fstat(source)
        if not stat.S_ISREG(current.st_mode):
            raise ValueError("source type")
        if (current.st_dev, current.st_ino, current.st_size, current.st_mtime_ns // 1_000_000) != (
            int(request["fileDev"]), int(request["fileIno"]), int(request["size"]), int(request["mtimeMillis"])
        ):
            raise ValueError("source identity")
        result = source
        source = None
        return result
    finally:
        if source is not None:
            os.close(source)
        os.close(directory)


def main():
    signal.alarm(60)
    payload = sys.stdin.buffer.read(16_385)
    if len(payload) > 16_384:
        raise ValueError("request size")
    request = json.loads(payload)
    descriptor = open_source(request)
    try:
        before = os.fstat(descriptor)
        count = 0
        while True:
            content = os.read(descriptor, min(64 * 1024, int(request["size"]) - count + 1))
            if not content:
                break
            count += len(content)
            if count > int(request["size"]):
                raise ValueError("source size changed")
            sys.stdout.buffer.write(content)
        after = os.fstat(descriptor)
        if count != int(request["size"]) or (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != (
            after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns
        ):
            raise ValueError("source changed")
        sys.stdout.buffer.flush()
    finally:
        os.close(descriptor)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.stderr.write("PINNED_SOURCE_READ_REJECTED\n")
        sys.exit(2)
