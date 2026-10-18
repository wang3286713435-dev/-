#!/usr/bin/env python3
"""Fail-closed WSL-side helper for one IFC conversion attempt.

The helper is intentionally not a general process runner.  Normal verbs accept
one strict JSON request on stdin.  ``import-source`` accepts that JSON as one
header line followed by the exact binary IFC bytes.  Every invocation emits
one strict JSON response on stdout.
"""

from __future__ import annotations

import ctypes
from dataclasses import dataclass
import hashlib
import json
import os
import errno
from pathlib import Path
import re
import secrets
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
from typing import Any, BinaryIO, Callable, Mapping, TextIO


PROTOCOL_VERSION = "bim-wsl-ifc-helper/3"
VERBS = {
    "prepare",
    "import-source",
    "run",
    "status",
    "cancel",
    "bind-cleanup",
    "quarantine",
    "delete",
    "deletion-receipt",
    "acknowledge-deletion",
    "export-package",
    "export-member",
}
TOP_LEVEL_FIELDS = {"protocolVersion", "requestId", "verb", "payload"}
REQUEST_ID = re.compile(r"^bimrequest_[0-9a-f]{64}$", re.ASCII)
ATTEMPT_HANDLE = re.compile(r"^bimattempt_[0-9a-f]{64}$", re.ASCII)
NODE_HANDLE = re.compile(r"^bimnode_[0-9a-f]{64}$", re.ASCII)
JOB_HANDLE = re.compile(r"^bimjob_[0-9a-f]{64}$", re.ASCII)
MODEL_HANDLE = re.compile(r"^bimmodel_[0-9a-f]{64}$", re.ASCII)
DIGEST = re.compile(r"^[0-9a-f]{64}$", re.ASCII)
IMAGE_REFERENCE = re.compile(
    r"^[a-z0-9][a-z0-9./_-]{0,239}@sha256:[0-9a-f]{64}$", re.ASCII
)
PREPARE_FIELDS = {
    "attemptHandle",
    "modelHandle",
    "leaseEpoch",
    "fencingTokenDigest",
    "sourceSha256",
    "sourceSizeBytes",
    "imageDigest",
}
BOUND_FIELDS = {
    "attemptHandle",
    "leaseEpoch",
    "fencingTokenDigest",
    "markerDigest",
}
CONFIG_FIELDS = {"expectedConfigDigest", "canonicalConfigJson"}
CONTAINER_PROOF_FIELDS = {
    "expectedContainerSpecDigest",
    "expectedContainerIdDigest",
}
IMPORT_FIELDS = BOUND_FIELDS | {"sourceSha256", "sourceSizeBytes"}
RUN_FIELDS = BOUND_FIELDS | CONFIG_FIELDS | CONTAINER_PROOF_FIELDS
PROVED_BOUND_FIELDS = BOUND_FIELDS | CONTAINER_PROOF_FIELDS
CLEANUP_AUTHORIZATION_FIELDS = BOUND_FIELDS | {"cleanupAuthorizationDigest"}
CLEANUP_FIELDS = CLEANUP_AUTHORIZATION_FIELDS | CONTAINER_PROOF_FIELDS
DELETE_FIELDS = CLEANUP_AUTHORIZATION_FIELDS | {
    "nodeId",
    "jobHandle",
    "deletionTombstoneDigest",
}
DELETION_ACK_FIELDS = DELETE_FIELDS | {"dataHubAcknowledgementDigest"}
EXPORT_FIELDS = (
    BOUND_FIELDS
    | CONFIG_FIELDS
    | CONTAINER_PROOF_FIELDS
    | {"providerId", "engineVersion", "webIfcVersion", "workerBuildId"}
)
EXPORT_MEMBER_FIELDS = PROVED_BOUND_FIELDS | {
    "slot",
    "fileName",
    "expectedSizeBytes",
    "expectedSha256",
}
SAFE_VERSION = re.compile(r"^[A-Za-z0-9._+-]{1,128}$", re.ASCII)
WORKER_BUILD = re.compile(r"^git-[0-9a-f]{40}$", re.ASCII)
PINNED_DIGEST = re.compile(r"^sha256:[0-9a-f]{64}$", re.ASCII)
DOCKER_RUNTIME_IDENTITY_FORMAT = (
    "[{{json .SecurityOptions}},{{json .ID}},{{json .ServerVersion}}]"
)
DOCKER_SECURITY_OPTION = re.compile(
    r"^name=[a-z0-9][a-z0-9._-]{0,63}"
    r"(?:,[a-z][a-z0-9._-]{0,63}=[A-Za-z0-9._+:/-]{1,128})*$",
    re.ASCII,
)
DOCKER_ENGINE_ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9:._-]{0,255}$", re.ASCII)
ROOTLESS_RUNTIME_MODE = "ROOTLESS_USER_NAMESPACE"
SUPPORTED_FRAGMENTS_VERSION = "3.4.7"
SUPPORTED_WEB_IFC_VERSION = "0.0.77"
ARTIFACTS = (
    ("FRAGMENTS_MODEL", "model.frag", "application/vnd.zhuoyu.bim.fragments", 768 * 1024 * 1024),
    ("PROPERTIES", "properties.json", "application/json", 128 * 1024 * 1024),
    ("RELATIONS", "relations.json", "application/json", 128 * 1024 * 1024),
    ("COMPONENT_INDEX", "component-index.json", "application/json", 128 * 1024 * 1024),
    ("MODEL_METADATA", "model-metadata.json", "application/json", 128 * 1024 * 1024),
    ("QUALITY_REPORT", "quality-report.json", "application/json", 128 * 1024 * 1024),
    ("THUMBNAIL_IMAGE", "thumbnail.png", "image/png", 32 * 1024 * 1024),
    ("PREVIEW_IMAGE", "preview.png", "image/png", 32 * 1024 * 1024),
)
MAX_SAFE_INTEGER = 9_007_199_254_740_991
MAX_SOURCE_BYTES = 1024 * 1024 * 1024
STREAM_CHUNK_BYTES = 1024 * 1024
COMMAND_STDOUT_MAX_BYTES = 1024 * 1024
COMMAND_STDERR_MAX_BYTES = 64 * 1024
CONTAINER_REMOVAL_TARGETS = {
    "SUCCEEDED_REMOVAL_PENDING": "SUCCEEDED",
    "FAILED_REMOVAL_PENDING": "FAILED",
    "CANCELED_REMOVAL_PENDING": "CANCELED",
}
REMOVED_CONTAINER_REPLAY_STATES = {
    "SUCCEEDED",
    "FAILED",
    "CANCELED",
    "EXPORTED",
    "QUARANTINE_PENDING",
    "QUARANTINED",
}
FD_KEEPER_SENTINEL = re.compile(r"^\.fd-keeper-[0-9a-f]{64}$", re.ASCII)
FD_KEEPER_MAX_SECONDS = 15 * 60
_FD_KEEPER_CHILDREN: dict[int, subprocess.Popen[bytes]] = {}
PR_GET_DUMPABLE = 3
PR_SET_PTRACER = 0x59616D61
PR_SET_PTRACER_ANY = -1


def _fixed_subprocess_environment() -> dict[str, str]:
    return {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}


DOCKER_RESOURCE_NAME = re.compile(
    r"^zhuoyu-bim-ifc-(?:stage|input|output)-[0-9a-f]{32}$|"
    r"^zhuoyu-bim-ifc-[0-9a-f]{24}$",
    re.ASCII,
)
VOLUME_DRIVER = "local"
INPUT_ARCHIVE_MEMBERS = (
    "model.ifc",
    "conversion-config.json",
    "model-id",
)


class HelperError(ValueError):
    """A safe protocol or workspace rejection."""


class ArchiveValidationError(HelperError):
    """A container archive violated the fixed input/output contract."""


def _prctl(option: int, argument: int) -> int:
    try:
        libc = ctypes.CDLL(None, use_errno=True)
        operation = libc.prctl
    except (AttributeError, OSError) as error:
        raise OSError(errno.ENOSYS, "Linux prctl is unavailable") from error
    operation.argtypes = [
        ctypes.c_int,
        ctypes.c_ulong,
        ctypes.c_ulong,
        ctypes.c_ulong,
        ctypes.c_ulong,
    ]
    operation.restype = ctypes.c_int
    ctypes.set_errno(0)
    result = operation(
        option,
        ctypes.c_ulong(argument).value,
        0,
        0,
        0,
    )
    if result == -1:
        error_number = ctypes.get_errno() or errno.EPERM
        raise OSError(error_number, os.strerror(error_number))
    return result


def _allow_same_uid_proc_fd_readers() -> None:
    if sys.platform != "linux":
        raise HelperError("fd keeper requires Linux ptrace controls")
    try:
        if _prctl(PR_GET_DUMPABLE, 0) != 1:
            raise HelperError("fd keeper process is not safely dumpable")
        if _prctl(PR_SET_PTRACER, PR_SET_PTRACER_ANY) != 0:
            raise HelperError("fd keeper ptrace policy could not be installed")
    except OSError as error:
        raise HelperError("fd keeper ptrace policy could not be installed") from error


@dataclass(frozen=True)
class HelperRequest:
    protocol_version: str
    request_id: str
    verb: str
    payload: dict[str, Any]


@dataclass(frozen=True)
class CommandResult:
    returncode: int
    stdout: str
    stderr: str


def _fd_keeper_main(arguments: list[str]) -> int:
    if len(arguments) != 3:
        return 64
    sentinel = Path(arguments[1])
    nonce = arguments[2]
    if (
        not sentinel.is_absolute()
        or not FD_KEEPER_SENTINEL.fullmatch(sentinel.name)
        or not DIGEST.fullmatch(nonce)
        or sentinel.name != ".fd-keeper-" + nonce
    ):
        return 64
    _allow_same_uid_proc_fd_readers()
    deadline = time.monotonic() + FD_KEEPER_MAX_SECONDS
    while time.monotonic() < deadline:
        try:
            details = sentinel.lstat()
            content = sentinel.read_text(encoding="ascii")
        except (FileNotFoundError, OSError, UnicodeError):
            return 0
        if (
            not stat.S_ISREG(details.st_mode)
            or details.st_nlink != 1
            or content != nonce
        ):
            return 0
        time.sleep(0.1)
    return 0


def _proc_start_time(pid: int) -> int:
    try:
        raw = Path(f"/proc/{pid}/stat").read_text(encoding="ascii")
    except (OSError, UnicodeError) as error:
        raise HelperError("fd keeper process is unavailable") from error
    _, separator, remainder = raw.rpartition(") ")
    fields = remainder.split()
    if not separator or len(fields) < 20:
        raise HelperError("fd keeper process identity is invalid")
    try:
        start_time = int(fields[19])
    except ValueError as error:
        raise HelperError("fd keeper process identity is invalid") from error
    if start_time < 1:
        raise HelperError("fd keeper process identity is invalid")
    return start_time


def _proc_command(pid: int) -> list[str]:
    try:
        raw = Path(f"/proc/{pid}/cmdline").read_bytes()
    except OSError as error:
        raise HelperError("fd keeper process is unavailable") from error
    try:
        values = [
            value.decode("utf-8", errors="strict")
            for value in raw.split(b"\0")
            if value
        ]
    except UnicodeError as error:
        raise HelperError("fd keeper process identity is invalid") from error
    return values


def _proc_effective_uid(pid: int) -> int:
    try:
        lines = Path(f"/proc/{pid}/status").read_text(
            encoding="ascii"
        ).splitlines()
    except (OSError, UnicodeError) as error:
        raise HelperError("fd keeper process is unavailable") from error
    uid_line = next((line for line in lines if line.startswith("Uid:")), None)
    if uid_line is None:
        raise HelperError("fd keeper process identity is invalid")
    try:
        values = [int(value) for value in uid_line.split()[1:]]
    except ValueError as error:
        raise HelperError("fd keeper process identity is invalid") from error
    if len(values) != 4 or len(set(values)) != 1:
        raise HelperError("fd keeper process identity is invalid")
    return values[0]


def _fd_identity(descriptor: int, prefix: str) -> dict[str, int]:
    details = os.fstat(descriptor)
    if not stat.S_ISREG(details.st_mode) or details.st_nlink != 1:
        raise HelperError("fd keeper may retain only private regular files")
    return {
        prefix + "Fd": descriptor,
        prefix + "Device": details.st_dev,
        prefix + "Inode": details.st_ino,
        prefix + "SizeBytes": details.st_size,
    }


def _directory_fd_identity(descriptor: int, prefix: str) -> dict[str, int]:
    details = os.fstat(descriptor)
    if not stat.S_ISDIR(details.st_mode) or details.st_nlink < 2:
        raise HelperError("fd keeper output must be one private directory")
    return {
        prefix + "Fd": descriptor,
        prefix + "Device": details.st_dev,
        prefix + "Inode": details.st_ino,
    }


def _start_fd_keeper(
    workspace: Path,
    source_descriptor: int,
    config_descriptor: int,
    model_id_descriptor: int,
    output_descriptor: int,
) -> dict[str, Any]:
    nonce = secrets.token_hex(32)
    sentinel = workspace / (".fd-keeper-" + nonce)
    _require_within(workspace, sentinel)
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    flags |= getattr(os, "O_NOFOLLOW", 0)
    descriptor = os.open(sentinel, flags, 0o400)
    try:
        os.write(descriptor, nonce.encode("ascii"))
        os.fsync(descriptor)
    finally:
        os.close(descriptor)
    _fsync_directory(workspace)
    helper_script = str(Path(__file__).resolve(strict=True))
    python_executable = str(Path(sys.executable).resolve(strict=True))
    process: subprocess.Popen[bytes] | None = None
    try:
        process = subprocess.Popen(
            [python_executable, helper_script, "--fd-keeper", str(sentinel), nonce],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            close_fds=True,
            pass_fds=(
                source_descriptor,
                config_descriptor,
                model_id_descriptor,
                output_descriptor,
            ),
            start_new_session=True,
            env=_fixed_subprocess_environment(),
        )
        pid = process.pid
        deadline = time.monotonic() + 2
        while True:
            if process.poll() is not None:
                raise HelperError("fd keeper process exited before binding")
            try:
                start_time = _proc_start_time(pid)
                break
            except HelperError:
                if time.monotonic() >= deadline:
                    raise
                time.sleep(0.01)
        sentinel_stat = sentinel.lstat()
        identity: dict[str, Any] = {
            "fdKeeperPid": pid,
            "fdKeeperStartTime": start_time,
            "fdKeeperUid": os.geteuid(),
            "fdKeeperNonceDigest": hashlib.sha256(
                nonce.encode("ascii")
            ).hexdigest(),
            "fdKeeperSentinelName": sentinel.name,
            "fdKeeperSentinelDevice": sentinel_stat.st_dev,
            "fdKeeperSentinelInode": sentinel_stat.st_ino,
            "fdKeeperPython": python_executable,
            "fdKeeperScript": helper_script,
        }
        identity.update(_fd_identity(source_descriptor, "fdKeeperSource"))
        identity.update(_fd_identity(config_descriptor, "fdKeeperConfig"))
        identity.update(_fd_identity(model_id_descriptor, "fdKeeperModelId"))
        identity.update(_directory_fd_identity(output_descriptor, "fdKeeperOutput"))
        _FD_KEEPER_CHILDREN[pid] = process
        return identity
    except Exception:
        try:
            sentinel.unlink()
        except FileNotFoundError:
            pass
        if process is not None and process.poll() is None:
            process.terminate()
        raise


def _require_positive_marker_integer(marker: Mapping[str, Any], name: str) -> int:
    value = marker.get(name)
    if isinstance(value, bool) or not isinstance(value, int) or value < 1:
        raise HelperError("fd keeper identity is invalid")
    return value


def _fd_keeper_paths(
    workspace: Path,
    marker: Mapping[str, Any],
    effective_uid: int,
) -> tuple[Path, Path, Path, Path]:
    pid = _require_positive_marker_integer(marker, "fdKeeperPid")
    start_time = _require_positive_marker_integer(marker, "fdKeeperStartTime")
    keeper_uid = _require_positive_marker_integer(marker, "fdKeeperUid")
    source_fd = _require_positive_marker_integer(marker, "fdKeeperSourceFd")
    config_fd = _require_positive_marker_integer(marker, "fdKeeperConfigFd")
    model_id_fd = _require_positive_marker_integer(marker, "fdKeeperModelIdFd")
    output_fd = _require_positive_marker_integer(marker, "fdKeeperOutputFd")
    sentinel_name = marker.get("fdKeeperSentinelName")
    python_executable = marker.get("fdKeeperPython")
    helper_script = marker.get("fdKeeperScript")
    nonce_digest = marker.get("fdKeeperNonceDigest")
    if (
        keeper_uid != effective_uid
        or not isinstance(sentinel_name, str)
        or not FD_KEEPER_SENTINEL.fullmatch(sentinel_name)
        or not isinstance(nonce_digest, str)
        or not DIGEST.fullmatch(nonce_digest)
        or hashlib.sha256(
            sentinel_name.removeprefix(".fd-keeper-").encode("ascii")
        ).hexdigest()
        != nonce_digest
        or not isinstance(python_executable, str)
        or not Path(python_executable).is_absolute()
        or not isinstance(helper_script, str)
        or not Path(helper_script).is_absolute()
    ):
        raise HelperError("fd keeper identity is invalid")
    sentinel = workspace / sentinel_name
    _require_within(workspace, sentinel)
    try:
        sentinel_stat = sentinel.lstat()
        sentinel_content = sentinel.read_text(encoding="ascii")
    except (OSError, UnicodeError) as error:
        raise HelperError("fd keeper sentinel is unavailable") from error
    if (
        not stat.S_ISREG(sentinel_stat.st_mode)
        or sentinel_stat.st_nlink != 1
        or sentinel_stat.st_dev
        != _require_positive_marker_integer(marker, "fdKeeperSentinelDevice")
        or sentinel_stat.st_ino
        != _require_positive_marker_integer(marker, "fdKeeperSentinelInode")
        or sentinel_content != sentinel_name.removeprefix(".fd-keeper-")
    ):
        raise HelperError("fd keeper sentinel identity is invalid")
    if (
        _proc_start_time(pid) != start_time
        or _proc_effective_uid(pid) != effective_uid
        or _proc_command(pid)
        != [
            python_executable,
            helper_script,
            "--fd-keeper",
            str(sentinel),
            sentinel_content,
        ]
    ):
        raise HelperError("fd keeper process identity is invalid")
    model_handle = marker.get("modelHandle")
    if not isinstance(model_handle, str) or not MODEL_HANDLE.fullmatch(model_handle):
        raise HelperError("fd keeper model identity is invalid")
    expected_model_id_digest = hashlib.sha256(
        (model_handle + "\n").encode("ascii")
    ).hexdigest()
    for prefix, descriptor, expected_digest in (
        ("fdKeeperSource", source_fd, marker.get("sourceSha256")),
        ("fdKeeperConfig", config_fd, marker.get("configDigest")),
        ("fdKeeperModelId", model_id_fd, expected_model_id_digest),
    ):
        path = Path(f"/proc/{pid}/fd/{descriptor}")
        try:
            details = path.stat()
        except OSError as error:
            raise HelperError("fd keeper file is unavailable") from error
        if (
            not stat.S_ISREG(details.st_mode)
            or details.st_nlink != 1
            or details.st_dev
            != _require_positive_marker_integer(marker, prefix + "Device")
            or details.st_ino
            != _require_positive_marker_integer(marker, prefix + "Inode")
            or details.st_size
            != _require_positive_marker_integer(marker, prefix + "SizeBytes")
        ):
            raise HelperError("fd keeper file identity is invalid")
        if (
            not isinstance(expected_digest, str)
            or not DIGEST.fullmatch(expected_digest)
            or _file_digest(path) != expected_digest
        ):
            raise HelperError("fd keeper file content does not match the attempt")
    output_path = Path(f"/proc/{pid}/fd/{output_fd}")
    try:
        output_details = output_path.stat()
    except OSError as error:
        raise HelperError("fd keeper output is unavailable") from error
    if (
        not stat.S_ISDIR(output_details.st_mode)
        or output_details.st_dev
        != _require_positive_marker_integer(marker, "fdKeeperOutputDevice")
        or output_details.st_ino
        != _require_positive_marker_integer(marker, "fdKeeperOutputInode")
    ):
        raise HelperError("fd keeper output identity is invalid")
    return (
        Path(f"/proc/{pid}/fd/{source_fd}"),
        Path(f"/proc/{pid}/fd/{config_fd}"),
        Path(f"/proc/{pid}/fd/{model_id_fd}"),
        output_path,
    )


def _release_fd_keeper(
    workspace: Path,
    marker: Mapping[str, Any],
    effective_uid: int,
    *,
    allow_missing: bool = False,
) -> None:
    if marker.get("fdKeeperPid") is None:
        return
    pid = _require_positive_marker_integer(marker, "fdKeeperPid")
    try:
        _fd_keeper_paths(workspace, marker, effective_uid)
        keeper_present = True
    except HelperError:
        keeper_present = Path(f"/proc/{pid}").exists()
        if keeper_present or not allow_missing:
            raise
    sentinel_name = marker.get("fdKeeperSentinelName")
    if not isinstance(sentinel_name, str) or not FD_KEEPER_SENTINEL.fullmatch(
        sentinel_name
    ):
        raise HelperError("fd keeper identity is invalid")
    sentinel = workspace / sentinel_name
    if sentinel.exists():
        sentinel.unlink()
        _fsync_directory(workspace)
    if not keeper_present:
        return
    child = _FD_KEEPER_CHILDREN.pop(pid, None)
    if child is not None:
        try:
            child.wait(timeout=2)
            return
        except subprocess.TimeoutExpired:
            pass
    deadline = time.monotonic() + 2
    while Path(f"/proc/{pid}").exists() and time.monotonic() < deadline:
        time.sleep(0.02)
    if not Path(f"/proc/{pid}").exists():
        return
    raise HelperError("fd keeper process did not exit after sentinel release")


def parse_request(raw: str) -> HelperRequest:
    try:
        decoded = _strict_json_loads(raw)
    except (HelperError, TypeError) as error:
        if "duplicate field" in str(error):
            raise HelperError("request contains a duplicate JSON field") from error
        raise HelperError("request must be one valid JSON object") from error
    if not isinstance(decoded, dict):
        raise HelperError("request must be one JSON object")
    unknown = set(decoded) - TOP_LEVEL_FIELDS
    if unknown:
        raise HelperError("request contains an unknown field")
    if set(decoded) != TOP_LEVEL_FIELDS:
        raise HelperError("request is missing a required field")
    protocol_version = decoded["protocolVersion"]
    request_id = decoded["requestId"]
    verb = decoded["verb"]
    payload = decoded["payload"]
    if protocol_version != PROTOCOL_VERSION:
        raise HelperError("protocolVersion is not supported")
    if not isinstance(request_id, str) or not REQUEST_ID.fullmatch(request_id):
        raise HelperError("requestId must be an opaque request handle")
    if not isinstance(verb, str) or verb not in VERBS:
        raise HelperError("verb is not supported")
    if not isinstance(payload, dict):
        raise HelperError("payload must be one JSON object")
    return HelperRequest(protocol_version, request_id, verb, payload)


def run_once(
    stdin: TextIO,
    stdout: TextIO,
    *,
    environ: Mapping[str, str] | None = None,
) -> int:
    environment = os.environ if environ is None else environ
    request_id: str | None = None
    try:
        raw = stdin.read(65_537)
        if len(raw.encode("utf-8")) > 65_536:
            raise HelperError("request exceeds the fixed byte limit")
        parsed = parse_request(raw)
        request_id = parsed.request_id
        root_value = environment.get("ZHUOYU_BIM_WSL_ROOT")
        image_ref = environment.get("ZHUOYU_BIM_IFC_IMAGE")
        if not root_value or not image_ref:
            raise HelperError("helper configuration is incomplete")
        helper = IfcHelper(root=Path(root_value), image_ref=image_ref)
        result = helper.handle(parsed.verb, parsed.payload)
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": True,
            "result": result,
        }
        exit_code = 0
    except HelperError as error:
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": False,
            "error": {"code": "REQUEST_REJECTED", "message": str(error)},
        }
        exit_code = 2
    except Exception:
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": False,
            "error": {
                "code": "HELPER_INTERNAL_ERROR",
                "message": "helper operation failed safely",
            },
        }
        exit_code = 70
    stdout.write(_json_bytes(response).decode("utf-8") + "\n")
    stdout.flush()
    return exit_code


def run_binary_once(
    stdin: BinaryIO,
    stdout: BinaryIO,
    *,
    environ: Mapping[str, str] | None = None,
    helper_factory: Callable[[Path, str], "IfcHelper"] | None = None,
) -> int:
    environment = os.environ if environ is None else environ
    request_id: str | None = None
    try:
        first_line = stdin.readline(65_537)
        if len(first_line) > 65_536:
            raise HelperError("request header exceeds the fixed byte limit")
        framed: HelperRequest | None = None
        if first_line.endswith(b"\n"):
            try:
                framed = parse_request(
                    first_line[:-1].decode("utf-8", errors="strict")
                )
            except (HelperError, UnicodeError):
                framed = None
        if framed is not None and framed.verb == "import-source":
            parsed = framed
            binary_import = True
        else:
            remaining_limit = 65_537 - len(first_line)
            remaining = stdin.read(max(0, remaining_limit))
            raw = first_line + remaining
            if len(raw) > 65_536:
                raise HelperError("request exceeds the fixed byte limit")
            try:
                parsed = parse_request(raw.decode("utf-8", errors="strict"))
            except UnicodeError as error:
                raise HelperError("request must be valid UTF-8 JSON") from error
            binary_import = False
        request_id = parsed.request_id
        root_value = environment.get("ZHUOYU_BIM_WSL_ROOT")
        image_ref = environment.get("ZHUOYU_BIM_IFC_IMAGE")
        if not root_value or not image_ref:
            raise HelperError("helper configuration is incomplete")
        if helper_factory is None:
            helper = IfcHelper(root=Path(root_value), image_ref=image_ref)
        else:
            helper = helper_factory(Path(root_value), image_ref)
        if binary_import:
            result = helper.import_source(parsed.payload, stdin)
        elif parsed.verb == "export-member":
            helper.export_member(parsed.payload, stdout)
            stdout.flush()
            return 0
        else:
            result = helper.handle(parsed.verb, parsed.payload)
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": True,
            "result": result,
        }
        exit_code = 0
    except HelperError as error:
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": False,
            "error": {"code": "REQUEST_REJECTED", "message": str(error)},
        }
        exit_code = 2
    except Exception:
        response = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": request_id,
            "ok": False,
            "error": {
                "code": "HELPER_INTERNAL_ERROR",
                "message": "helper operation failed safely",
            },
        }
        exit_code = 70
    stdout.write(_json_bytes(response) + b"\n")
    stdout.flush()
    return exit_code


class IfcHelper:
    def __init__(
        self,
        *,
        root: Path,
        image_ref: str,
        filesystem_type: Callable[[Path], str] | None = None,
        command_runner: Callable[[list[str], int], CommandResult] | None = None,
        docker_path: str = "/usr/bin/docker",
        effective_ids: Callable[[], tuple[int, int]] | None = None,
    ) -> None:
        if not isinstance(root, Path) or not root.is_absolute():
            raise HelperError("workspace root must be an absolute WSL path")
        if str(root).startswith("/mnt/") or "\\" in str(root):
            raise HelperError("workspace root must be on WSL ext4, not a host mount")
        if not IMAGE_REFERENCE.fullmatch(image_ref):
            raise HelperError("converter image must be digest pinned")
        self.root = root
        self.image_ref = image_ref
        self.image_digest = image_ref.rsplit("sha256:", 1)[1]
        self.filesystem_type = filesystem_type or _filesystem_type
        if docker_path != "/usr/bin/docker":
            raise HelperError("docker executable path is fixed")
        self.docker_path = docker_path
        self.command_runner = command_runner or _run_command
        self.effective_ids = effective_ids or (lambda: (os.geteuid(), os.getegid()))

    def handle(self, verb: str, payload: dict[str, Any]) -> dict[str, Any]:
        handlers = {
            "prepare": self._prepare,
            "run": self._run,
            "status": self._status,
            "cancel": self._cancel,
            "bind-cleanup": self._bind_cleanup,
            "quarantine": self._quarantine,
            "delete": self._delete,
            "deletion-receipt": self._deletion_receipt,
            "acknowledge-deletion": self._acknowledge_deletion,
            "export-package": self._export_package,
        }
        handler = handlers.get(verb)
        if handler is None:
            raise HelperError("verb is not implemented")
        return handler(payload)

    def _prepare(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields(payload, PREPARE_FIELDS)
        attempt = _require_attempt(payload["attemptHandle"])
        model = _require_opaque_handle(
            payload["modelHandle"], MODEL_HANDLE, "modelHandle"
        )
        lease_epoch = _require_positive_integer(payload["leaseEpoch"], "leaseEpoch")
        fence = _require_digest(payload["fencingTokenDigest"], "fencingTokenDigest")
        source_sha = _require_digest(payload["sourceSha256"], "sourceSha256")
        source_size = _require_positive_integer(
            payload["sourceSizeBytes"], "sourceSizeBytes"
        )
        image_digest = _require_digest(payload["imageDigest"], "imageDigest")
        if image_digest != self.image_digest:
            raise HelperError("imageDigest does not match the configured image")
        self._require_private_ext4_root()
        active = self.root / "active"
        quarantine = self.root / "quarantine"
        workspace = active / attempt
        attempt_suffix = attempt.removeprefix("bimattempt_")
        container_name = "zhuoyu-bim-ifc-" + attempt_suffix[:24]
        identity = {
            "protocolVersion": PROTOCOL_VERSION,
            "attemptHandle": attempt,
            "modelHandle": model,
            "leaseEpoch": lease_epoch,
            "fencingTokenDigest": fence,
            "sourceSha256": source_sha,
            "sourceSizeBytes": source_size,
            "imageDigest": image_digest,
            "containerName": container_name,
            "stagingContainerName": "zhuoyu-bim-ifc-stage-" + attempt_suffix[:32],
            "inputVolumeName": "zhuoyu-bim-ifc-input-" + attempt_suffix[:32],
            "outputVolumeName": "zhuoyu-bim-ifc-output-" + attempt_suffix[:32],
        }
        marker_digest = _json_digest(identity)
        for directory in (self.root, active, quarantine):
            _ensure_private_directory(directory)
        if workspace.exists():
            _reject_links_recursively(workspace)
            marker_path = workspace / ".attempt-marker.json"
            _require_regular_file(marker_path)
            existing = _read_strict_json_object(marker_path, 64 * 1024)
            existing_identity = {key: existing.get(key) for key in identity}
            if (
                existing_identity != identity
                or existing.get("markerDigest") != marker_digest
                or existing.get("state") != "PREPARED"
            ):
                raise HelperError("existing attempt workspace identity does not match")
            return {
                "state": "PREPARED",
                "attemptHandle": attempt,
                "containerName": container_name,
                "markerDigest": marker_digest,
            }
        workspace.mkdir(mode=0o700)
        (workspace / "input").mkdir(mode=0o700)
        (workspace / "output").mkdir(mode=0o700)
        marker = {**identity, "markerDigest": marker_digest, "state": "PREPARED"}
        marker_path = workspace / ".attempt-marker.json"
        _write_json_atomic(marker_path, marker)
        return {
            "state": "PREPARED",
            "attemptHandle": attempt,
            "containerName": container_name,
            "markerDigest": marker_digest,
        }

    def _run(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_run_fields(payload)
        effective_uid, effective_gid = self.effective_ids()
        if effective_uid == 0:
            raise HelperError("converter helper must run as a dedicated non-root user")
        workspace, marker = self._load_bound_marker(payload, active=True)
        expected_spec_digest, expected_id_digest = _require_container_proof(
            payload
        )
        if marker.get("state") in CONTAINER_REMOVAL_TARGETS:
            self._verify_host_container_proof(payload, marker)
        self._resume_pending_container_removal(workspace, marker)
        initial_state = marker["state"]
        if initial_state not in {
            "PREPARED",
            "CONTAINER_STAGING_PENDING",
            "CONTAINER_PROOF_PENDING",
            "RUNNING",
            "OUTPUT_IMPORT_PENDING",
            "SUCCEEDED",
        }:
            raise HelperError("attempt is not prepared")
        if (
            initial_state in {"RUNNING", "OUTPUT_IMPORT_PENDING", "SUCCEEDED"}
            and expected_spec_digest is None
        ):
            raise HelperError("container host proof is required")
        config_parameters, config_bytes, config_digest = _require_config_binding(
            payload
        )
        del config_parameters
        if initial_state == "PREPARED" and (
            expected_spec_digest is not None
            or marker.get("containerIdDigest") is not None
            or marker.get("containerSpecDigest") is not None
        ):
            raise HelperError("prepared attempt cannot carry container recovery proof")
        frozen_config_digest = marker.get("configDigest")
        if (
            frozen_config_digest is not None
            and frozen_config_digest != config_digest
        ):
            raise HelperError("config digest does not match the frozen attempt")
        if initial_state == "SUCCEEDED" and marker.get("containerRemoved") is True:
            self._verify_host_container_proof(payload, marker)
            return self._container_run_response(marker, "SUCCEEDED")
        if initial_state in {"RUNNING", "OUTPUT_IMPORT_PENDING", "SUCCEEDED"}:
            return self._recover_proved_started_container(
                workspace,
                marker,
                payload,
            )
        if initial_state == "CONTAINER_PROOF_PENDING" and (
            expected_spec_digest is not None
        ):
            return self._start_proved_container(workspace, marker, payload)
        source = workspace / "input" / "model.ifc"
        source_descriptor, source_stat = _open_private_regular_file(source)
        config_descriptor: int | None = None
        model_id_descriptor: int | None = None
        name = marker["containerName"]
        try:
            _verify_exact_ifc_source(
                source_descriptor,
                source_stat,
                expected_size=marker["sourceSizeBytes"],
                expected_sha256=marker["sourceSha256"],
            )
            config_path = workspace / "input" / "conversion-config.json"
            _write_bytes_atomic(config_path, config_bytes, mode=0o400)
            config_descriptor, config_stat = _open_private_regular_file(config_path)
            _verify_exact_private_bytes(
                config_descriptor,
                config_stat,
                expected=config_bytes,
                description="conversion config",
            )
            model_id_bytes = (marker["modelHandle"] + "\n").encode("ascii")
            model_id_path = workspace / "input" / "model-id"
            _write_bytes_atomic(model_id_path, model_id_bytes, mode=0o400)
            model_id_descriptor, model_id_stat = _open_private_regular_file(
                model_id_path
            )
            _verify_exact_private_bytes(
                model_id_descriptor,
                model_id_stat,
                expected=model_id_bytes,
                description="model identity",
            )
            marker["configDigest"] = config_digest
            current_spec = self._container_security_spec(
                effective_uid,
                effective_gid,
                source,
                config_path,
                model_id_path,
                workspace / "output",
            )
            current_spec_digest = _json_digest(current_spec)
            if initial_state == "CONTAINER_STAGING_PENDING":
                frozen_spec_digest = marker.get("containerSpecDigest")
                if frozen_spec_digest != current_spec_digest:
                    raise HelperError(
                        "container security specification changed during replay"
                    )
            marker["state"] = "CONTAINER_STAGING_PENDING"
            marker["containerSpec"] = current_spec
            marker["containerSpecDigest"] = current_spec_digest
            marker.pop("containerIdDigest", None)
            marker.pop("containerRemoved", None)
            marker.pop("volumesRemoved", None)
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
            _reject_links_recursively(workspace)
            bindings = {
                "model.ifc": (
                    source_descriptor,
                    source_stat,
                    marker["sourceSha256"],
                ),
                "conversion-config.json": (
                    config_descriptor,
                    config_stat,
                    config_digest,
                ),
                "model-id": (
                    model_id_descriptor,
                    model_id_stat,
                    hashlib.sha256(model_id_bytes).hexdigest(),
                ),
            }
            try:
                self._stage_inputs_and_create_conversion_container(
                    workspace,
                    marker,
                    bindings,
                )
            except ArchiveValidationError:
                self._reset_staging_resources(marker)
                marker["containerRemoved"] = True
                marker["volumesRemoved"] = True
                marker["state"] = "FAILED"
                _write_json_atomic(workspace / ".attempt-marker.json", marker)
                _fsync_directory(workspace)
                raise
            marker["state"] = "CONTAINER_PROOF_PENDING"
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
        finally:
            if model_id_descriptor is not None:
                os.close(model_id_descriptor)
            if config_descriptor is not None:
                os.close(config_descriptor)
            os.close(source_descriptor)
        return {
            "state": "CONTAINER_PROOF_PENDING",
            "attemptHandle": marker["attemptHandle"],
            "containerName": name,
            "markerDigest": marker["markerDigest"],
            "containerSpecDigest": marker["containerSpecDigest"],
            "containerIdDigest": marker["containerIdDigest"],
        }

    def _start_proved_container(
        self,
        workspace: Path,
        marker: dict[str, Any],
        payload: Mapping[str, Any],
    ) -> dict[str, Any]:
        inspected = self._verify_host_container_proof(payload, marker)
        if inspected is None:
            raise HelperError("proved container is missing")
        state = inspected.get("State")
        docker_state = state.get("Status") if isinstance(state, dict) else None
        if docker_state in {"running", "paused", "restarting"}:
            marker["state"] = "RUNNING"
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
            return self._container_run_response(marker, "RUNNING")
        if docker_state == "exited":
            exit_code = state.get("ExitCode") if isinstance(state, dict) else None
            if exit_code == 0:
                return self._complete_successful_output_import(
                    workspace,
                    marker,
                    inspected["Id"],
                )
            self._begin_container_removal(workspace, marker, "FAILED")
            marker["exitCode"] = exit_code
            self._resume_pending_container_removal(workspace, marker)
            return self._container_run_response(marker, "FAILED")
        if docker_state != "created":
            raise HelperError("proved container is not ready to start")
        try:
            self._verify_conversion_input_archive(marker, inspected["Id"])
        except HelperError as error:
            self._begin_container_removal(workspace, marker, "FAILED")
            self._resume_pending_container_removal(workspace, marker)
            raise HelperError(
                "proved container input is unavailable; container was removed"
            ) from error
        container_id = inspected["Id"]
        self._require_container_security_spec(marker)
        try:
            self._execute([self.docker_path, "start", container_id], 60)
        except HelperError as error:
            self._begin_container_removal(workspace, marker, "FAILED")
            self._resume_pending_container_removal(workspace, marker)
            raise error
        marker["state"] = "RUNNING"
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        return self._container_run_response(marker, "RUNNING")

    def _recover_proved_started_container(
        self,
        workspace: Path,
        marker: dict[str, Any],
        payload: Mapping[str, Any],
    ) -> dict[str, Any]:
        durable_state = marker.get("state")
        inspected = self._verify_host_container_proof(payload, marker)
        if inspected is None:
            raise HelperError("proved container is missing")
        state = inspected.get("State")
        docker_state = state.get("Status") if isinstance(state, dict) else None
        exit_code = state.get("ExitCode") if isinstance(state, dict) else None
        if durable_state == "SUCCEEDED" and not (
            docker_state == "exited" and exit_code == 0
        ):
            raise HelperError("successful container terminal state changed")
        if docker_state in {"running", "paused", "restarting"}:
            recovered_state = "RUNNING"
            recovered_exit_code = None
        elif (
            docker_state == "exited"
            and exit_code == 0
            and marker.get("state") == "EXPORTED"
        ):
            return self._container_run_response(marker, "SUCCEEDED")
        elif docker_state == "exited" and exit_code == 0:
            return self._complete_successful_output_import(
                workspace,
                marker,
                inspected["Id"],
            )
        elif docker_state == "exited":
            self._begin_container_removal(workspace, marker, "FAILED")
            marker["exitCode"] = exit_code
            self._resume_pending_container_removal(workspace, marker)
            return self._container_run_response(marker, "FAILED")
        else:
            # This recovery path is deliberately unable to start a container.
            # A created state here would mean a supposedly started attempt
            # moved backwards and must fail closed.
            raise HelperError("proved started container returned an invalid state")
        if (
            marker.get("state") != recovered_state
            or marker.get("exitCode") != recovered_exit_code
        ):
            marker["state"] = recovered_state
            if recovered_exit_code is None:
                marker.pop("exitCode", None)
            else:
                marker["exitCode"] = recovered_exit_code
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
        _release_fd_keeper(
            workspace,
            marker,
            self.effective_ids()[0],
            allow_missing=True,
        )
        return self._container_run_response(marker, recovered_state)

    @staticmethod
    def _container_run_response(
        marker: Mapping[str, Any],
        state: str,
    ) -> dict[str, Any]:
        return {
            "state": state,
            "attemptHandle": marker["attemptHandle"],
            "containerName": marker["containerName"],
            "markerDigest": marker["markerDigest"],
            "containerSpecDigest": marker["containerSpecDigest"],
            "containerIdDigest": marker["containerIdDigest"],
        }

    def import_source(
        self,
        payload: dict[str, Any],
        source_stream: BinaryIO,
    ) -> dict[str, Any]:
        _require_fields(payload, IMPORT_FIELDS)
        workspace, marker = self._load_bound_marker(payload, active=True)
        if marker.get("state") != "PREPARED" or marker.get(
            "containerIdDigest"
        ) is not None:
            raise HelperError("attempt is not ready for source import")
        source_sha = _require_digest(payload["sourceSha256"], "sourceSha256")
        source_size = _require_positive_integer(
            payload["sourceSizeBytes"],
            "sourceSizeBytes",
        )
        if source_size > MAX_SOURCE_BYTES:
            raise HelperError("source exceeds the fixed byte limit")
        if (
            source_sha != marker.get("sourceSha256")
            or source_size != marker.get("sourceSizeBytes")
        ):
            raise HelperError("source metadata does not match the attempt marker")
        input_root = workspace / "input"
        destination = input_root / "model.ifc"
        partial = input_root / "model.ifc.part"
        _require_within(input_root, destination)
        _require_within(input_root, partial)
        input_descriptor = _open_private_directory(input_root)
        if _entry_exists(input_descriptor, "model.ifc"):
            os.close(input_descriptor)
            raise HelperError("exact source is already imported")
        if _entry_exists(input_descriptor, "model.ifc.part"):
            os.close(input_descriptor)
            raise HelperError("exact source import is already in progress")
        flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
        flags |= getattr(os, "O_NOFOLLOW", 0)
        try:
            descriptor = os.open(
                "model.ifc.part",
                flags,
                0o600,
                dir_fd=input_descriptor,
            )
        except OSError as error:
            os.close(input_descriptor)
            raise HelperError("exact source staging file cannot be created") from error
        completed = False
        verification_descriptor: int | None = None
        digest = hashlib.sha256()
        header = bytearray()
        remaining = source_size
        try:
            with os.fdopen(descriptor, "wb") as output:
                while remaining:
                    chunk = source_stream.read(min(STREAM_CHUNK_BYTES, remaining))
                    if not isinstance(chunk, bytes) or not chunk:
                        raise HelperError("source length is shorter than declared")
                    if len(chunk) > remaining:
                        raise HelperError("source length is longer than declared")
                    if len(header) < 12:
                        header.extend(chunk[: 12 - len(header)])
                    output.write(chunk)
                    digest.update(chunk)
                    remaining -= len(chunk)
                extra = source_stream.read(1)
                if not isinstance(extra, bytes):
                    raise HelperError("source stream must contain binary bytes")
                if extra:
                    raise HelperError("source length is longer than declared")
                output.flush()
                os.fsync(output.fileno())
                os.fchmod(output.fileno(), 0o400)
                os.fsync(output.fileno())
                verification_descriptor = os.dup(output.fileno())
            if bytes(header) != b"ISO-10303-21":
                raise HelperError("exact IFC source has an invalid file header")
            if digest.hexdigest() != source_sha:
                raise HelperError("exact IFC source digest does not match")
            if _entry_exists(input_descriptor, "model.ifc"):
                raise HelperError("exact source is already imported")
            os.replace(
                "model.ifc.part",
                "model.ifc",
                src_dir_fd=input_descriptor,
                dst_dir_fd=input_descriptor,
            )
            os.fsync(input_descriptor)
            if verification_descriptor is None:
                raise HelperError("exact source import could not be verified")
            imported = os.fstat(verification_descriptor)
            linked = os.stat(
                "model.ifc",
                dir_fd=input_descriptor,
                follow_symlinks=False,
            )
            if (
                not stat.S_ISREG(imported.st_mode)
                or imported.st_nlink != 1
                or imported.st_dev != linked.st_dev
                or imported.st_ino != linked.st_ino
            ):
                raise HelperError("exact source must be one private regular file")
            completed = True
        finally:
            if verification_descriptor is not None:
                os.close(verification_descriptor)
            if not completed:
                try:
                    os.unlink("model.ifc.part", dir_fd=input_descriptor)
                except FileNotFoundError:
                    pass
            os.close(input_descriptor)
        return {
            "state": "SOURCE_IMPORTED",
            "attemptHandle": marker["attemptHandle"],
            "markerDigest": marker["markerDigest"],
            "sourceSha256": source_sha,
            "sourceSizeBytes": source_size,
        }

    def _status(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields_with_optional_proof(payload, BOUND_FIELDS)
        workspace, marker = self._load_bound_marker(payload, active=True)
        inspected = self._verify_host_container_proof(
            payload,
            marker,
            allow_pending_without_proof=True,
        )
        self._resume_pending_container_removal(workspace, marker)
        if marker.get("state") == "QUARANTINE_PENDING":
            raise HelperError("attempt quarantine is pending exact replay")
        if marker.get("state") == "PREPARED" and marker.get("containerIdDigest") is None:
            return {
                "state": "PREPARED",
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
                "exitCode": None,
            }
        if marker.get("state") in {
            "CONTAINER_STAGING_PENDING",
            "CONTAINER_PROOF_PENDING",
        } and inspected is None:
            # Status must never turn a crash-window marker into an adopted
            # executable container, even if a host proof happens to be present.
            # The next run call will either prove+remove it or fail closed.
            return {
                "state": "PREPARED",
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
                "exitCode": None,
            }
        if marker.get("containerRemoved") is True:
            return {
                "state": (
                    "SUCCEEDED"
                    if marker.get("state") == "EXPORTED"
                    else marker["state"]
                ),
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
                "exitCode": marker.get("exitCode"),
            }
        if inspected is None:
            raise HelperError("container host proof is required")
        state = inspected.get("State")
        if not isinstance(state, dict):
            raise HelperError("container state is missing")
        docker_state = state.get("Status")
        exit_code = state.get("ExitCode")
        if marker.get("state") == "EXPORTED":
            if docker_state != "exited" or exit_code != 0:
                raise HelperError("exported container terminal state changed")
            return self._container_run_response(marker, "SUCCEEDED")
        if docker_state in {"running", "paused", "restarting"}:
            public_state = "RUNNING"
        elif docker_state == "created":
            public_state = "PREPARED"
        elif docker_state == "exited" and exit_code == 0:
            self._complete_successful_output_import(
                workspace,
                marker,
                inspected["Id"],
            )
            return {
                "state": "SUCCEEDED",
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
                "exitCode": 0,
            }
        elif docker_state in {"exited", "dead", "removing"}:
            self._begin_container_removal(workspace, marker, "FAILED")
            marker["exitCode"] = exit_code
            self._resume_pending_container_removal(workspace, marker)
            public_state = "FAILED"
        else:
            raise HelperError("container returned an unsupported state")
        if (
            marker.get("state") != "EXPORTED"
            and public_state in {"SUCCEEDED", "FAILED"}
            and marker.get("state") != public_state
        ):
            marker["state"] = public_state
            marker["exitCode"] = exit_code
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
        return {
            "state": public_state,
            "attemptHandle": marker["attemptHandle"],
            "containerName": marker["containerName"],
            "markerDigest": marker["markerDigest"],
            "exitCode": exit_code if docker_state == "exited" else None,
        }

    def _cancel(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields_with_optional_proof(payload, BOUND_FIELDS)
        workspace, marker = self._load_bound_marker(payload, active=True)
        if marker.get("state") in {
            "CONTAINER_STAGING_PENDING",
            "CONTAINER_PROOF_PENDING",
        }:
            return self._cancel_pending_container(workspace, marker, payload)
        self._verify_host_container_proof(payload, marker)
        self._resume_pending_container_removal(workspace, marker)
        if (
            marker.get("containerIdDigest") is not None
            and marker.get("containerRemoved") is not True
        ):
            self._begin_container_removal(workspace, marker, "CANCELED")
            self._resume_pending_container_removal(workspace, marker)
            _release_fd_keeper(
                workspace,
                marker,
                self.effective_ids()[0],
                allow_missing=True,
            )
        marker["state"] = "CANCELED"
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        return {
            "state": "CANCELED",
            "attemptHandle": marker["attemptHandle"],
            "containerName": marker["containerName"],
            "markerDigest": marker["markerDigest"],
        }

    def _cancel_pending_container(
        self,
        workspace: Path,
        marker: dict[str, Any],
        payload: Mapping[str, Any],
    ) -> dict[str, Any]:
        expected_spec_digest, expected_id_digest = _require_container_proof(payload)
        if marker.get("state") == "CONTAINER_STAGING_PENDING":
            if expected_spec_digest is not None or expected_id_digest is not None:
                raise HelperError("staging attempt cannot carry container proof")
            self._reset_staging_resources(marker)
            marker["stagingContainerRemoved"] = True
            marker["containerRemoved"] = True
            marker["volumesRemoved"] = True
            marker["state"] = "CANCELED"
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
            return {
                "state": "CANCELED",
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
            }
        marker_spec_digest = marker.get("containerSpecDigest")
        marker_id_digest = marker.get("containerIdDigest")
        if expected_spec_digest is not None and (
            expected_spec_digest != marker_spec_digest
            or expected_id_digest != marker_id_digest
        ):
            raise HelperError("container does not match the durable host proof")
        inspected = self._inspect_named_container(marker)
        if inspected is not None:
            observed_spec_digest = self._require_observed_container_security_spec(
                marker,
                inspected,
            )
            observed_id_digest = hashlib.sha256(
                inspected["Id"].encode("utf-8")
            ).hexdigest()
            if (
                observed_spec_digest != marker_spec_digest
                or (
                    marker_id_digest is not None
                    and observed_id_digest != marker_id_digest
                )
                or (
                    expected_id_digest is not None
                    and observed_id_digest != expected_id_digest
                )
            ):
                raise HelperError("container does not match the durable host proof")
            if expected_spec_digest is not None:
                # A proof-bound cancel may be replaying after docker start
                # succeeded but before RUNNING was committed.  Persist the
                # cleanup intent before stopping the exact proved container so
                # another helper invocation can finish the same removal.
                self._begin_container_removal(workspace, marker, "CANCELED")
                self._resume_pending_container_removal(workspace, marker)
                return {
                    "state": "CANCELED",
                    "attemptHandle": marker["attemptHandle"],
                    "containerName": marker["containerName"],
                    "markerDigest": marker["markerDigest"],
                }
            self._remove_recovery_container(marker, inspected)
        self._remove_staging_container(marker)
        self._remove_attempt_volume(marker, "OUTPUT")
        self._remove_attempt_volume(marker, "INPUT")
        _release_fd_keeper(
            workspace,
            marker,
            self.effective_ids()[0],
            allow_missing=True,
        )
        marker["containerRemoved"] = True
        marker["stagingContainerRemoved"] = True
        marker["volumesRemoved"] = True
        marker["state"] = "CANCELED"
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        return {
            "state": "CANCELED",
            "attemptHandle": marker["attemptHandle"],
            "containerName": marker["containerName"],
            "markerDigest": marker["markerDigest"],
        }

    def _quarantine(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields_with_optional_proof(
            payload,
            CLEANUP_AUTHORIZATION_FIELDS,
        )
        authorization_digest = _require_digest(
            payload["cleanupAuthorizationDigest"], "cleanupAuthorizationDigest"
        )
        attempt = _require_attempt(payload["attemptHandle"])
        active_parent = self.root / "active"
        quarantine_parent = self.root / "quarantine"
        active_fd = _open_private_directory(active_parent)
        quarantine_fd = _open_private_directory(quarantine_parent)
        try:
            active_exists = _entry_exists(active_fd, attempt)
            quarantined_exists = _entry_exists(quarantine_fd, attempt)
            if active_exists and quarantined_exists:
                raise HelperError("attempt exists in both active and quarantine roots")
            if not active_exists and quarantined_exists:
                _, existing = self._load_bound_marker(payload, active=False)
                self._verify_host_container_proof(payload, existing)
                if (
                    existing.get("state") != "QUARANTINED"
                    or existing.get("cleanupAuthorizationDigest")
                    != authorization_digest
                ):
                    raise HelperError("cleanup authorization digest does not match")
                if existing.get("quarantineSourceState") not in {
                    "SUCCEEDED",
                    "FAILED",
                    "CANCELED",
                    "EXPORTED",
                }:
                    raise HelperError("quarantine intent does not bind a terminal state")
                if (
                    existing.get("containerIdDigest") is not None
                    and self._inspect_bound_container_for_cleanup(existing) is not None
                ):
                    raise HelperError("quarantined marker still has a container")
                os.fsync(active_fd)
                os.fsync(quarantine_fd)
                return {
                    "state": "QUARANTINED",
                    "attemptHandle": existing["attemptHandle"],
                    "markerDigest": existing["markerDigest"],
                    "cleanupAuthorizationDigest": authorization_digest,
                }
            workspace, marker = self._load_bound_marker(payload, active=True)
            self._verify_host_container_proof(payload, marker)
            self._resume_pending_container_removal(workspace, marker)
            terminal_states = {
                "SUCCEEDED",
                "FAILED",
                "CANCELED",
                "EXPORTED",
            }
            state = marker.get("state")
            if state in terminal_states:
                marker["quarantineSourceState"] = state
                marker["state"] = "QUARANTINE_PENDING"
                marker["cleanupAuthorizationDigest"] = authorization_digest
                _write_json_atomic(workspace / ".attempt-marker.json", marker)
                _fsync_directory(workspace)
                state = "QUARANTINE_PENDING"
            elif state in {"QUARANTINE_PENDING", "QUARANTINED"}:
                if (
                    marker.get("cleanupAuthorizationDigest")
                    != authorization_digest
                ):
                    raise HelperError("cleanup authorization digest does not match")
                if marker.get("quarantineSourceState") not in terminal_states:
                    raise HelperError("quarantine intent does not bind a terminal state")
            else:
                raise HelperError("only a terminal attempt can be quarantined")

            if state == "QUARANTINE_PENDING" and marker.get(
                "containerIdDigest"
            ) is not None:
                self._remove_all_runtime_resources(marker)
            elif state == "QUARANTINED" and marker.get(
                "containerIdDigest"
            ) is not None:
                if self._inspect_bound_container_for_cleanup(marker) is not None:
                    raise HelperError("quarantined marker still has a container")
                if (
                    self._inspect_staging_container(marker) is not None
                    or self._inspect_named_volume(marker, "INPUT") is not None
                    or self._inspect_named_volume(marker, "OUTPUT") is not None
                ):
                    raise HelperError("quarantined marker still has runtime resources")

            if state == "QUARANTINE_PENDING":
                marker["state"] = "QUARANTINED"
                _write_json_atomic(workspace / ".attempt-marker.json", marker)
                _fsync_directory(workspace)

            if _entry_exists(quarantine_fd, attempt):
                raise HelperError("quarantined attempt already exists")
            os.rename(
                attempt,
                attempt,
                src_dir_fd=active_fd,
                dst_dir_fd=quarantine_fd,
            )
            os.fsync(active_fd)
            os.fsync(quarantine_fd)
            return {
                "state": "QUARANTINED",
                "attemptHandle": marker["attemptHandle"],
                "markerDigest": marker["markerDigest"],
                "cleanupAuthorizationDigest": authorization_digest,
            }
        finally:
            os.close(active_fd)
            os.close(quarantine_fd)

    def _bind_cleanup(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields_with_optional_proof(
            payload,
            CLEANUP_AUTHORIZATION_FIELDS,
        )
        authorization_digest = _require_digest(
            payload["cleanupAuthorizationDigest"], "cleanupAuthorizationDigest"
        )
        attempt = _require_attempt(payload["attemptHandle"])
        active_parent = self.root / "active"
        quarantine_parent = self.root / "quarantine"
        active_fd = _open_private_directory(active_parent)
        quarantine_fd = _open_private_directory(quarantine_parent)
        try:
            active_exists = _entry_exists(active_fd, attempt)
            quarantined_exists = _entry_exists(quarantine_fd, attempt)
            if active_exists == quarantined_exists:
                raise HelperError(
                    "cleanup binding requires one exact attempt workspace"
                )
            workspace, marker = self._load_bound_marker(
                payload,
                active=active_exists,
            )
            self._verify_host_container_proof(
                payload,
                marker,
                allow_pending_without_proof=True,
            )
            if marker.get("state") != "QUARANTINE_PENDING":
                return {
                    "state": "BOUND_FOR_CLEANUP",
                    "attemptHandle": marker["attemptHandle"],
                    "containerName": marker["containerName"],
                    "markerDigest": marker["markerDigest"],
                    "cleanupAuthorizationDigest": authorization_digest,
                }
            if marker.get("quarantineSourceState") not in {
                "SUCCEEDED",
                "FAILED",
                "CANCELED",
                "EXPORTED",
            }:
                raise HelperError("quarantine intent does not bind a terminal state")
            tombstone = (
                self.root / "deletion-tombstones" / f"{attempt}.json"
            )
            _require_within(self.root / "deletion-tombstones", tombstone)
            if _lexists(tombstone):
                raise HelperError(
                    "cleanup authorization cannot rotate after deletion started"
                )
            marker["cleanupAuthorizationDigest"] = authorization_digest
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
            return {
                "state": "BOUND_FOR_CLEANUP",
                "attemptHandle": marker["attemptHandle"],
                "containerName": marker["containerName"],
                "markerDigest": marker["markerDigest"],
                "cleanupAuthorizationDigest": authorization_digest,
            }
        finally:
            os.close(active_fd)
            os.close(quarantine_fd)

    def _delete(self, payload: dict[str, Any]) -> dict[str, Any]:
        receipt = _require_deletion_receipt_identity(payload)
        attempt = receipt["attemptHandle"]
        authorization_digest = receipt["cleanupAuthorizationDigest"]
        self._require_private_ext4_root()
        tombstone_root = self.root / "deletion-tombstones"
        _ensure_private_directory(tombstone_root)
        tombstone_path = tombstone_root / f"{attempt}.json"
        _require_within(tombstone_root, tombstone_path)
        if _lexists(tombstone_path):
            existing = _read_private_json_object(tombstone_path, 64 * 1024)
            existing_receipt = {key: existing.get(key) for key in receipt}
            if existing_receipt != receipt or existing.get("state") not in {
                "DELETE_PENDING",
                "DELETED",
            }:
                raise HelperError("deletion receipt does not match this request")
            if existing["state"] == "DELETED":
                return _deleted_result(receipt)
            workspace_device = _require_filesystem_identity(
                existing.get("workspaceDevice"),
                "workspaceDevice",
            )
            workspace_inode = _require_filesystem_identity(
                existing.get("workspaceInode"),
                "workspaceInode",
            )
        else:
            workspace, marker = self._load_bound_marker(payload, active=False)
            if marker.get("state") != "QUARANTINED":
                raise HelperError("only a quarantined attempt can be deleted")
            if marker.get("cleanupAuthorizationDigest") != authorization_digest:
                raise HelperError("cleanup authorization digest does not match")
            _reject_unsafe_tree(workspace)
            quarantine_fd = _open_private_directory(self.root / "quarantine")
            try:
                workspace_device, workspace_inode = _directory_identity_at(
                    quarantine_fd,
                    attempt,
                )
            finally:
                os.close(quarantine_fd)
            _write_json_atomic(
                tombstone_path,
                {
                    **receipt,
                    "state": "DELETE_PENDING",
                    "workspaceDevice": workspace_device,
                    "workspaceInode": workspace_inode,
                },
            )
            _fsync_directory(tombstone_root)

        workspace = self.root / "quarantine" / attempt
        _require_within(self.root / "quarantine", workspace)
        quarantine_fd = _open_private_directory(self.root / "quarantine")
        try:
            if _entry_exists(quarantine_fd, attempt):
                try:
                    _rmtree_private_at(
                        quarantine_fd,
                        attempt,
                        expected_device=workspace_device,
                        expected_inode=workspace_inode,
                    )
                    os.fsync(quarantine_fd)
                except OSError as error:
                    raise HelperError("cleanup could not complete safely") from error
        finally:
            os.close(quarantine_fd)

        _write_json_atomic(tombstone_path, {**receipt, "state": "DELETED"})
        _fsync_directory(tombstone_root)
        return _deleted_result(receipt)

    def _deletion_receipt(self, payload: dict[str, Any]) -> dict[str, Any]:
        receipt = _require_deletion_receipt_identity(payload)
        self._require_private_ext4_root()
        located = self._load_deletion_record(receipt)
        if located is None:
            return {**receipt, "state": "MISSING"}
        return _deletion_receipt_result(located)

    def _acknowledge_deletion(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields(payload, DELETION_ACK_FIELDS)
        acknowledgement_digest = _require_digest(
            payload["dataHubAcknowledgementDigest"],
            "dataHubAcknowledgementDigest",
        )
        receipt = _require_deletion_receipt_identity(
            {key: payload[key] for key in DELETE_FIELDS}
        )
        self._require_private_ext4_root()
        existing = self._load_deletion_record(receipt)
        if existing is None or existing.get("state") == "DELETE_PENDING":
            raise HelperError("only a completed deletion receipt can be acknowledged")
        acknowledged = {
            **receipt,
            "state": "ACKNOWLEDGED",
            "dataHubAcknowledgementDigest": acknowledgement_digest,
        }
        if existing.get("state") == "ACKNOWLEDGED":
            if existing != acknowledged:
                raise HelperError("deletion acknowledgement does not match this request")
            return _deletion_receipt_result(existing)
        if existing.get("state") != "DELETED":
            raise HelperError("only a completed deletion receipt can be acknowledged")

        acknowledgement_root = self.root / "deletion-acknowledgements"
        _ensure_private_directory(acknowledgement_root)
        acknowledgement_path = acknowledgement_root / f"{receipt['attemptHandle']}.json"
        _write_json_atomic(acknowledgement_path, acknowledged)
        _fsync_directory(acknowledgement_root)

        tombstone_root = self.root / "deletion-tombstones"
        tombstone_fd = _open_private_directory(tombstone_root)
        try:
            os.unlink(
                f"{receipt['attemptHandle']}.json",
                dir_fd=tombstone_fd,
            )
            os.fsync(tombstone_fd)
        except FileNotFoundError:
            # A prior exact ACK may have cleared the tombstone before its reply
            # was observed.  The durable acknowledgement above is authoritative.
            pass
        finally:
            os.close(tombstone_fd)
        return _deletion_receipt_result(acknowledged)

    def _load_deletion_record(
        self,
        receipt: dict[str, Any],
    ) -> dict[str, Any] | None:
        attempt = receipt["attemptHandle"]
        for directory_name in (
            "deletion-tombstones",
            "deletion-acknowledgements",
        ):
            root = self.root / directory_name
            if not _lexists(root):
                continue
            root_fd = _open_private_directory(root)
            try:
                if not _entry_exists(root_fd, f"{attempt}.json"):
                    continue
            finally:
                os.close(root_fd)
            record = _read_private_json_object(root / f"{attempt}.json", 64 * 1024)
            exact = {key: record.get(key) for key in receipt}
            if exact != receipt:
                raise HelperError("deletion receipt does not match this request")
            state = record.get("state")
            if directory_name == "deletion-tombstones" and state not in {
                "DELETE_PENDING",
                "DELETED",
            }:
                raise HelperError("deletion receipt state is invalid")
            if directory_name == "deletion-acknowledgements" and state != "ACKNOWLEDGED":
                raise HelperError("deletion receipt state is invalid")
            return record
        return None

    def export_member(
        self,
        payload: dict[str, Any],
        stdout: BinaryIO,
    ) -> None:
        _require_fields_with_optional_proof(
            payload,
            EXPORT_MEMBER_FIELDS - CONTAINER_PROOF_FIELDS,
        )
        workspace, marker = self._load_bound_marker(payload, active=True)
        self._verify_host_container_proof(payload, marker)
        if marker.get("state") != "EXPORTED":
            raise HelperError("only the current exported package can be read")
        slot = payload["slot"]
        file_name = payload["fileName"]
        expected_size = _require_positive_integer(
            payload["expectedSizeBytes"], "expectedSizeBytes"
        )
        expected_sha = _require_digest(
            payload["expectedSha256"], "expectedSha256"
        )
        contracts = {
            artifact_slot: (artifact_name, artifact_mime, max_bytes)
            for artifact_slot, artifact_name, artifact_mime, max_bytes in ARTIFACTS
        }
        contracts["CANDIDATE_MANIFEST"] = (
            "manifest.json",
            "application/json",
            32 * 1024 * 1024,
        )
        if (
            not isinstance(slot, str)
            or not isinstance(file_name, str)
            or slot not in contracts
            or file_name != contracts[slot][0]
            or expected_size > contracts[slot][2]
        ):
            raise HelperError("package member binding does not match")

        output = workspace / "output"
        _require_within(workspace, output)
        _reject_symlink(output)
        inventory = _load_exported_inventory(output)
        if marker.get("inventoryDigest") != inventory["inventoryDigest"]:
            raise HelperError("current exported package identity does not match")
        bound_member = inventory["members"].get(slot)
        if bound_member != {
            "fileName": file_name,
            "sizeBytes": expected_size,
            "contentSha256": expected_sha,
        }:
            raise HelperError("package member binding does not match")

        member_path = output / file_name
        _require_within(output, member_path)
        _stream_private_regular_file(
            member_path,
            stdout,
            expected_size=expected_size,
            expected_sha256=expected_sha,
        )

    def _export_package(self, payload: dict[str, Any]) -> dict[str, Any]:
        _require_fields_with_optional_proof(
            payload,
            EXPORT_FIELDS - CONTAINER_PROOF_FIELDS,
        )
        workspace, marker = self._load_bound_marker(payload, active=True)
        self._verify_host_container_proof(payload, marker)
        if marker.get("state") not in {"SUCCEEDED", "EXPORTED"}:
            raise HelperError("only a successful attempt can export a package")
        if payload["providerId"] != "THAT_OPEN_FRAGMENTS":
            raise HelperError("providerId is not supported")
        engine_version = _require_safe_version(payload["engineVersion"], "engineVersion")
        web_ifc_version = _require_safe_version(
            payload["webIfcVersion"], "webIfcVersion"
        )
        worker_build_id = payload["workerBuildId"]
        if not isinstance(worker_build_id, str) or not PINNED_DIGEST.fullmatch(
            worker_build_id
        ):
            raise HelperError("workerBuildId must be an immutable worker fingerprint")
        config_parameters, _config_bytes, config_digest = _require_config_binding(
            payload
        )
        if marker.get("configDigest") != config_digest:
            raise HelperError("config digest does not match the frozen attempt")
        if (
            engine_version != SUPPORTED_FRAGMENTS_VERSION
            or web_ifc_version != SUPPORTED_WEB_IFC_VERSION
        ):
            raise HelperError("export metadata does not match the supported config")
        replay = marker.get("state") == "EXPORTED"
        export_identity = {
            "exportProviderId": payload["providerId"],
            "exportEngineVersion": engine_version,
            "exportWebIfcVersion": web_ifc_version,
            "exportWorkerBuildId": worker_build_id,
        }
        if replay and any(
            marker.get(key) != value for key, value in export_identity.items()
        ):
            raise HelperError("export metadata does not match the frozen package")
        output = workspace / "output"
        _reject_links_recursively(output)
        allowed_names = {artifact[1] for artifact in ARTIFACTS} | {"manifest.json"}
        actual_names = {entry.name for entry in output.iterdir()}
        if not actual_names <= allowed_names:
            raise HelperError("output contains a non-standard package file")
        members: list[dict[str, Any]] = []
        parsed_json: dict[str, Any] = {}
        total_size = 0
        for slot, file_name, mime_type, max_bytes in ARTIFACTS:
            path = output / file_name
            _require_regular_file(path)
            size = path.stat().st_size
            if size < 1 or size > max_bytes:
                raise HelperError("package member size is outside its fixed limit")
            total_size += size
            if total_size > 1024 * 1024 * 1024:
                raise HelperError("package total size exceeds its fixed limit")
            if mime_type == "application/json":
                parsed_json[file_name] = _read_strict_json_object(path, max_bytes)
            elif mime_type == "image/png":
                with path.open("rb") as stream:
                    if stream.read(8) != b"\x89PNG\r\n\x1a\n":
                        raise HelperError("package image is not a PNG")
            members.append(
                {
                    "slot": slot,
                    "path": file_name,
                    "mimeType": mime_type,
                    "checksum": _file_digest(path),
                    "sizeBytes": size,
                }
            )
        component_index = parsed_json["component-index.json"].get("components")
        metadata = parsed_json["model-metadata.json"]
        if not isinstance(component_index, list) or not component_index:
            raise HelperError("component index must contain at least one component")
        component_count = metadata.get("componentCount")
        if (
            isinstance(component_count, bool)
            or not isinstance(component_count, int)
            or component_count != len(component_index)
        ):
            raise HelperError("component count does not match the component index")
        ifc_schema = metadata.get("ifcSchema")
        if not isinstance(ifc_schema, str) or not SAFE_VERSION.fullmatch(ifc_schema):
            raise HelperError("model metadata contains an invalid IFC schema")
        manifest = {
            "manifestSchemaVersion": "bim-lw-artifact-set/1",
            "checksumAlgorithm": "SHA-256",
            "profile": "BIM_VIEW",
            "publicationState": "CANDIDATE_UNBOUND",
            "readyForThumbnail": True,
            "readyForQuick3d": True,
            "readyForBimView": False,
            "binding": {
                "state": "UNBOUND_CANDIDATE",
                "revisionId": None,
                "artifactSetId": None,
            },
            "converter": {
                "name": "THAT_OPEN_FRAGMENTS",
                "version": engine_version,
                "webIfcVersion": web_ifc_version,
                "workerBuildId": worker_build_id,
            },
            "config": {"hash": config_digest, "parameters": config_parameters},
            "source": {
                "format": "IFC",
                "ifcSchema": ifc_schema,
                "checksum": marker["sourceSha256"],
                "sizeBytes": marker["sourceSizeBytes"],
            },
            "componentCoverage": {
                "complete": True,
                "sourceGeometryComponents": component_count,
                "expectedGeometryComponents": component_count,
                "mappedGeometryComponents": component_count,
                "excludedNonPickableComponents": 0,
                "exclusionPolicy": "IFC_VOID_FEATURES_V1",
                "excludedComponents": [],
                "evidenceSource": "IFCOPENSHELL",
            },
            "artifacts": members,
        }
        manifest_path = output / "manifest.json"
        manifest_bytes = _json_bytes(manifest)
        if replay:
            _require_regular_file(manifest_path)
            try:
                current_manifest = manifest_path.read_bytes()
            except OSError as error:
                raise HelperError("exported package cannot be re-read") from error
            if current_manifest != manifest_bytes:
                raise HelperError("package contents changed after export")
        else:
            _write_json_atomic(manifest_path, manifest)
        manifest_member = {
            "slot": "CANDIDATE_MANIFEST",
            "path": "manifest.json",
            "mimeType": "application/json",
            "checksum": hashlib.sha256(manifest_bytes).hexdigest(),
            "sizeBytes": len(manifest_bytes),
        }
        upload_members = [
            {
                "slot": member["slot"],
                "fileName": member["path"],
                "sizeBytes": member["sizeBytes"],
                "contentSha256": member["checksum"],
                "mimeType": (
                    "application/octet-stream"
                    if member["slot"] == "FRAGMENTS_MODEL"
                    else member["mimeType"]
                ),
            }
            for member in members
        ]
        upload_members.append(
            {
                "slot": manifest_member["slot"],
                "fileName": manifest_member["path"],
                "sizeBytes": manifest_member["sizeBytes"],
                "contentSha256": manifest_member["checksum"],
                "mimeType": manifest_member["mimeType"],
            }
        )
        inventory_input = "".join(
            "|" + member["slot"] + ":" + member["contentSha256"]
            for member in sorted(upload_members, key=lambda member: member["slot"])
        )
        inventory_digest = hashlib.sha256(inventory_input.encode("utf-8")).hexdigest()
        if replay and marker.get("inventoryDigest") != inventory_digest:
            raise HelperError("package contents changed after export")
        marker["state"] = "EXPORTED"
        marker["inventoryDigest"] = inventory_digest
        marker.update(export_identity)
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        return {
            "state": "EXPORTED",
            "attemptHandle": marker["attemptHandle"],
            "markerDigest": marker["markerDigest"],
            "inventoryDigest": inventory_digest,
            "members": upload_members,
        }

    def _container_security_spec(
        self,
        effective_uid: int,
        effective_gid: int,
        bound_source: Path,
        config_path: Path,
        model_id_path: Path,
        output: Path,
    ) -> dict[str, Any]:
        del bound_source, config_path, model_id_path, output
        runtime_identity = self._require_docker_runtime_identity(
            effective_uid,
            effective_gid,
        )
        return {
            "schema": "zhuoyu-bim-container-spec/3",
            "stagingMode": "ROOTLESS_DOCKER_ARCHIVE_STAGING_V1",
            "image": self.image_ref,
            "networkMode": "none",
            "ipcMode": "none",
            "readonlyRootfs": True,
            "capDrop": ["ALL"],
            "securityOpt": ["no-new-privileges"],
            "pidsLimit": 256,
            "memoryBytes": 8 * 1024 * 1024 * 1024,
            "memorySwapBytes": 8 * 1024 * 1024 * 1024,
            "nanoCpus": 4_000_000_000,
            "runtimeIsolationMode": runtime_identity["mode"],
            "daemonIdentityDigest": runtime_identity["daemonIdentityDigest"],
            "daemonServerVersion": runtime_identity["daemonServerVersion"],
            "user": runtime_identity["user"],
            "tmpfs": {"/tmp": "rw,noexec,nosuid,nodev,size=256m"},
            "mounts": [
                {
                    "type": "volume",
                    "role": "INPUT",
                    "destination": "/input",
                    "readOnly": True,
                },
                {
                    "type": "volume",
                    "role": "OUTPUT",
                    "destination": "/output",
                    "readOnly": False,
                },
            ],
            "entrypoint": ["/opt/zhuoyu/bin/convert-ifc"],
            "command": ["/input/model.ifc", "/output"],
        }

    def _require_container_security_spec(
        self,
        marker: dict[str, Any],
        runtime_identity: Mapping[str, str] | None = None,
    ) -> dict[str, Any]:
        spec = marker.get("containerSpec")
        digest = marker.get("containerSpecDigest")
        if (
            not isinstance(spec, dict)
            or not isinstance(digest, str)
            or not DIGEST.fullmatch(digest)
            or _json_digest(spec) != digest
        ):
            raise HelperError("container security specification is not durable")
        effective_uid, effective_gid = self.effective_ids()
        current_runtime_identity = (
            self._require_docker_runtime_identity(effective_uid, effective_gid)
            if runtime_identity is None
            else runtime_identity
        )
        workspace = self.root / "active" / marker["attemptHandle"]
        mounts = spec.get("mounts")
        fixed = {
            "schema": "zhuoyu-bim-container-spec/3",
            "stagingMode": "ROOTLESS_DOCKER_ARCHIVE_STAGING_V1",
            "image": self.image_ref,
            "networkMode": "none",
            "ipcMode": "none",
            "readonlyRootfs": True,
            "capDrop": ["ALL"],
            "securityOpt": ["no-new-privileges"],
            "pidsLimit": 256,
            "memoryBytes": 8 * 1024 * 1024 * 1024,
            "memorySwapBytes": 8 * 1024 * 1024 * 1024,
            "nanoCpus": 4_000_000_000,
            "runtimeIsolationMode": current_runtime_identity["mode"],
            "daemonIdentityDigest": current_runtime_identity[
                "daemonIdentityDigest"
            ],
            "daemonServerVersion": current_runtime_identity[
                "daemonServerVersion"
            ],
            "user": current_runtime_identity["user"],
            "tmpfs": {"/tmp": "rw,noexec,nosuid,nodev,size=256m"},
            "entrypoint": ["/opt/zhuoyu/bin/convert-ifc"],
            "command": ["/input/model.ifc", "/output"],
        }
        if spec.get("runtimeIsolationMode") != current_runtime_identity["mode"]:
            raise HelperError("Docker runtime isolation mode changed")
        if (
            spec.get("daemonIdentityDigest")
            != current_runtime_identity["daemonIdentityDigest"]
        ):
            raise HelperError("Docker daemon identity changed")
        if (
            spec.get("daemonServerVersion")
            != current_runtime_identity["daemonServerVersion"]
        ):
            raise HelperError("Docker daemon version changed")
        if any(spec.get(key) != value for key, value in fixed.items()):
            raise HelperError("container security specification is not canonical")
        if not isinstance(mounts, list) or len(mounts) != 2:
            raise HelperError("container security specification has invalid mounts")
        expected_mounts = [
            {
                "type": "volume",
                "role": "INPUT",
                "destination": "/input",
                "readOnly": True,
            },
            {
                "type": "volume",
                "role": "OUTPUT",
                "destination": "/output",
                "readOnly": False,
            },
        ]
        if mounts != expected_mounts:
            raise HelperError("container security specification has invalid mounts")
        if set(spec) != {*fixed, "mounts"}:
            raise HelperError("container security specification has unknown fields")
        return spec

    def _require_docker_runtime_identity(
        self,
        effective_uid: int,
        effective_gid: int,
    ) -> dict[str, str]:
        if (
            isinstance(effective_uid, bool)
            or not isinstance(effective_uid, int)
            or effective_uid < 1
            or isinstance(effective_gid, bool)
            or not isinstance(effective_gid, int)
            or effective_gid < 1
        ):
            raise HelperError("converter helper must run as a dedicated non-root user")
        result = self.command_runner(
            [
                self.docker_path,
                "info",
                "--format",
                DOCKER_RUNTIME_IDENTITY_FORMAT,
            ],
            30,
        )
        if result.returncode != 0:
            raise HelperError("Docker runtime isolation could not be proved")
        try:
            runtime_proof = json.loads(result.stdout)
        except (json.JSONDecodeError, TypeError) as error:
            raise HelperError("Docker runtime isolation proof is invalid") from error
        if (
            not isinstance(runtime_proof, list)
            or len(runtime_proof) != 3
            or not isinstance(runtime_proof[1], str)
            or not DOCKER_ENGINE_ID.fullmatch(runtime_proof[1])
            or not isinstance(runtime_proof[2], str)
            or not SAFE_VERSION.fullmatch(runtime_proof[2])
        ):
            raise HelperError("Docker runtime isolation proof is invalid")
        security_options = runtime_proof[0]
        if (
            not isinstance(security_options, list)
            or not 1 <= len(security_options) <= 32
            or any(
                not isinstance(option, str)
                or not 1 <= len(option) <= 256
                or not DOCKER_SECURITY_OPTION.fullmatch(option)
                for option in security_options
            )
            or len(set(security_options)) != len(security_options)
        ):
            raise HelperError("Docker runtime isolation proof is invalid")
        if "name=rootless" not in security_options:
            raise HelperError("rootless Docker is required")
        return {
            "mode": ROOTLESS_RUNTIME_MODE,
            "user": "0:0",
            "daemonIdentityDigest": hashlib.sha256(
                runtime_proof[1].encode("ascii")
            ).hexdigest(),
            "daemonServerVersion": runtime_proof[2],
        }

    @staticmethod
    def _volume_name(marker: Mapping[str, Any], role: str) -> str:
        field = "inputVolumeName" if role == "INPUT" else "outputVolumeName"
        value = marker.get(field)
        if (
            role not in {"INPUT", "OUTPUT"}
            or not isinstance(value, str)
            or not DOCKER_RESOURCE_NAME.fullmatch(value)
        ):
            raise HelperError("container volume name is invalid")
        return value

    @staticmethod
    def _volume_labels(marker: Mapping[str, Any], role: str) -> dict[str, str]:
        return {
            "com.zhuoyu.bim.attempt": str(marker["attemptHandle"]),
            "com.zhuoyu.bim.marker-digest": str(marker["markerDigest"]),
            "com.zhuoyu.bim.container-spec-digest": str(
                marker["containerSpecDigest"]
            ),
            "com.zhuoyu.bim.volume-role": role,
        }

    def _decode_volume_identity(
        self,
        marker: Mapping[str, Any],
        role: str,
        inspected: Any,
    ) -> dict[str, Any]:
        if (
            not isinstance(inspected, list)
            or len(inspected) != 1
            or not isinstance(inspected[0], dict)
        ):
            raise HelperError("container volume identity is invalid")
        record = inspected[0]
        name = self._volume_name(marker, role)
        labels = self._volume_labels(marker, role)
        if (
            record.get("Name") != name
            or record.get("Driver") != VOLUME_DRIVER
            or record.get("Scope") != "local"
            or record.get("Labels") != labels
            or record.get("Options") not in (None, {})
        ):
            raise HelperError("container volume identity was substituted")
        identity = {
            "name": name,
            "driver": VOLUME_DRIVER,
            "scope": "local",
            "labels": labels,
        }
        identity["identityDigest"] = _json_digest(identity)
        frozen = marker.get(
            "inputVolumeIdentity" if role == "INPUT" else "outputVolumeIdentity"
        )
        if frozen is not None and frozen != identity:
            raise HelperError("container volume identity changed")
        return identity

    def _inspect_named_volume(
        self,
        marker: dict[str, Any],
        role: str,
    ) -> dict[str, Any] | None:
        self._require_container_security_spec(marker)
        name = self._volume_name(marker, role)
        result = self.command_runner(
            [self.docker_path, "volume", "inspect", name],
            30,
        )
        if result.returncode == 0:
            try:
                inspected = json.loads(result.stdout)
            except json.JSONDecodeError as error:
                raise HelperError("container volume identity is invalid") from error
            return self._decode_volume_identity(marker, role, inspected)
        absence = self.command_runner(
            [
                self.docker_path,
                "volume",
                "ls",
                "--quiet",
                "--filter",
                "name=^" + name + "$",
            ],
            30,
        )
        if absence.returncode != 0:
            raise HelperError("container volume absence could not be verified")
        if any(line.strip() for line in absence.stdout.splitlines()):
            raise HelperError("container volume inspection failed for a present volume")
        return None

    def _ensure_attempt_volume(
        self,
        marker: dict[str, Any],
        role: str,
    ) -> dict[str, Any]:
        existing = self._inspect_named_volume(marker, role)
        if existing is not None:
            return existing
        name = self._volume_name(marker, role)
        arguments = [
            self.docker_path,
            "volume",
            "create",
            "--driver",
            VOLUME_DRIVER,
        ]
        for key, value in self._volume_labels(marker, role).items():
            arguments.extend(["--label", key + "=" + value])
        arguments.append(name)
        self._require_container_security_spec(marker)
        created = self._execute(arguments, 30)
        if created.stdout.strip() != name:
            raise HelperError("container volume create returned an invalid identity")
        identity = self._inspect_named_volume(marker, role)
        if identity is None:
            raise HelperError("created container volume could not be verified")
        return identity

    @staticmethod
    def _staging_container_labels(marker: Mapping[str, Any]) -> dict[str, str]:
        return {
            "com.zhuoyu.bim.attempt": str(marker["attemptHandle"]),
            "com.zhuoyu.bim.lease-epoch": str(marker["leaseEpoch"]),
            "com.zhuoyu.bim.fencing-digest": str(
                marker["fencingTokenDigest"]
            ),
            "com.zhuoyu.bim.marker-digest": str(marker["markerDigest"]),
            "com.zhuoyu.bim.container-spec-digest": str(
                marker["containerSpecDigest"]
            ),
            "com.zhuoyu.bim.container-role": "INPUT_STAGER",
        }

    def _staging_container_create_arguments(
        self,
        marker: dict[str, Any],
    ) -> list[str]:
        spec = self._require_container_security_spec(marker)
        name = marker.get("stagingContainerName")
        if not isinstance(name, str) or not DOCKER_RESOURCE_NAME.fullmatch(name):
            raise HelperError("staging container name is invalid")
        create = [
            self.docker_path,
            "create",
            "--name",
            name,
            "--network",
            spec["networkMode"],
            "--ipc",
            spec["ipcMode"],
            "--read-only",
            "--cap-drop",
            "ALL",
            "--security-opt",
            "no-new-privileges",
            "--pids-limit",
            str(spec["pidsLimit"]),
            "--memory",
            "8g",
            "--memory-swap",
            "8g",
            "--cpus",
            "4.0",
            "--user",
            spec["user"],
            "--tmpfs",
            "/tmp:" + spec["tmpfs"]["/tmp"],
        ]
        for key, value in self._staging_container_labels(marker).items():
            create.extend(["--label", f"{key}={value}"])
        create.extend(
            [
                "--mount",
                "type=volume,src="
                + self._volume_name(marker, "INPUT")
                + ",dst=/input",
                "--entrypoint",
                "/bin/true",
                spec["image"],
            ]
        )
        return create

    def _inspect_staging_container(
        self,
        marker: dict[str, Any],
    ) -> dict[str, Any] | None:
        self._require_container_security_spec(marker)
        name = marker.get("stagingContainerName")
        if not isinstance(name, str) or not DOCKER_RESOURCE_NAME.fullmatch(name):
            raise HelperError("staging container name is invalid")
        result = self.command_runner(
            [self.docker_path, "inspect", "--type", "container", name],
            30,
        )
        if result.returncode != 0:
            absence = self.command_runner(
                [
                    self.docker_path,
                    "container",
                    "ls",
                    "--all",
                    "--no-trunc",
                    "--filter",
                    "name=^/" + name + "$",
                    "--format",
                    "{{.ID}}",
                ],
                30,
            )
            if absence.returncode != 0:
                raise HelperError(
                    "staging container absence could not be verified"
                )
            if any(line.strip() for line in absence.stdout.splitlines()):
                raise HelperError(
                    "staging container inspection failed for a present container"
                )
            return None
        try:
            decoded = json.loads(result.stdout)
        except json.JSONDecodeError as error:
            raise HelperError("staging container identity is invalid") from error
        if (
            not isinstance(decoded, list)
            or len(decoded) != 1
            or not isinstance(decoded[0], dict)
        ):
            raise HelperError("staging container identity is invalid")
        inspected = decoded[0]
        config = inspected.get("Config")
        host = inspected.get("HostConfig")
        mounts = inspected.get("Mounts")
        state = inspected.get("State")
        labels = config.get("Labels") if isinstance(config, dict) else None
        container_id = inspected.get("Id")
        expected_labels = self._staging_container_labels(marker)
        unexpected_control_label = (
            isinstance(labels, dict)
            and any(
                key.startswith("com.zhuoyu.bim.")
                and key not in expected_labels
                for key in labels
            )
        )
        expected_mount = {
            "Type": "volume",
            "Name": self._volume_name(marker, "INPUT"),
            "Driver": VOLUME_DRIVER,
            "Destination": "/input",
            "RW": True,
        }
        if (
            inspected.get("Name") != "/" + name
            or not isinstance(container_id, str)
            or not DIGEST.fullmatch(container_id)
            or not isinstance(config, dict)
            or config.get("Image") != self.image_ref
            or config.get("User") != marker["containerSpec"]["user"]
            or not isinstance(labels, dict)
            or any(
                labels.get(key) != value
                for key, value in expected_labels.items()
            )
            or unexpected_control_label
            or not isinstance(host, dict)
            or host.get("NetworkMode") != "none"
            or host.get("IpcMode") != "none"
            or host.get("ReadonlyRootfs") is not True
            or host.get("CapDrop") != ["ALL"]
            or host.get("SecurityOpt") != ["no-new-privileges"]
            or host.get("Privileged", False) is not False
            or not isinstance(mounts, list)
            or len(mounts) != 1
            or any(
                mount.get(key) != value
                for key, value in expected_mount.items()
                for mount in mounts
            )
            or not isinstance(state, dict)
            or state.get("Status") != "created"
        ):
            raise HelperError("staging container identity was substituted")
        frozen_digest = marker.get("stagingContainerIdDigest")
        observed_digest = hashlib.sha256(container_id.encode("ascii")).hexdigest()
        if frozen_digest is not None and frozen_digest != observed_digest:
            raise HelperError("staging container identity changed")
        return inspected

    def _copy_archive_to_container(
        self,
        container_id: str,
        destination: str,
        writer: Callable[[BinaryIO], Any],
        timeout_seconds: int,
    ) -> Any:
        if not DIGEST.fullmatch(container_id) or destination != "/input":
            raise HelperError("container archive destination is invalid")
        return self._run_archive_process(
            [self.docker_path, "cp", "-", container_id + ":" + destination],
            writer=writer,
            reader=None,
            timeout_seconds=timeout_seconds,
        )

    def _copy_archive_from_container(
        self,
        container_id: str,
        source: str,
        reader: Callable[[BinaryIO], Any],
        timeout_seconds: int,
    ) -> Any:
        if not DIGEST.fullmatch(container_id) or source not in {
            "/input/.",
            "/output/.",
        }:
            raise HelperError("container archive source is invalid")
        return self._run_archive_process(
            [self.docker_path, "cp", container_id + ":" + source, "-"],
            writer=None,
            reader=reader,
            timeout_seconds=timeout_seconds,
        )

    @staticmethod
    def _run_archive_process(
        arguments: list[str],
        *,
        writer: Callable[[BinaryIO], Any] | None,
        reader: Callable[[BinaryIO], Any] | None,
        timeout_seconds: int,
    ) -> Any:
        if (writer is None) == (reader is None):
            raise HelperError("container archive operation is invalid")
        errors: list[BaseException] = []
        results: list[Any] = []
        try:
            process = subprocess.Popen(
                arguments,
                stdin=subprocess.PIPE if writer is not None else subprocess.DEVNULL,
                stdout=subprocess.PIPE if reader is not None else subprocess.DEVNULL,
                stderr=subprocess.PIPE,
                env=_fixed_subprocess_environment(),
                close_fds=True,
            )
        except OSError as error:
            raise HelperError("container archive operation could not start") from error

        pipe = process.stdin if writer is not None else process.stdout
        if pipe is None or process.stderr is None:
            process.kill()
            process.wait()
            raise HelperError("container archive stream is unavailable")

        stderr = bytearray()
        stderr_overflow = threading.Event()

        def drain_stderr() -> None:
            try:
                while True:
                    chunk = process.stderr.read(64 * 1024)
                    if not chunk:
                        break
                    remaining = COMMAND_STDERR_MAX_BYTES - len(stderr)
                    if remaining > 0:
                        stderr.extend(chunk[:remaining])
                    if len(chunk) > remaining:
                        stderr_overflow.set()
                        try:
                            process.kill()
                        except OSError:
                            pass
            except BaseException as error:  # delivered to the owning thread
                errors.append(error)
            finally:
                try:
                    process.stderr.close()
                except OSError:
                    pass

        def transfer() -> None:
            try:
                callback = writer if writer is not None else reader
                assert callback is not None
                results.append(callback(pipe))
            except BaseException as error:  # delivered to the owning thread
                errors.append(error)
            finally:
                try:
                    pipe.close()
                except OSError:
                    pass

        transfer_thread = threading.Thread(target=transfer, daemon=True)
        stderr_thread = threading.Thread(target=drain_stderr, daemon=True)
        stderr_thread.start()
        transfer_thread.start()
        transfer_thread.join(timeout_seconds)
        if transfer_thread.is_alive():
            process.kill()
            process.wait()
            transfer_thread.join(2)
            stderr_thread.join(2)
            raise HelperError("container archive operation timed out")
        try:
            return_code = process.wait(timeout=max(1, timeout_seconds))
        except subprocess.TimeoutExpired as error:
            process.kill()
            process.wait()
            transfer_thread.join(2)
            stderr_thread.join(2)
            raise HelperError("container archive operation timed out") from error
        stderr_thread.join(2)
        if stderr_thread.is_alive():
            process.kill()
            process.wait()
            raise HelperError("container archive operation streams did not close")
        if stderr_overflow.is_set():
            raise HelperError("container archive operation output exceeded its limit")
        if errors:
            error = errors[0]
            if isinstance(error, HelperError):
                raise error
            raise HelperError("container archive transfer failed safely") from error
        if return_code != 0:
            raise HelperError("container archive operation failed")
        return results[0] if results else None

    def _remove_staging_container(
        self,
        marker: dict[str, Any],
    ) -> None:
        inspected = self._inspect_staging_container(marker)
        if inspected is not None:
            container_id = inspected["Id"]
            self._require_container_security_spec(marker)
            self._execute(
                [self.docker_path, "rm", "--force", "--volumes", container_id],
                30,
            )
        if self._inspect_staging_container(marker) is not None:
            raise HelperError("staging container could not be removed safely")

    def _remove_attempt_volume(
        self,
        marker: dict[str, Any],
        role: str,
    ) -> None:
        identity = self._inspect_named_volume(marker, role)
        if identity is not None:
            self._require_container_security_spec(marker)
            self._execute(
                [self.docker_path, "volume", "rm", identity["name"]],
                30,
            )
        if self._inspect_named_volume(marker, role) is not None:
            raise HelperError("container volume could not be removed safely")

    def _remove_pending_run_container(
        self,
        marker: dict[str, Any],
    ) -> None:
        inspected = self._inspect_named_container(marker)
        if inspected is None:
            return
        state = inspected.get("State")
        if not isinstance(state, dict) or state.get("Status") != "created":
            raise HelperError("unproved recovery container must remain unstarted")
        observed_spec_digest = self._require_observed_container_security_spec(
            marker,
            inspected,
        )
        if observed_spec_digest != marker.get("containerSpecDigest"):
            raise HelperError(
                "unproved recovery container security specification changed"
            )
        self._execute_proved_container_command(
            marker,
            [
                self.docker_path,
                "rm",
                "--force",
                "--volumes",
                inspected["Id"],
            ],
            30,
        )
        if self._inspect_named_container(marker) is not None:
            raise HelperError("stale recovery container could not be removed")

    def _reset_staging_resources(
        self,
        marker: dict[str, Any],
    ) -> None:
        self._remove_staging_container(marker)
        self._remove_pending_run_container(marker)
        self._remove_attempt_volume(marker, "OUTPUT")
        self._remove_attempt_volume(marker, "INPUT")
        for field in (
            "stagingContainerIdDigest",
            "inputVolumeIdentity",
            "outputVolumeIdentity",
            "inputArchiveProof",
            "inputArchiveProofDigest",
            "containerIdDigest",
            "containerRemoved",
            "volumesRemoved",
        ):
            marker.pop(field, None)

    def _stage_inputs_and_create_conversion_container(
        self,
        workspace: Path,
        marker: dict[str, Any],
        bindings: Mapping[str, tuple[int, os.stat_result, str]],
    ) -> dict[str, Any]:
        self._reset_staging_resources(marker)
        marker["inputVolumeIdentity"] = self._ensure_attempt_volume(
            marker,
            "INPUT",
        )
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        marker["outputVolumeIdentity"] = self._ensure_attempt_volume(
            marker,
            "OUTPUT",
        )
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

        created = self._execute(
            self._staging_container_create_arguments(marker),
            60,
        )
        staging_id = created.stdout.strip()
        if not DIGEST.fullmatch(staging_id):
            raise HelperError(
                "staging container create returned an invalid immutable identity"
            )
        inspected_stager = self._inspect_staging_container(marker)
        if inspected_stager is None or inspected_stager.get("Id") != staging_id:
            raise HelperError(
                "staging container immutable identity could not be verified"
            )
        marker["stagingContainerIdDigest"] = hashlib.sha256(
            staging_id.encode("ascii")
        ).hexdigest()
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

        input_proof = self._copy_archive_to_container(
            staging_id,
            "/input",
            lambda stream: _write_input_archive(stream, bindings),
            15 * 60,
        )
        readback = self._copy_archive_from_container(
            staging_id,
            "/input/.",
            lambda stream: _validate_exact_archive(
                stream,
                input_proof["members"],
                description="staged input",
            ),
            15 * 60,
        )
        if readback != input_proof:
            raise ArchiveValidationError("staged input readback changed")
        marker["inputArchiveProof"] = input_proof
        marker["inputArchiveProofDigest"] = _json_digest(input_proof)
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

        self._remove_staging_container(marker)
        marker["stagingContainerRemoved"] = True
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

        created_run = self._execute(self._container_create_arguments(marker), 60)
        container_id = created_run.stdout.strip()
        if not DIGEST.fullmatch(container_id):
            raise HelperError(
                "container create returned an invalid immutable identity"
            )
        inspected = self._inspect_named_container(marker)
        if inspected is None or inspected.get("Id") != container_id:
            raise HelperError(
                "created container immutable identity could not be verified"
            )
        observed_spec_digest = self._require_observed_container_security_spec(
            marker,
            inspected,
        )
        if observed_spec_digest != marker["containerSpecDigest"]:
            raise HelperError(
                "created container does not match the verified source and config"
            )
        state = inspected.get("State")
        if not isinstance(state, dict) or state.get("Status") != "created":
            raise HelperError("new container did not remain in created state")
        marker["containerIdDigest"] = hashlib.sha256(
            container_id.encode("ascii")
        ).hexdigest()
        return inspected

    def _verify_conversion_input_archive(
        self,
        marker: dict[str, Any],
        container_id: str,
    ) -> None:
        expected = marker.get("inputArchiveProof")
        expected_digest = marker.get("inputArchiveProofDigest")
        if (
            not isinstance(expected, dict)
            or not isinstance(expected_digest, str)
            or not DIGEST.fullmatch(expected_digest)
            or _json_digest(expected) != expected_digest
            or not isinstance(expected.get("members"), dict)
        ):
            raise HelperError("staged input proof is not durable")
        for role, field in (
            ("INPUT", "inputVolumeIdentity"),
            ("OUTPUT", "outputVolumeIdentity"),
        ):
            observed = self._inspect_named_volume(marker, role)
            if observed is None or observed != marker.get(field):
                raise HelperError("container volume identity changed")
        observed = self._copy_archive_from_container(
            container_id,
            "/input/.",
            lambda stream: _validate_exact_archive(
                stream,
                expected["members"],
                description="conversion input",
            ),
            15 * 60,
        )
        if observed != expected:
            raise ArchiveValidationError("conversion input readback changed")

    @staticmethod
    def _output_directory_proof(output: Path) -> dict[str, Any]:
        _reject_unsafe_tree(output)
        contracts = {name: limit for _slot, name, _mime, limit in ARTIFACTS}
        actual_names = {entry.name for entry in output.iterdir()}
        if actual_names != set(contracts):
            raise ArchiveValidationError("output package members are incomplete")
        members: dict[str, dict[str, Any]] = {}
        total = 0
        for name, maximum in contracts.items():
            descriptor, initial = _open_private_regular_file(output / name)
            try:
                if initial.st_size < 1 or initial.st_size > maximum:
                    raise ArchiveValidationError(
                        "output package member exceeds its limit"
                    )
                size, digest = _hash_exact_descriptor(descriptor, initial)
            finally:
                os.close(descriptor)
            total += size
            if total > 1024 * 1024 * 1024:
                raise ArchiveValidationError(
                    "output package total size exceeds its fixed limit"
                )
            members[name] = {
                "sizeBytes": size,
                "contentSha256": digest,
            }
        return _archive_proof(members)

    @staticmethod
    def _remove_workspace_directory(workspace: Path, name: str) -> None:
        parent = _open_private_directory(workspace)
        try:
            if _entry_exists(parent, name):
                _rmtree_private_at(parent, name)
                os.fsync(parent)
        finally:
            os.close(parent)

    def _import_conversion_output(
        self,
        workspace: Path,
        marker: dict[str, Any],
        container_id: str,
    ) -> dict[str, Any]:
        output = workspace / "output"
        staging_name = ".output-import"
        previous_name = ".output-previous"
        staging = workspace / staging_name
        previous = workspace / previous_name
        frozen = marker.get("outputArchiveProof")
        frozen_digest = marker.get("outputArchiveProofDigest")

        if output.exists():
            try:
                current = self._output_directory_proof(output)
            except ArchiveValidationError:
                current = None
            if current is not None and frozen == current and (
                isinstance(frozen_digest, str)
                and frozen_digest == _json_digest(current)
            ):
                self._remove_workspace_directory(workspace, staging_name)
                self._remove_workspace_directory(workspace, previous_name)
                return current

        if not output.exists() and previous.exists():
            # Restore the empty pre-import output directory after a crash in
            # the middle of the two atomic directory renames.
            parent = _open_private_directory(workspace)
            try:
                os.rename(previous_name, "output", src_dir_fd=parent, dst_dir_fd=parent)
                os.fsync(parent)
            finally:
                os.close(parent)
        self._remove_workspace_directory(workspace, staging_name)
        _ensure_private_directory(staging)
        staging_descriptor = _open_private_directory(staging)
        try:
            proof = self._copy_archive_from_container(
                container_id,
                "/output/.",
                lambda stream: _extract_output_archive(
                    stream,
                    staging_descriptor,
                ),
                30 * 60,
            )
            os.fsync(staging_descriptor)
        finally:
            os.close(staging_descriptor)
        if self._output_directory_proof(staging) != proof:
            raise ArchiveValidationError("output archive changed after import")

        marker["outputArchiveProof"] = proof
        marker["outputArchiveProofDigest"] = _json_digest(proof)
        marker["state"] = "OUTPUT_IMPORT_PENDING"
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

        _reject_unsafe_tree(output)
        if any(output.iterdir()):
            raise ArchiveValidationError(
                "local output directory was not empty before atomic import"
            )
        self._remove_workspace_directory(workspace, previous_name)
        parent = _open_private_directory(workspace)
        try:
            os.rename("output", previous_name, src_dir_fd=parent, dst_dir_fd=parent)
            os.rename(staging_name, "output", src_dir_fd=parent, dst_dir_fd=parent)
            os.fsync(parent)
        finally:
            os.close(parent)
        self._remove_workspace_directory(workspace, previous_name)
        installed = self._output_directory_proof(output)
        if installed != proof:
            raise ArchiveValidationError("atomically imported output changed")
        return proof

    def _remove_all_runtime_resources(
        self,
        marker: dict[str, Any],
    ) -> None:
        self._remove_staging_container(marker)
        inspected = self._inspect_bound_container_for_cleanup(marker)
        if inspected is not None:
            state = inspected.get("State")
            docker_state = state.get("Status") if isinstance(state, dict) else None
            if docker_state not in {
                "created",
                "running",
                "paused",
                "restarting",
                "exited",
                "dead",
                "removing",
            }:
                raise HelperError("container returned an unsupported state")
            if docker_state in {"running", "restarting"}:
                self._execute_proved_container_command(
                    marker,
                    [
                        self.docker_path,
                        "stop",
                        "--time",
                        "10",
                        inspected["Id"],
                    ],
                    30,
                )
                inspected = self._inspect_bound_container_for_cleanup(marker)
            if inspected is None:
                raise HelperError("container disappeared during proved cleanup")
            self._execute_proved_container_command(
                marker,
                [
                    self.docker_path,
                    "rm",
                    "--force",
                    "--volumes",
                    inspected["Id"],
                ],
                30,
            )
        if self._inspect_bound_container_for_cleanup(marker) is not None:
            raise HelperError("container could not be removed safely")
        self._remove_attempt_volume(marker, "OUTPUT")
        self._remove_attempt_volume(marker, "INPUT")
        marker["stagingContainerRemoved"] = True
        marker["containerRemoved"] = True
        marker["volumesRemoved"] = True

    def _complete_successful_output_import(
        self,
        workspace: Path,
        marker: dict[str, Any],
        container_id: str,
    ) -> dict[str, Any]:
        marker["state"] = "OUTPUT_IMPORT_PENDING"
        marker["exitCode"] = 0
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        try:
            self._import_conversion_output(workspace, marker, container_id)
        except ArchiveValidationError:
            marker["state"] = "FAILED_REMOVAL_PENDING"
            marker["exitCode"] = 70
            _write_json_atomic(workspace / ".attempt-marker.json", marker)
            _fsync_directory(workspace)
            self._resume_pending_container_removal(workspace, marker)
            raise
        marker["state"] = "SUCCEEDED_REMOVAL_PENDING"
        marker["exitCode"] = 0
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        self._resume_pending_container_removal(workspace, marker)
        return self._container_run_response(marker, "SUCCEEDED")

    def _container_create_arguments(self, marker: dict[str, Any]) -> list[str]:
        spec = self._require_container_security_spec(marker)
        labels = {
            "com.zhuoyu.bim.attempt": marker["attemptHandle"],
            "com.zhuoyu.bim.lease-epoch": str(marker["leaseEpoch"]),
            "com.zhuoyu.bim.fencing-digest": marker["fencingTokenDigest"],
            "com.zhuoyu.bim.marker-digest": marker["markerDigest"],
            "com.zhuoyu.bim.container-spec-digest": marker[
                "containerSpecDigest"
            ],
        }
        create = [
            self.docker_path,
            "create",
            "--name",
            marker["containerName"],
            "--network",
            spec["networkMode"],
            "--ipc",
            spec["ipcMode"],
            "--read-only",
            "--cap-drop",
            spec["capDrop"][0],
            "--security-opt",
            spec["securityOpt"][0],
            "--pids-limit",
            str(spec["pidsLimit"]),
            "--memory",
            "8g",
            "--memory-swap",
            "8g",
            "--cpus",
            "4.0",
            "--user",
            spec["user"],
            "--tmpfs",
            "/tmp:" + spec["tmpfs"]["/tmp"],
        ]
        for key, value in labels.items():
            create.extend(["--label", f"{key}={value}"])
        for mount in spec["mounts"]:
            volume_name = marker[
                "inputVolumeName" if mount["role"] == "INPUT"
                else "outputVolumeName"
            ]
            value = (
                f"type={mount['type']},src={volume_name},"
                f"dst={mount['destination']}"
            )
            if mount["readOnly"]:
                value += ",readonly"
            create.extend(["--mount", value])
        create.extend(
            [
                "--entrypoint",
                spec["entrypoint"][0],
                spec["image"],
                *spec["command"],
            ]
        )
        return create

    def _inspect_bound_container(self, marker: dict[str, Any]) -> dict[str, Any]:
        self._require_container_security_spec(marker)
        result = self._execute(
            [
                self.docker_path,
                "inspect",
                "--type",
                "container",
                marker["containerName"],
            ],
            30,
        )
        return self._decode_bound_container(marker, result)

    def _inspect_named_container(
        self,
        marker: dict[str, Any],
    ) -> dict[str, Any] | None:
        self._require_container_security_spec(marker)
        result = self.command_runner(
            [
                self.docker_path,
                "inspect",
                "--type",
                "container",
                marker["containerName"],
            ],
            30,
        )
        if result.returncode == 0:
            return self._decode_container_identity(marker, result)
        absence = self.command_runner(
            [
                self.docker_path,
                "container",
                "ls",
                "--all",
                "--no-trunc",
                "--filter",
                "name=^/" + marker["containerName"] + "$",
                "--format",
                "{{.ID}}",
            ],
            30,
        )
        if absence.returncode != 0:
            raise HelperError("container absence could not be verified")
        observed = [line.strip() for line in absence.stdout.splitlines() if line.strip()]
        if observed:
            raise HelperError("container inspection failed for a present container")
        return None

    def _verify_host_container_proof(
        self,
        payload: Mapping[str, Any],
        marker: dict[str, Any],
        *,
        allow_pending_without_proof: bool = False,
    ) -> dict[str, Any] | None:
        expected_spec_digest, expected_id_digest = _require_container_proof(payload)
        marker_spec_digest = marker.get("containerSpecDigest")
        marker_id_digest = marker.get("containerIdDigest")
        state = marker.get("state")
        if expected_spec_digest is None:
            if (
                marker.get("containerRemoved") is True
                and state in REMOVED_CONTAINER_REPLAY_STATES
            ):
                if self._inspect_named_container(marker) is not None:
                    raise HelperError("removed container unexpectedly still exists")
                return None
            if marker_spec_digest is None and marker_id_digest is None:
                if state not in {
                    "CONTAINER_STAGING_PENDING",
                    "CONTAINER_PROOF_PENDING",
                }:
                    return None
            if (
                allow_pending_without_proof
                and state in {
                    "CONTAINER_STAGING_PENDING",
                    "CONTAINER_PROOF_PENDING",
                }
            ):
                return None
            raise HelperError("container host proof is required")
        if (
            marker_spec_digest != expected_spec_digest
            or marker_id_digest != expected_id_digest
        ):
            raise HelperError("container does not match the durable host proof")
        inspected = self._inspect_named_container(marker)
        if marker.get("containerRemoved") is True:
            if inspected is not None:
                raise HelperError("removed container unexpectedly still exists")
            return None
        if inspected is None:
            if state in {
                *CONTAINER_REMOVAL_TARGETS,
                "QUARANTINE_PENDING",
                "QUARANTINED",
            }:
                return None
            raise HelperError("proved container is missing")
        observed_spec_digest = self._require_observed_container_security_spec(
            marker,
            inspected,
        )
        observed_id_digest = hashlib.sha256(
            inspected["Id"].encode("utf-8")
        ).hexdigest()
        if (
            observed_spec_digest != expected_spec_digest
            or observed_id_digest != expected_id_digest
        ):
            raise HelperError("container does not match the durable host proof")
        return inspected

    def _require_observed_container_security_spec(
        self,
        marker: dict[str, Any],
        inspected: dict[str, Any],
    ) -> str:
        config = inspected.get("Config")
        host = inspected.get("HostConfig")
        mounts = inspected.get("Mounts")
        labels = config.get("Labels") if isinstance(config, dict) else None
        if (
            not isinstance(config, dict)
            or not isinstance(host, dict)
            or not isinstance(mounts, list)
            or not isinstance(labels, dict)
        ):
            raise HelperError("container security specification is incomplete")
        observed_mounts_by_role: dict[str, dict[str, Any]] = {}
        for mount in mounts:
            if not isinstance(mount, dict):
                raise HelperError("container security specification has invalid mounts")
            destination = mount.get("Destination")
            if destination == "/input":
                role = "INPUT"
                expected_name = marker.get("inputVolumeName")
                expected_read_only = True
            elif destination == "/output":
                role = "OUTPUT"
                expected_name = marker.get("outputVolumeName")
                expected_read_only = False
            else:
                raise HelperError("container security specification has invalid mounts")
            if (
                role in observed_mounts_by_role
                or mount.get("Type") != "volume"
                or mount.get("Name") != expected_name
                or mount.get("Driver") != VOLUME_DRIVER
                or (mount.get("RW") is False) != expected_read_only
            ):
                raise HelperError("container volume identity was substituted")
            observed_mounts_by_role[role] = {
                "type": "volume",
                "role": role,
                "destination": destination,
                "readOnly": expected_read_only,
            }
        observed_mounts = [
            observed_mounts_by_role.get("INPUT"),
            observed_mounts_by_role.get("OUTPUT"),
        ]
        if any(value is None for value in observed_mounts):
            raise HelperError("container security specification has invalid mounts")
        effective_uid, effective_gid = self.effective_ids()
        runtime_identity = self._require_docker_runtime_identity(
            effective_uid,
            effective_gid,
        )
        observed: dict[str, Any] = {
            "schema": "zhuoyu-bim-container-spec/3",
            "stagingMode": "ROOTLESS_DOCKER_ARCHIVE_STAGING_V1",
            "image": config.get("Image"),
            "networkMode": host.get("NetworkMode"),
            "ipcMode": host.get("IpcMode"),
            "readonlyRootfs": host.get("ReadonlyRootfs"),
            "capDrop": host.get("CapDrop"),
            "securityOpt": host.get("SecurityOpt"),
            "pidsLimit": host.get("PidsLimit"),
            "memoryBytes": host.get("Memory"),
            "memorySwapBytes": host.get("MemorySwap"),
            "nanoCpus": host.get("NanoCpus"),
            "runtimeIsolationMode": runtime_identity["mode"],
            "daemonIdentityDigest": runtime_identity["daemonIdentityDigest"],
            "daemonServerVersion": runtime_identity["daemonServerVersion"],
            "user": config.get("User"),
            "tmpfs": host.get("Tmpfs"),
            "mounts": observed_mounts,
            "entrypoint": config.get("Entrypoint"),
            "command": config.get("Cmd"),
        }
        forbidden = {
            "Privileged": False,
            "PidMode": "",
            "UTSMode": "",
            "UsernsMode": "",
        }
        if any(host.get(key, value) != value for key, value in forbidden.items()):
            raise HelperError("container security specification is privileged")
        for key in ("CapAdd", "Devices", "DeviceRequests"):
            if host.get(key) not in (None, []):
                raise HelperError("container security specification adds host access")
        observed_digest = _json_digest(observed)
        if (
            labels.get("com.zhuoyu.bim.container-spec-digest")
            != observed_digest
        ):
            raise HelperError("container security specification digest does not match")
        observed_marker = {
            **marker,
            "containerSpec": observed,
            "containerSpecDigest": observed_digest,
        }
        self._require_container_security_spec(observed_marker, runtime_identity)
        return observed_digest

    def _remove_recovery_container(
        self,
        marker: dict[str, Any],
        inspected: dict[str, Any],
    ) -> None:
        container_id = inspected.get("Id")
        if not isinstance(container_id, str) or not DIGEST.fullmatch(container_id):
            raise HelperError("container recovery identity is invalid")
        state = inspected.get("State")
        docker_state = state.get("Status") if isinstance(state, dict) else None
        if docker_state != "created":
            raise HelperError(
                "unproved recovery container must remain unstarted"
            )
        self._execute_proved_container_command(
            marker,
            [
                self.docker_path,
                "rm",
                "--force",
                "--volumes",
                container_id,
            ],
            30,
        )
        if self._inspect_named_container(marker) is not None:
            raise HelperError("stale recovery container could not be removed")

    def _begin_container_removal(
        self,
        workspace: Path,
        marker: dict[str, Any],
        terminal_state: str,
    ) -> None:
        pending_state = terminal_state + "_REMOVAL_PENDING"
        if pending_state not in CONTAINER_REMOVAL_TARGETS:
            raise HelperError("container removal target is not supported")
        if marker.get("containerIdDigest") is None:
            raise HelperError("container removal requires an immutable identity")
        marker["state"] = pending_state
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)

    def _resume_pending_container_removal(
        self,
        workspace: Path,
        marker: dict[str, Any],
    ) -> bool:
        terminal_state = CONTAINER_REMOVAL_TARGETS.get(marker.get("state"))
        if terminal_state is None:
            return False
        if marker.get("containerIdDigest") is None:
            raise HelperError("container removal requires an immutable identity")
        self._remove_all_runtime_resources(marker)
        _release_fd_keeper(
            workspace,
            marker,
            self.effective_ids()[0],
            allow_missing=True,
        )
        marker["state"] = terminal_state
        _write_json_atomic(workspace / ".attempt-marker.json", marker)
        _fsync_directory(workspace)
        return True

    def _inspect_bound_container_for_cleanup(
        self,
        marker: dict[str, Any],
    ) -> dict[str, Any] | None:
        self._require_container_security_spec(marker)
        result = self.command_runner(
            [
                self.docker_path,
                "inspect",
                "--type",
                "container",
                marker["containerName"],
            ],
            30,
        )
        if result.returncode == 0:
            return self._decode_bound_container(marker, result)
        absence = self.command_runner(
            [
                self.docker_path,
                "container",
                "ls",
                "--all",
                "--no-trunc",
                "--filter",
                "name=^/" + marker["containerName"] + "$",
                "--format",
                "{{.ID}}",
            ],
            30,
        )
        if absence.returncode != 0:
            raise HelperError("container absence could not be verified")
        observed = [line.strip() for line in absence.stdout.splitlines() if line.strip()]
        if observed:
            raise HelperError("container inspection failed for a present container")
        return None

    def _decode_bound_container(
        self,
        marker: dict[str, Any],
        result: CommandResult,
    ) -> dict[str, Any]:
        inspected = self._decode_container_identity(marker, result)
        container_id = inspected["Id"]
        if (
            hashlib.sha256(container_id.encode("utf-8")).hexdigest()
            != marker.get("containerIdDigest")
        ):
            raise HelperError("container identity does not match the attempt marker")
        return inspected

    def _decode_container_identity(
        self,
        marker: dict[str, Any],
        result: CommandResult,
    ) -> dict[str, Any]:
        try:
            decoded = json.loads(result.stdout)
        except json.JSONDecodeError as error:
            raise HelperError("container inspection returned invalid JSON") from error
        if not isinstance(decoded, list) or len(decoded) != 1:
            raise HelperError("container inspection returned an invalid result")
        inspected = decoded[0]
        if not isinstance(inspected, dict):
            raise HelperError("container inspection returned an invalid result")
        config = inspected.get("Config")
        labels = config.get("Labels") if isinstance(config, dict) else None
        expected_labels = {
            "com.zhuoyu.bim.attempt": marker["attemptHandle"],
            "com.zhuoyu.bim.lease-epoch": str(marker["leaseEpoch"]),
            "com.zhuoyu.bim.fencing-digest": marker["fencingTokenDigest"],
            "com.zhuoyu.bim.marker-digest": marker["markerDigest"],
        }
        container_id = inspected.get("Id")
        if (
            inspected.get("Name") != "/" + marker["containerName"]
            or not isinstance(config, dict)
            or config.get("Image") != self.image_ref
            or not isinstance(labels, dict)
            or any(labels.get(key) != value for key, value in expected_labels.items())
            or not isinstance(container_id, str)
            or not DIGEST.fullmatch(container_id)
        ):
            raise HelperError("container identity does not match the attempt marker")
        return inspected

    def _load_bound_marker(
        self, payload: dict[str, Any], *, active: bool
    ) -> tuple[Path, dict[str, Any]]:
        self._require_private_ext4_root()
        attempt = _require_attempt(payload["attemptHandle"])
        lease = _require_positive_integer(payload["leaseEpoch"], "leaseEpoch")
        fence = _require_digest(payload["fencingTokenDigest"], "fencingTokenDigest")
        marker_digest = _require_digest(payload["markerDigest"], "markerDigest")
        parent = self.root / ("active" if active else "quarantine")
        parent_fd = _open_private_directory(parent)
        os.close(parent_fd)
        workspace = parent / attempt
        _require_within(parent, workspace)
        _reject_links_recursively(workspace)
        marker_path = workspace / ".attempt-marker.json"
        _require_regular_file(marker_path)
        marker = _read_strict_json_object(marker_path, 64 * 1024)
        immutable = {
            key: marker.get(key)
            for key in (
                "protocolVersion",
                "attemptHandle",
                "modelHandle",
                "leaseEpoch",
                "fencingTokenDigest",
                "sourceSha256",
                "sourceSizeBytes",
                "imageDigest",
                "containerName",
                "stagingContainerName",
                "inputVolumeName",
                "outputVolumeName",
            )
        }
        expected_digest = _json_digest(immutable)
        if marker.get("markerDigest") != expected_digest:
            raise HelperError("attempt marker integrity check failed")
        if (
            attempt != marker.get("attemptHandle")
            or lease != marker.get("leaseEpoch")
            or fence != marker.get("fencingTokenDigest")
            or marker_digest != expected_digest
            or marker.get("imageDigest") != self.image_digest
        ):
            raise HelperError("attempt marker does not match lease and fence identity")
        return workspace, marker

    def _execute(self, arguments: list[str], timeout_seconds: int) -> CommandResult:
        result = self.command_runner(arguments, timeout_seconds)
        if result.returncode != 0:
            raise HelperError("fixed container operation failed")
        return result

    def _execute_proved_container_command(
        self,
        marker: dict[str, Any],
        arguments: list[str],
        timeout_seconds: int,
    ) -> CommandResult:
        if (
            len(arguments) < 3
            or arguments[0] != self.docker_path
            or arguments[1] not in {"start", "stop", "rm"}
        ):
            raise HelperError("proved container operation is not supported")
        self._require_container_security_spec(marker)
        return self._execute(arguments, timeout_seconds)

    def _require_private_ext4_root(self) -> None:
        for candidate in (self.root, *self.root.parents):
            if candidate.exists() or candidate.is_symlink():
                _reject_symlink(candidate)
        probe = self.root
        while not probe.exists() and probe != probe.parent:
            probe = probe.parent
        if self.filesystem_type(probe) != "ext4":
            raise HelperError("workspace root must be on WSL ext4")


def _require_fields(payload: dict[str, Any], expected: set[str]) -> None:
    if set(payload) != expected:
        raise HelperError("payload fields do not match the selected verb")


def _require_fields_with_optional_proof(
    payload: Mapping[str, Any],
    base_fields: set[str],
) -> None:
    _require_container_proof(payload)
    fields = frozenset(payload)
    accepted = {
        frozenset(base_fields),
        frozenset(base_fields | CONTAINER_PROOF_FIELDS),
    }
    if fields not in accepted:
        raise HelperError("payload fields do not match the selected verb")


def _require_run_fields(payload: dict[str, Any]) -> None:
    fields = frozenset(payload)
    accepted = {
        frozenset(RUN_FIELDS),
        frozenset(RUN_FIELDS - CONTAINER_PROOF_FIELDS),
    }
    if fields not in accepted:
        raise HelperError("payload fields do not match the selected verb")


def _require_attempt(value: Any) -> str:
    if not isinstance(value, str) or not ATTEMPT_HANDLE.fullmatch(value):
        raise HelperError("attemptHandle must be an opaque attempt handle")
    return value


def _require_opaque_handle(value: Any, pattern: re.Pattern[str], name: str) -> str:
    if not isinstance(value, str) or not pattern.fullmatch(value):
        raise HelperError(f"{name} must be an opaque handle")
    return value


def _require_digest(value: Any, name: str) -> str:
    if not isinstance(value, str) or not DIGEST.fullmatch(value):
        raise HelperError(f"{name} must be a lowercase SHA-256 digest")
    return value


def _require_container_proof(
    payload: Mapping[str, Any],
) -> tuple[str | None, str | None]:
    spec_digest = payload.get("expectedContainerSpecDigest")
    id_digest = payload.get("expectedContainerIdDigest")
    if spec_digest is None and id_digest is None:
        return None, None
    if spec_digest is None or id_digest is None:
        raise HelperError("container host proof must be complete")
    return (
        _require_digest(spec_digest, "expectedContainerSpecDigest"),
        _require_digest(id_digest, "expectedContainerIdDigest"),
    )


def _require_positive_integer(value: Any, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise HelperError(f"{name} must be a positive integer")
    if value < 1 or value > MAX_SAFE_INTEGER:
        raise HelperError(f"{name} must be a positive safe integer")
    return value


def _require_filesystem_identity(value: Any, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < 1:
        raise HelperError(f"{name} is not a valid filesystem identity")
    return value


def _require_safe_version(value: Any, name: str) -> str:
    if not isinstance(value, str) or not SAFE_VERSION.fullmatch(value):
        raise HelperError(f"{name} must be a safe version identifier")
    return value


def _require_config_binding(
    payload: Mapping[str, Any],
) -> tuple[dict[str, Any], bytes, str]:
    expected_digest = _require_digest(
        payload.get("expectedConfigDigest"),
        "expectedConfigDigest",
    )
    raw = payload.get("canonicalConfigJson")
    if not isinstance(raw, str):
        raise HelperError("canonicalConfigJson must be one JSON string")
    try:
        raw_bytes = raw.encode("utf-8", errors="strict")
    except UnicodeError as error:
        raise HelperError("canonicalConfigJson must be valid UTF-8") from error
    if len(raw_bytes) > 32 * 1024:
        raise HelperError("canonicalConfigJson exceeds its fixed byte limit")
    decoded = _strict_json_loads(raw)
    if not isinstance(decoded, dict):
        raise HelperError("canonicalConfigJson must contain one JSON object")
    _validate_config_json_value(decoded, depth=0, budget=[0])
    canonical = _canonical_config_bytes(decoded)
    if raw_bytes != canonical:
        raise HelperError("canonicalConfigJson is not canonical")
    actual_digest = hashlib.sha256(canonical).hexdigest()
    if actual_digest != expected_digest:
        raise HelperError("expected config digest does not match canonicalConfigJson")
    _require_supported_config(decoded)
    return decoded, canonical, actual_digest


def _validate_config_json_value(
    value: Any,
    *,
    depth: int,
    budget: list[int],
) -> None:
    if depth > 16:
        raise HelperError("canonicalConfigJson exceeds its depth limit")
    budget[0] += 1
    if budget[0] > 1024:
        raise HelperError("canonicalConfigJson exceeds its entry limit")
    if isinstance(value, dict):
        for key, child in value.items():
            if not isinstance(key, str) or len(key) > 128:
                raise HelperError("canonicalConfigJson contains an invalid field")
            _validate_config_json_value(child, depth=depth + 1, budget=budget)
        return
    if isinstance(value, list):
        for child in value:
            _validate_config_json_value(child, depth=depth + 1, budget=budget)
        return
    if value is None or isinstance(value, bool):
        return
    if isinstance(value, int) and not isinstance(value, bool):
        if -MAX_SAFE_INTEGER <= value <= MAX_SAFE_INTEGER:
            return
        raise HelperError("canonicalConfigJson contains an unsafe integer")
    if isinstance(value, str) and len(value) <= 4096:
        return
    raise HelperError("canonicalConfigJson contains an unsupported value")


def _canonical_config_bytes(value: dict[str, Any]) -> bytes:
    return (
        json.dumps(
            value,
            ensure_ascii=False,
            allow_nan=False,
            sort_keys=True,
            indent=2,
            separators=(",", ": "),
        )
        + "\n"
    ).encode("utf-8")


def _require_supported_config(config: dict[str, Any]) -> None:
    _require_exact_keys(
        config,
        {"fragments", "ifcAnalysis", "preview", "thumbnail"},
    )
    fragments = _require_config_object(config, "fragments")
    _require_exact_keys(
        fragments,
        {
            "compressed",
            "coordinateToOrigin",
            "includeRelationNames",
            "includeUniqueAttributes",
            "packageVersion",
            "webIfcVersion",
        },
    )
    for field in (
        "compressed",
        "coordinateToOrigin",
        "includeRelationNames",
        "includeUniqueAttributes",
    ):
        _require_exact_config_value(fragments, field, True)
    _require_exact_config_value(
        fragments,
        "packageVersion",
        SUPPORTED_FRAGMENTS_VERSION,
    )
    _require_exact_config_value(
        fragments,
        "webIfcVersion",
        SUPPORTED_WEB_IFC_VERSION,
    )

    ifc_analysis = _require_config_object(config, "ifcAnalysis")
    _require_exact_keys(
        ifc_analysis,
        {"converter", "manifestSchemaVersion", "profile"},
    )
    _require_exact_config_value(
        ifc_analysis,
        "manifestSchemaVersion",
        "bim-lw-ifc-analysis/1",
    )
    _require_exact_config_value(
        ifc_analysis,
        "profile",
        "IFC_OPEN_SHELL_ANALYSIS_V1",
    )
    converter = _require_config_object(ifc_analysis, "converter")
    _require_exact_keys(
        converter,
        {"imageDigest", "name", "version", "workerBuildId"},
    )
    _require_exact_config_value(converter, "name", "IFCOPENSHELL")
    if not isinstance(converter["version"], str) or not SAFE_VERSION.fullmatch(
        converter["version"]
    ):
        raise HelperError("canonicalConfigJson is not a supported IFC config")
    if not isinstance(converter["workerBuildId"], str) or not WORKER_BUILD.fullmatch(
        converter["workerBuildId"]
    ):
        raise HelperError("canonicalConfigJson is not a supported IFC config")
    if not isinstance(converter["imageDigest"], str) or not PINNED_DIGEST.fullmatch(
        converter["imageDigest"]
    ):
        raise HelperError("canonicalConfigJson is not a supported IFC config")

    _require_fixed_image_config(
        _require_config_object(config, "preview"),
        width=1600,
        height=900,
    )
    _require_fixed_image_config(
        _require_config_object(config, "thumbnail"),
        width=512,
        height=512,
    )


def _require_fixed_image_config(
    value: dict[str, Any],
    *,
    width: int,
    height: int,
) -> None:
    _require_exact_keys(value, {"height", "renderer", "width"})
    _require_exact_config_value(value, "height", height)
    _require_exact_config_value(value, "renderer", "SOFTWARE_SURFACE_V1")
    _require_exact_config_value(value, "width", width)


def _require_config_object(parent: dict[str, Any], field: str) -> dict[str, Any]:
    value = parent.get(field)
    if not isinstance(value, dict):
        raise HelperError("canonicalConfigJson is not a supported IFC config")
    return value


def _require_exact_keys(value: dict[str, Any], expected: set[str]) -> None:
    if set(value) != expected:
        raise HelperError("canonicalConfigJson is not a supported IFC config")


def _require_exact_config_value(
    parent: dict[str, Any],
    field: str,
    expected: Any,
) -> None:
    value = parent.get(field)
    if type(value) is not type(expected) or value != expected:
        raise HelperError("canonicalConfigJson is not a supported IFC config")


def _strict_json_loads(raw: str) -> Any:
    def strict_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
        result: dict[str, Any] = {}
        for key, value in pairs:
            if key in result:
                raise HelperError("JSON contains a duplicate field")
            result[key] = value
        return result

    def reject_constant(value: str) -> None:
        raise HelperError(f"JSON contains a non-finite number: {value}")

    try:
        return json.loads(
            raw, object_pairs_hook=strict_object, parse_constant=reject_constant
        )
    except (json.JSONDecodeError, UnicodeError) as error:
        raise HelperError("JSON document is invalid") from error


def _read_strict_json_object(path: Path, max_bytes: int) -> dict[str, Any]:
    if path.stat().st_size > max_bytes:
        raise HelperError("JSON package member exceeds its fixed limit")
    try:
        raw = path.read_text(encoding="utf-8", errors="strict")
    except (OSError, UnicodeError) as error:
        raise HelperError("JSON package member is not valid UTF-8") from error
    decoded = _strict_json_loads(raw)
    if not isinstance(decoded, dict):
        raise HelperError("JSON package member must be one object")
    return decoded


def _read_private_json_object(path: Path, max_bytes: int) -> dict[str, Any]:
    raw = _read_private_regular_file(path, max_bytes=max_bytes)
    try:
        text = raw.decode("utf-8", errors="strict")
    except UnicodeError as error:
        raise HelperError("private JSON record is not valid UTF-8") from error
    decoded = _strict_json_loads(text)
    if not isinstance(decoded, dict):
        raise HelperError("private JSON record must be one object")
    return decoded


def _read_private_regular_file(path: Path, *, max_bytes: int) -> bytes:
    descriptor, initial = _open_private_regular_file(path)
    try:
        if initial.st_size > max_bytes:
            raise HelperError("private regular file exceeds its fixed limit")
        content = bytearray()
        while True:
            chunk = os.read(descriptor, min(STREAM_CHUNK_BYTES, max_bytes + 1))
            if not chunk:
                break
            content.extend(chunk)
            if len(content) > max_bytes:
                raise HelperError("private regular file exceeds its fixed limit")
        _require_unchanged_private_file(descriptor, initial)
        return bytes(content)
    finally:
        os.close(descriptor)


def _open_private_directory(path: Path, *, create: bool = False) -> int:
    """Open an absolute directory through pinned no-follow parent handles."""
    if not path.is_absolute():
        raise HelperError("private directory must be absolute")
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0)
    flags |= getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)
    descriptor = os.open("/", flags)
    try:
        for component in path.parts[1:]:
            try:
                child = os.open(component, flags, dir_fd=descriptor)
            except FileNotFoundError:
                if not create:
                    raise HelperError("required private directory does not exist")
                try:
                    os.mkdir(component, mode=0o700, dir_fd=descriptor)
                except FileExistsError:
                    # A racing creator is accepted only if the no-follow open
                    # below proves it created a real directory.
                    pass
                try:
                    child = os.open(component, flags, dir_fd=descriptor)
                except OSError as error:
                    raise HelperError(
                        "private directory cannot be opened safely"
                    ) from error
            except OSError as error:
                if error.errno in {errno.ELOOP, errno.ENOTDIR}:
                    raise HelperError(
                        "workspace paths cannot contain symbolic links"
                    ) from error
                raise HelperError("private directory cannot be opened safely") from error
            os.close(descriptor)
            descriptor = child
        opened = os.fstat(descriptor)
        if not stat.S_ISDIR(opened.st_mode):
            raise HelperError("private path must be one directory")
        return descriptor
    except Exception:
        os.close(descriptor)
        raise


def _ensure_private_directory(path: Path) -> None:
    descriptor = _open_private_directory(path, create=True)
    try:
        os.fchmod(descriptor, 0o700)
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def _entry_exists(parent_descriptor: int, name: str) -> bool:
    try:
        os.stat(name, dir_fd=parent_descriptor, follow_symlinks=False)
        return True
    except FileNotFoundError:
        return False


def _directory_identity_at(parent_descriptor: int, name: str) -> tuple[int, int]:
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0)
    flags |= getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)
    try:
        directory_descriptor = os.open(name, flags, dir_fd=parent_descriptor)
    except OSError as error:
        raise HelperError("cleanup directory cannot be opened safely") from error
    try:
        details = os.fstat(directory_descriptor)
        if not stat.S_ISDIR(details.st_mode):
            raise HelperError("cleanup workspace identity is not a directory")
        return details.st_dev, details.st_ino
    finally:
        os.close(directory_descriptor)


def _rmtree_private_at(
    parent_descriptor: int,
    name: str,
    *,
    expected_device: int | None = None,
    expected_inode: int | None = None,
) -> None:
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0)
    flags |= getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)
    try:
        directory_descriptor = os.open(name, flags, dir_fd=parent_descriptor)
    except OSError as error:
        raise HelperError("cleanup directory cannot be opened safely") from error
    try:
        details = os.fstat(directory_descriptor)
        if (
            expected_device is not None
            and expected_inode is not None
            and (
                details.st_dev != expected_device
                or details.st_ino != expected_inode
            )
        ):
            raise HelperError("cleanup workspace identity changed after authorization")
        with os.scandir(directory_descriptor) as entries:
            for entry in entries:
                entry_stat = os.stat(
                    entry.name,
                    dir_fd=directory_descriptor,
                    follow_symlinks=False,
                )
                if stat.S_ISLNK(entry_stat.st_mode):
                    raise HelperError("cleanup tree cannot contain symbolic links")
                if stat.S_ISDIR(entry_stat.st_mode):
                    _rmtree_private_at(directory_descriptor, entry.name)
                elif stat.S_ISREG(entry_stat.st_mode) and entry_stat.st_nlink == 1:
                    os.unlink(entry.name, dir_fd=directory_descriptor)
                else:
                    raise HelperError("cleanup tree contains an unsafe filesystem entry")
        os.fsync(directory_descriptor)
    finally:
        os.close(directory_descriptor)
    os.rmdir(name, dir_fd=parent_descriptor)


def _verify_exact_ifc_source(
    descriptor: int,
    initial: os.stat_result,
    *,
    expected_size: int,
    expected_sha256: str,
) -> None:
    if initial.st_size != expected_size:
        raise HelperError("exact IFC source size does not match the marker")
    os.lseek(descriptor, 0, os.SEEK_SET)
    digest = hashlib.sha256()
    header = bytearray()
    observed = 0
    while True:
        chunk = os.read(descriptor, STREAM_CHUNK_BYTES)
        if not chunk:
            break
        if len(header) < 12:
            header.extend(chunk[: 12 - len(header)])
        observed += len(chunk)
        if observed > expected_size:
            raise HelperError("exact IFC source size does not match the marker")
        digest.update(chunk)
    if observed != expected_size or digest.hexdigest() != expected_sha256:
        raise HelperError("exact IFC source digest does not match the marker")
    if bytes(header) != b"ISO-10303-21":
        raise HelperError("exact IFC source has an invalid file header")
    _require_unchanged_private_file(descriptor, initial)


def _verify_exact_private_bytes(
    descriptor: int,
    initial: os.stat_result,
    *,
    expected: bytes,
    description: str,
) -> None:
    if initial.st_size != len(expected):
        raise HelperError(f"exact {description} size does not match")
    os.lseek(descriptor, 0, os.SEEK_SET)
    observed = bytearray()
    while len(observed) <= len(expected):
        chunk = os.read(
            descriptor,
            min(STREAM_CHUNK_BYTES, len(expected) + 1 - len(observed)),
        )
        if not chunk:
            break
        observed.extend(chunk)
    if bytes(observed) != expected:
        raise HelperError(f"exact {description} content does not match")
    _require_unchanged_private_file(descriptor, initial)


def _open_private_regular_file(path: Path) -> tuple[int, os.stat_result]:
    try:
        initial = path.lstat()
    except FileNotFoundError as error:
        raise HelperError("required private regular file does not exist") from error
    if not stat.S_ISREG(initial.st_mode) or initial.st_nlink != 1:
        raise HelperError("package member must be one private regular file")
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0)
    flags |= getattr(os, "O_NOFOLLOW", 0)
    try:
        descriptor = os.open(path, flags)
    except OSError as error:
        raise HelperError("private regular file cannot be opened safely") from error
    try:
        opened = os.fstat(descriptor)
        if (
            not stat.S_ISREG(opened.st_mode)
            or opened.st_nlink != 1
            or opened.st_dev != initial.st_dev
            or opened.st_ino != initial.st_ino
        ):
            raise HelperError("package member must be one private regular file")
        return descriptor, opened
    except Exception:
        os.close(descriptor)
        raise


def _require_unchanged_private_file(
    descriptor: int,
    expected: os.stat_result,
) -> None:
    current = os.fstat(descriptor)
    if (
        current.st_dev != expected.st_dev
        or current.st_ino != expected.st_ino
        or current.st_nlink != 1
        or current.st_size != expected.st_size
        or current.st_mtime_ns != expected.st_mtime_ns
        or current.st_ctime_ns != expected.st_ctime_ns
    ):
        raise HelperError("private regular file changed during verification")


def _stream_private_regular_file(
    path: Path,
    stdout: BinaryIO,
    *,
    expected_size: int,
    expected_sha256: str,
) -> None:
    descriptor, initial = _open_private_regular_file(path)
    try:
        if initial.st_size != expected_size:
            raise HelperError("package member binding does not match")
        digest = hashlib.sha256()
        observed = 0
        while True:
            chunk = os.read(descriptor, STREAM_CHUNK_BYTES)
            if not chunk:
                break
            observed += len(chunk)
            if observed > expected_size:
                raise HelperError("package member binding does not match")
            digest.update(chunk)
        if observed != expected_size or digest.hexdigest() != expected_sha256:
            raise HelperError("package member binding does not match")
        _require_unchanged_private_file(descriptor, initial)
        os.lseek(descriptor, 0, os.SEEK_SET)
        remaining = expected_size
        while remaining:
            chunk = os.read(descriptor, min(STREAM_CHUNK_BYTES, remaining))
            if not chunk:
                raise HelperError("package member changed during export")
            _write_all(stdout, chunk)
            remaining -= len(chunk)
        if os.read(descriptor, 1):
            raise HelperError("package member changed during export")
        _require_unchanged_private_file(descriptor, initial)
    finally:
        os.close(descriptor)


def _write_all(stdout: BinaryIO, content: bytes) -> None:
    view = memoryview(content)
    offset = 0
    while offset < len(view):
        written = stdout.write(view[offset:])
        if written is None:
            written = len(view) - offset
        if written <= 0:
            raise HelperError("binary output could not complete safely")
        offset += written


def _archive_proof(members: Mapping[str, Mapping[str, Any]]) -> dict[str, Any]:
    canonical = {
        name: {
            "sizeBytes": member["sizeBytes"],
            "contentSha256": member["contentSha256"],
        }
        for name, member in sorted(members.items())
    }
    return {
        "members": canonical,
        "archiveContentDigest": _json_digest(canonical),
    }


def _hash_exact_descriptor(
    descriptor: int,
    initial: os.stat_result,
) -> tuple[int, str]:
    os.lseek(descriptor, 0, os.SEEK_SET)
    observed = 0
    digest = hashlib.sha256()
    while True:
        chunk = os.read(descriptor, STREAM_CHUNK_BYTES)
        if not chunk:
            break
        observed += len(chunk)
        digest.update(chunk)
    _require_unchanged_private_file(descriptor, initial)
    return observed, digest.hexdigest()


def _write_input_archive(
    stream: BinaryIO,
    bindings: Mapping[str, tuple[int, os.stat_result, str]],
) -> dict[str, Any]:
    if set(bindings) != set(INPUT_ARCHIVE_MEMBERS):
        raise ArchiveValidationError("staged input archive members are incomplete")
    proof_members: dict[str, dict[str, Any]] = {}
    try:
        with tarfile.open(fileobj=stream, mode="w|", format=tarfile.PAX_FORMAT) as archive:
            for name in INPUT_ARCHIVE_MEMBERS:
                descriptor, initial, expected_sha256 = bindings[name]
                if not DIGEST.fullmatch(expected_sha256):
                    raise ArchiveValidationError(
                        "staged input archive binding is invalid"
                    )
                size, digest = _hash_exact_descriptor(descriptor, initial)
                if size != initial.st_size or digest != expected_sha256:
                    raise ArchiveValidationError(
                        "staged input archive binding changed"
                    )
                member = tarfile.TarInfo(name)
                member.size = size
                member.mode = 0o400
                member.uid = 0
                member.gid = 0
                member.uname = ""
                member.gname = ""
                member.mtime = 0
                member.type = tarfile.REGTYPE
                os.lseek(descriptor, 0, os.SEEK_SET)
                duplicate = os.dup(descriptor)
                with os.fdopen(duplicate, "rb", closefd=True) as source:
                    archive.addfile(member, source)
                _require_unchanged_private_file(descriptor, initial)
                proof_members[name] = {
                    "sizeBytes": size,
                    "contentSha256": digest,
                }
    except ArchiveValidationError:
        raise
    except (OSError, tarfile.TarError) as error:
        raise HelperError("staged input archive could not be streamed") from error
    return _archive_proof(proof_members)


def _normalized_archive_member_name(member: tarfile.TarInfo) -> str | None:
    raw = member.name
    if not isinstance(raw, str) or not raw or "\x00" in raw or "\\" in raw:
        raise ArchiveValidationError("container archive contains an unsafe path")
    if raw in {".", "./"} and member.isdir():
        return None
    while raw.startswith("./"):
        raw = raw[2:]
    if (
        not raw
        or raw.startswith("/")
        or "/" in raw
        or raw in {".", ".."}
    ):
        raise ArchiveValidationError("container archive contains an unsafe path")
    return raw


def _read_tar_member(
    archive: tarfile.TarFile,
    member: tarfile.TarInfo,
    *,
    max_bytes: int,
    writer: Callable[[bytes], None] | None = None,
) -> tuple[int, str]:
    if member.type not in {tarfile.REGTYPE, tarfile.AREGTYPE}:
        raise ArchiveValidationError("container archive contains an unsafe member")
    if member.size < 1 or member.size > max_bytes:
        raise ArchiveValidationError("container archive member exceeds its limit")
    source = archive.extractfile(member)
    if source is None:
        raise ArchiveValidationError("container archive member is unreadable")
    observed = 0
    digest = hashlib.sha256()
    while True:
        chunk = source.read(min(STREAM_CHUNK_BYTES, member.size - observed + 1))
        if not chunk:
            break
        observed += len(chunk)
        if observed > member.size or observed > max_bytes:
            raise ArchiveValidationError(
                "container archive member exceeds its declared size"
            )
        digest.update(chunk)
        if writer is not None:
            writer(chunk)
    if observed != member.size:
        raise ArchiveValidationError("container archive member is truncated")
    return observed, digest.hexdigest()


def _validate_exact_archive(
    stream: BinaryIO,
    expected: Mapping[str, Mapping[str, Any]],
    *,
    description: str,
) -> dict[str, Any]:
    if not expected:
        raise ArchiveValidationError(f"{description} contract is empty")
    observed: dict[str, dict[str, Any]] = {}
    try:
        with tarfile.open(fileobj=stream, mode="r|*") as archive:
            for member in archive:
                name = _normalized_archive_member_name(member)
                if name is None:
                    continue
                binding = expected.get(name)
                if binding is None:
                    raise ArchiveValidationError(
                        f"{description} contains an unknown member"
                    )
                if name in observed:
                    raise ArchiveValidationError(
                        f"{description} contains a duplicate member"
                    )
                size = binding.get("sizeBytes")
                sha256 = binding.get("contentSha256")
                if (
                    isinstance(size, bool)
                    or not isinstance(size, int)
                    or size < 1
                    or not isinstance(sha256, str)
                    or not DIGEST.fullmatch(sha256)
                ):
                    raise ArchiveValidationError(
                        f"{description} contract is invalid"
                    )
                actual_size, actual_sha = _read_tar_member(
                    archive,
                    member,
                    max_bytes=size,
                )
                if actual_size != size or actual_sha != sha256:
                    raise ArchiveValidationError(
                        f"{description} content does not match"
                    )
                observed[name] = {
                    "sizeBytes": actual_size,
                    "contentSha256": actual_sha,
                }
    except ArchiveValidationError:
        raise
    except (tarfile.TarError, EOFError) as error:
        raise ArchiveValidationError(
            f"{description} archive is structurally invalid"
        ) from error
    except OSError as error:
        raise HelperError(f"{description} archive could not be read") from error
    if set(observed) != set(expected):
        raise ArchiveValidationError(f"{description} members are incomplete")
    return _archive_proof(observed)


def _extract_output_archive(
    stream: BinaryIO,
    directory_descriptor: int,
) -> dict[str, Any]:
    contracts = {name: limit for _slot, name, _mime, limit in ARTIFACTS}
    archive_contracts = {**contracts, "manifest.json": 32 * 1024 * 1024}
    observed: dict[str, dict[str, Any]] = {}
    seen: set[str] = set()
    total = 0
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    flags |= getattr(os, "O_CLOEXEC", 0) | getattr(os, "O_NOFOLLOW", 0)
    try:
        with tarfile.open(fileobj=stream, mode="r|*") as archive:
            for member in archive:
                name = _normalized_archive_member_name(member)
                if name is None:
                    continue
                maximum = archive_contracts.get(name)
                if maximum is None:
                    raise ArchiveValidationError(
                        "output archive contains an unknown member"
                    )
                if name in seen:
                    raise ArchiveValidationError(
                        "output archive contains a duplicate member"
                    )
                if total + member.size > 1024 * 1024 * 1024:
                    raise ArchiveValidationError(
                        "output archive total size exceeds its fixed limit"
                    )
                if name == "manifest.json":
                    size, _digest = _read_tar_member(
                        archive,
                        member,
                        max_bytes=maximum,
                    )
                    seen.add(name)
                    total += size
                    continue
                try:
                    descriptor = os.open(
                        name,
                        flags,
                        0o400,
                        dir_fd=directory_descriptor,
                    )
                except OSError as error:
                    raise ArchiveValidationError(
                        "output archive member could not be created safely"
                    ) from error
                try:
                    size, digest = _read_tar_member(
                        archive,
                        member,
                        max_bytes=maximum,
                        writer=lambda chunk: _write_descriptor_all(
                            descriptor,
                            chunk,
                        ),
                    )
                    os.fchmod(descriptor, 0o400)
                    os.fsync(descriptor)
                finally:
                    os.close(descriptor)
                observed[name] = {
                    "sizeBytes": size,
                    "contentSha256": digest,
                }
                seen.add(name)
                total += size
    except ArchiveValidationError:
        raise
    except (tarfile.TarError, EOFError) as error:
        raise ArchiveValidationError(
            "output archive is structurally invalid"
        ) from error
    except OSError as error:
        raise HelperError("output archive could not be imported") from error
    if seen != set(archive_contracts) or set(observed) != set(contracts):
        raise ArchiveValidationError("output archive members are incomplete")
    os.fsync(directory_descriptor)
    return _archive_proof(observed)


def _write_descriptor_all(descriptor: int, content: bytes) -> None:
    view = memoryview(content)
    offset = 0
    while offset < len(view):
        written = os.write(descriptor, view[offset:])
        if written <= 0:
            raise HelperError("private archive member write did not complete")
        offset += written


def _load_exported_inventory(output: Path) -> dict[str, Any]:
    manifest_path = output / "manifest.json"
    raw_manifest = _read_private_regular_file(
        manifest_path,
        max_bytes=32 * 1024 * 1024,
    )
    try:
        manifest_text = raw_manifest.decode("utf-8", errors="strict")
    except UnicodeError as error:
        raise HelperError("current package manifest is invalid") from error
    manifest = _strict_json_loads(manifest_text)
    if not isinstance(manifest, dict):
        raise HelperError("current package manifest is invalid")
    artifacts = manifest.get("artifacts")
    if not isinstance(artifacts, list) or len(artifacts) != len(ARTIFACTS):
        raise HelperError("current package manifest is invalid")
    contracts = {
        slot: (file_name, mime_type, max_bytes)
        for slot, file_name, mime_type, max_bytes in ARTIFACTS
    }
    members: dict[str, dict[str, Any]] = {}
    for artifact in artifacts:
        if not isinstance(artifact, dict) or set(artifact) != {
            "slot",
            "path",
            "mimeType",
            "checksum",
            "sizeBytes",
        }:
            raise HelperError("current package manifest is invalid")
        slot = artifact.get("slot")
        if not isinstance(slot, str) or slot not in contracts or slot in members:
            raise HelperError("current package manifest is invalid")
        file_name, mime_type, max_bytes = contracts[slot]
        size = artifact.get("sizeBytes")
        checksum = artifact.get("checksum")
        if (
            artifact.get("path") != file_name
            or artifact.get("mimeType") != mime_type
            or isinstance(size, bool)
            or not isinstance(size, int)
            or size < 1
            or size > max_bytes
            or not isinstance(checksum, str)
            or not DIGEST.fullmatch(checksum)
        ):
            raise HelperError("current package manifest is invalid")
        members[slot] = {
            "fileName": file_name,
            "sizeBytes": size,
            "contentSha256": checksum,
        }
    if set(members) != set(contracts):
        raise HelperError("current package manifest is invalid")
    manifest_digest = hashlib.sha256(raw_manifest).hexdigest()
    members["CANDIDATE_MANIFEST"] = {
        "fileName": "manifest.json",
        "sizeBytes": len(raw_manifest),
        "contentSha256": manifest_digest,
    }
    inventory_input = "".join(
        "|" + slot + ":" + member["contentSha256"]
        for slot, member in sorted(members.items())
    )
    return {
        "inventoryDigest": hashlib.sha256(
            inventory_input.encode("utf-8")
        ).hexdigest(),
        "members": members,
    }


def _deleted_result(receipt: Mapping[str, Any]) -> dict[str, Any]:
    return {
        "state": "DELETED",
        "attemptHandle": receipt["attemptHandle"],
        "markerDigest": receipt["markerDigest"],
        "cleanupAuthorizationDigest": receipt["cleanupAuthorizationDigest"],
        "deletionTombstoneDigest": receipt["deletionTombstoneDigest"],
    }


def _require_deletion_receipt_identity(
    payload: dict[str, Any],
) -> dict[str, Any]:
    _require_fields(payload, DELETE_FIELDS)
    return {
        "protocolVersion": PROTOCOL_VERSION,
        "nodeId": _require_opaque_handle(payload["nodeId"], NODE_HANDLE, "nodeId"),
        "jobHandle": _require_opaque_handle(
            payload["jobHandle"], JOB_HANDLE, "jobHandle"
        ),
        "attemptHandle": _require_attempt(payload["attemptHandle"]),
        "leaseEpoch": _require_positive_integer(payload["leaseEpoch"], "leaseEpoch"),
        "fencingTokenDigest": _require_digest(
            payload["fencingTokenDigest"], "fencingTokenDigest"
        ),
        "markerDigest": _require_digest(payload["markerDigest"], "markerDigest"),
        "cleanupAuthorizationDigest": _require_digest(
            payload["cleanupAuthorizationDigest"], "cleanupAuthorizationDigest"
        ),
        "deletionTombstoneDigest": _require_digest(
            payload["deletionTombstoneDigest"], "deletionTombstoneDigest"
        ),
    }


def _deletion_receipt_result(receipt: Mapping[str, Any]) -> dict[str, Any]:
    result = {
        "state": receipt["state"],
        "nodeId": receipt["nodeId"],
        "jobHandle": receipt["jobHandle"],
        "attemptHandle": receipt["attemptHandle"],
        "leaseEpoch": receipt["leaseEpoch"],
        "fencingTokenDigest": receipt["fencingTokenDigest"],
        "markerDigest": receipt["markerDigest"],
        "cleanupAuthorizationDigest": receipt["cleanupAuthorizationDigest"],
        "deletionTombstoneDigest": receipt["deletionTombstoneDigest"],
    }
    if receipt.get("state") == "ACKNOWLEDGED":
        result["dataHubAcknowledgementDigest"] = receipt[
            "dataHubAcknowledgementDigest"
        ]
    return result


def _json_bytes(value: Any) -> bytes:
    return json.dumps(
        value, ensure_ascii=True, allow_nan=False, sort_keys=True, separators=(",", ":")
    ).encode("utf-8")


def _json_digest(value: Any) -> str:
    return hashlib.sha256(_json_bytes(value)).hexdigest()


def _write_json_atomic(path: Path, value: Any) -> None:
    _write_bytes_atomic(path, _json_bytes(value), mode=0o600)


def _write_bytes_atomic(path: Path, content: bytes, *, mode: int) -> None:
    descriptor, temporary_name = tempfile.mkstemp(
        prefix=path.name + ".tmp-",
        dir=path.parent,
    )
    temporary = Path(temporary_name)
    try:
        os.chmod(temporary, mode)
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
        os.chmod(path, mode)
    finally:
        try:
            temporary.unlink()
        except FileNotFoundError:
            pass


def _reject_symlink(path: Path) -> None:
    if path.is_symlink():
        raise HelperError("workspace paths cannot contain symbolic links")


def _reject_links_recursively(path: Path) -> None:
    if not path.exists():
        raise HelperError("attempt workspace does not exist")
    _reject_symlink(path)
    for candidate in path.rglob("*"):
        if candidate.is_symlink():
            raise HelperError("attempt workspace cannot contain symbolic links")


def _reject_unsafe_tree(path: Path) -> None:
    if not path.exists():
        raise HelperError("attempt workspace does not exist")
    _reject_symlink(path)
    for candidate in path.rglob("*"):
        try:
            details = candidate.lstat()
        except OSError as error:
            raise HelperError("attempt workspace cannot be verified safely") from error
        if stat.S_ISLNK(details.st_mode):
            raise HelperError("attempt workspace cannot contain symbolic links")
        if stat.S_ISREG(details.st_mode) and details.st_nlink != 1:
            raise HelperError("attempt workspace cannot contain hard links")


def _lexists(path: Path) -> bool:
    try:
        path.lstat()
    except FileNotFoundError:
        return False
    return True


def _fsync_directory(path: Path) -> None:
    flags = os.O_RDONLY | getattr(os, "O_DIRECTORY", 0)
    try:
        descriptor = os.open(path, flags)
    except OSError as error:
        raise HelperError("attempt directory cannot be synchronized") from error
    try:
        os.fsync(descriptor)
    except OSError as error:
        raise HelperError("attempt directory cannot be synchronized") from error
    finally:
        os.close(descriptor)


def _require_regular_file(path: Path) -> None:
    try:
        mode = path.lstat().st_mode
    except FileNotFoundError as error:
        raise HelperError("required attempt file does not exist") from error
    if not stat.S_ISREG(mode):
        raise HelperError("required attempt file must be a regular file")


def _require_within(root: Path, candidate: Path) -> None:
    try:
        candidate.relative_to(root)
    except ValueError as error:
        raise HelperError("attempt path escaped its private root") from error


def _file_digest(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while True:
            chunk = stream.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _run_command(arguments: list[str], timeout_seconds: int) -> CommandResult:
    process: subprocess.Popen[bytes] | None = None
    try:
        process = subprocess.Popen(
            arguments,
            shell=False,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=_fixed_subprocess_environment(),
            close_fds=True,
        )
    except OSError as error:
        raise HelperError("fixed container operation could not complete") from error
    if process.stdout is None or process.stderr is None:
        process.kill()
        process.wait()
        raise HelperError("fixed container operation streams are unavailable")

    stdout = bytearray()
    stderr = bytearray()
    overflow = threading.Event()
    stream_errors: list[BaseException] = []

    def drain(stream: BinaryIO, destination: bytearray, limit: int) -> None:
        try:
            while True:
                chunk = stream.read(64 * 1024)
                if not chunk:
                    break
                remaining = limit - len(destination)
                if remaining > 0:
                    destination.extend(chunk[:remaining])
                if len(chunk) > remaining:
                    overflow.set()
                    try:
                        process.kill()
                    except OSError:
                        pass
        except BaseException as error:  # delivered to the owning thread
            stream_errors.append(error)
        finally:
            try:
                stream.close()
            except OSError:
                pass

    readers = [
        threading.Thread(
            target=drain,
            args=(process.stdout, stdout, COMMAND_STDOUT_MAX_BYTES),
            daemon=True,
        ),
        threading.Thread(
            target=drain,
            args=(process.stderr, stderr, COMMAND_STDERR_MAX_BYTES),
            daemon=True,
        ),
    ]
    for reader in readers:
        reader.start()
    try:
        return_code = process.wait(timeout=timeout_seconds)
    except subprocess.TimeoutExpired as error:
        process.kill()
        process.wait()
        for reader in readers:
            reader.join(2)
        raise HelperError("fixed container operation could not complete") from error
    for reader in readers:
        reader.join(2)
    if any(reader.is_alive() for reader in readers):
        process.kill()
        process.wait()
        raise HelperError("fixed container operation streams did not close")
    if stream_errors:
        raise HelperError("fixed container operation output could not be read") from (
            stream_errors[0]
        )
    if overflow.is_set():
        raise HelperError("fixed container operation output exceeded its limit")
    return CommandResult(
        return_code,
        bytes(stdout).decode("utf-8", errors="replace"),
        bytes(stderr).decode("utf-8", errors="replace"),
    )


def _filesystem_type(path: Path) -> str:
    resolved = path.resolve(strict=True)
    best_mount = Path("/")
    best_type = ""
    try:
        lines = Path("/proc/self/mountinfo").read_text(
            encoding="utf-8", errors="strict"
        ).splitlines()
    except OSError as error:
        raise HelperError("cannot prove the workspace filesystem type") from error
    for line in lines:
        before, separator, after = line.partition(" - ")
        if not separator:
            continue
        fields = before.split()
        after_fields = after.split()
        if len(fields) < 5 or not after_fields:
            continue
        mount = Path(fields[4].replace("\\040", " "))
        try:
            resolved.relative_to(mount)
        except ValueError:
            continue
        if len(mount.parts) >= len(best_mount.parts):
            best_mount = mount
            best_type = after_fields[0]
    return best_type


def main() -> int:
    if len(sys.argv) > 1:
        if sys.argv[1] != "--fd-keeper":
            return 64
        return _fd_keeper_main(sys.argv[1:])
    return run_binary_once(sys.stdin.buffer, sys.stdout.buffer)


if __name__ == "__main__":
    raise SystemExit(main())
