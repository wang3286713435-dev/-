from dataclasses import dataclass
import hashlib
import os
from pathlib import Path
import stat


_COPY_BLOCK_BYTES = 1024 * 1024


@dataclass(frozen=True)
class PrivateSourceSnapshot:
    path: Path
    checksum: str
    size_bytes: int
    device: int
    inode: int
    modified_ns: int
    changed_ns: int


class SourceSnapshotError(RuntimeError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


def create_private_source_snapshot(
    source: Path,
    snapshot_directory: Path,
    *,
    max_size_bytes: int,
) -> PrivateSourceSnapshot:
    if max_size_bytes < 1:
        raise ValueError("max_size_bytes must be positive")
    directory_stat = snapshot_directory.lstat()
    if not stat.S_ISDIR(directory_stat.st_mode):
        raise SourceSnapshotError(
            "IFC_SNAPSHOT_DIRECTORY_INVALID",
            "IFC 私有快照目录无效",
        )
    os.chmod(snapshot_directory, 0o700)
    source_lstat = source.lstat()
    if not stat.S_ISREG(source_lstat.st_mode):
        raise SourceSnapshotError(
            "IFC_SNAPSHOT_SOURCE_INVALID",
            "IFC 源文件不是安全的普通文件",
        )
    source_descriptor = os.open(
        source,
        os.O_RDONLY
        | getattr(os, "O_NOFOLLOW", 0)
        | getattr(os, "O_CLOEXEC", 0),
    )
    snapshot_path = snapshot_directory / "source.ifc"
    snapshot_descriptor: int | None = None
    try:
        source_before = os.fstat(source_descriptor)
        if (
            not stat.S_ISREG(source_before.st_mode)
            or source_before.st_dev != source_lstat.st_dev
            or source_before.st_ino != source_lstat.st_ino
        ):
            raise SourceSnapshotError(
                "IFC_SNAPSHOT_SOURCE_CHANGED",
                "IFC 源文件在建立快照前发生变化",
            )
        if (
            source_before.st_size < 1
            or source_before.st_size > max_size_bytes
        ):
            raise SourceSnapshotError(
                "IFC_SNAPSHOT_SOURCE_LIMIT",
                "IFC 源文件大小超过处理限制",
            )
        snapshot_descriptor = os.open(
            snapshot_path,
            os.O_WRONLY
            | os.O_CREAT
            | os.O_EXCL
            | getattr(os, "O_NOFOLLOW", 0)
            | getattr(os, "O_CLOEXEC", 0),
            0o600,
        )
        digest = hashlib.sha256()
        copied = 0
        while True:
            block = os.read(source_descriptor, _COPY_BLOCK_BYTES)
            if not block:
                break
            copied += len(block)
            if copied > max_size_bytes or copied > source_before.st_size:
                raise SourceSnapshotError(
                    "IFC_SNAPSHOT_SOURCE_CHANGED",
                    "IFC 源文件在建立快照时发生变化",
                )
            digest.update(block)
            _write_all(snapshot_descriptor, block)
        source_after = os.fstat(source_descriptor)
        if (
            copied != source_before.st_size
            or not _same_file_identity(source_before, source_after)
        ):
            raise SourceSnapshotError(
                "IFC_SNAPSHOT_SOURCE_CHANGED",
                "IFC 源文件在建立快照时发生变化",
            )
        os.fsync(snapshot_descriptor)
        os.fchmod(snapshot_descriptor, 0o400)
        snapshot_stat = os.fstat(snapshot_descriptor)
        return PrivateSourceSnapshot(
            path=snapshot_path,
            checksum=digest.hexdigest(),
            size_bytes=copied,
            device=snapshot_stat.st_dev,
            inode=snapshot_stat.st_ino,
            modified_ns=snapshot_stat.st_mtime_ns,
            changed_ns=snapshot_stat.st_ctime_ns,
        )
    except BaseException:
        snapshot_path.unlink(missing_ok=True)
        raise
    finally:
        if snapshot_descriptor is not None:
            os.close(snapshot_descriptor)
        os.close(source_descriptor)


def verify_private_source_snapshot(
    snapshot: PrivateSourceSnapshot,
) -> None:
    descriptor = os.open(
        snapshot.path,
        os.O_RDONLY
        | getattr(os, "O_NOFOLLOW", 0)
        | getattr(os, "O_CLOEXEC", 0),
    )
    try:
        before = os.fstat(descriptor)
        if not _matches_snapshot(snapshot, before):
            _snapshot_changed()
        digest = hashlib.sha256()
        read_bytes = 0
        while True:
            block = os.read(descriptor, _COPY_BLOCK_BYTES)
            if not block:
                break
            read_bytes += len(block)
            if read_bytes > snapshot.size_bytes:
                _snapshot_changed()
            digest.update(block)
        after = os.fstat(descriptor)
        if (
            read_bytes != snapshot.size_bytes
            or digest.hexdigest() != snapshot.checksum
            or not _matches_snapshot(snapshot, after)
            or not _same_file_identity(before, after)
        ):
            _snapshot_changed()
    finally:
        os.close(descriptor)


def _write_all(descriptor: int, content: bytes) -> None:
    view = memoryview(content)
    while view:
        written = os.write(descriptor, view)
        if written <= 0:
            raise SourceSnapshotError(
                "IFC_SNAPSHOT_WRITE_FAILED",
                "IFC 私有快照写入失败",
            )
        view = view[written:]


def _matches_snapshot(
    snapshot: PrivateSourceSnapshot,
    value: os.stat_result,
) -> bool:
    return (
        stat.S_ISREG(value.st_mode)
        and value.st_dev == snapshot.device
        and value.st_ino == snapshot.inode
        and value.st_size == snapshot.size_bytes
        and value.st_mtime_ns == snapshot.modified_ns
        and value.st_ctime_ns == snapshot.changed_ns
        and stat.S_IMODE(value.st_mode) == 0o400
    )


def _same_file_identity(
    before: os.stat_result,
    after: os.stat_result,
) -> bool:
    return (
        stat.S_ISREG(after.st_mode)
        and before.st_dev == after.st_dev
        and before.st_ino == after.st_ino
        and before.st_size == after.st_size
        and before.st_mtime_ns == after.st_mtime_ns
        and before.st_ctime_ns == after.st_ctime_ns
    )


def _snapshot_changed() -> None:
    raise SourceSnapshotError(
        "IFC_SNAPSHOT_CHANGED",
        "IFC 私有快照在转换期间发生变化",
    )
