from dataclasses import dataclass
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import stat
import subprocess
import tempfile
import time
from typing import Any, Callable, Mapping

from zhuoyu_ifc_worker.sandbox import (
    resolve_attempt_root,
    resolve_input_file,
    resolve_output_path,
)


_IMMUTABLE_IMAGE = re.compile(
    r"(?:.+@sha256:|sha256:)[0-9a-f]{64}"
)
_IMMUTABLE_WORKER_BUILD = re.compile(r"git-[0-9a-f]{40}")
_CONTAINER_NAME = re.compile(r"[a-z0-9][a-z0-9_.-]{0,127}")
_CONTAINER_ID = re.compile(r"[0-9a-f]{64}")
_MAX_MANIFEST_BYTES = 4 * 1024 * 1024
_QUICK_3D_ARTIFACT_SLOTS = frozenset(
    {
        "QUICK_3D_MODEL",
        "MODEL_METADATA",
        "COMPONENT_INDEX",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
    }
)
_FORBIDDEN_STORAGE_CREDENTIALS = frozenset(
    {
        "AWS_ACCESS_KEY_ID",
        "AWS_SECRET_ACCESS_KEY",
        "AWS_SESSION_TOKEN",
        "AWS_WEB_IDENTITY_TOKEN_FILE",
        "AWS_CONTAINER_CREDENTIALS_RELATIVE_URI",
        "AWS_CONTAINER_CREDENTIALS_FULL_URI",
        "MINIO_ACCESS_KEY",
        "MINIO_SECRET_KEY",
        "MINIO_ROOT_USER",
        "MINIO_ROOT_PASSWORD",
        "S3_ACCESS_KEY",
        "S3_SECRET_KEY",
    }
)


class SandboxPolicyError(ValueError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


class WorkerCredentialError(SandboxPolicyError):
    pass


def reject_storage_credentials(environment: Mapping[str, str]) -> None:
    if any(environment.get(name) for name in _FORBIDDEN_STORAGE_CREDENTIALS):
        raise WorkerCredentialError(
            "WORKER_CREDENTIALS_FORBIDDEN",
            "Storage credentials must not enter the IFC Worker",
        )


def require_immutable_worker_build_id(value: str | None) -> str:
    if value is None or not _IMMUTABLE_WORKER_BUILD.fullmatch(value):
        raise SandboxPolicyError(
            "WORKER_BUILD_NOT_IMMUTABLE",
            "Worker build id must use one full immutable Git SHA",
        )
    return value


def require_matching_worker_build_id(
    value: str | None,
    environment: Mapping[str, str],
) -> str:
    requested = require_immutable_worker_build_id(value)
    image_build_id = environment.get("BIM_LW_WORKER_BUILD_ID")
    if image_build_id is None:
        raise SandboxPolicyError(
            "WORKER_IMAGE_BUILD_ID_MISSING",
            "Worker image does not expose one immutable build identity",
        )
    baked = require_immutable_worker_build_id(image_build_id)
    if requested != baked:
        raise SandboxPolicyError(
            "WORKER_BUILD_ID_MISMATCH",
            "Requested worker build does not match the immutable image build",
        )
    return requested


@dataclass(frozen=True)
class SandboxAttemptResult:
    status: str
    error_code: str | None
    exit_code: int
    stdout: str


@dataclass(frozen=True)
class SandboxLimits:
    cpu_cores: float = 2.0
    memory_bytes: int = 2 * 1024 * 1024 * 1024
    pids: int = 128
    wall_seconds: float = 30 * 60
    temp_bytes: int = 2 * 1024 * 1024 * 1024
    max_input_bytes: int = 1024 * 1024 * 1024
    max_output_bytes: int = 4 * 1024 * 1024 * 1024
    max_log_bytes: int = 1024 * 1024

    def __post_init__(self) -> None:
        if not 0 < self.cpu_cores <= 64:
            raise SandboxPolicyError(
                "WORKER_LIMIT_INVALID",
                "CPU limit must be between zero and 64 cores",
            )
        if (
            not math.isfinite(self.wall_seconds)
            or not 0 < self.wall_seconds <= 24 * 60 * 60
        ):
            raise SandboxPolicyError(
                "WORKER_LIMIT_INVALID",
                "Wall-clock limit must be finite and no greater than 24 hours",
            )
        for value in (
            self.memory_bytes,
            self.pids,
            self.temp_bytes,
            self.max_input_bytes,
            self.max_output_bytes,
            self.max_log_bytes,
        ):
            if value <= 0:
                raise SandboxPolicyError(
                    "WORKER_LIMIT_INVALID",
                    "Sandbox limits must be positive",
                )


@dataclass(frozen=True)
class ContainerAttemptSpec:
    attempt_root: Path
    source_relative_path: str
    output_relative_directory: str
    worker_image: str
    worker_build_id: str
    preset: str = "balanced"
    threads: int = 1

    def __post_init__(self) -> None:
        if not _IMMUTABLE_IMAGE.fullmatch(self.worker_image):
            raise SandboxPolicyError(
                "WORKER_IMAGE_NOT_IMMUTABLE",
                "Worker image must use one immutable sha256 digest",
            )
        require_immutable_worker_build_id(self.worker_build_id)
        if self.preset not in {"fast", "balanced"}:
            raise SandboxPolicyError(
                "WORKER_PRESET_INVALID",
                "Worker preset is not supported",
            )
        if not 1 <= self.threads <= 8:
            raise SandboxPolicyError(
                "WORKER_THREADS_INVALID",
                "Worker threads must be between one and eight",
            )
        output = Path(self.output_relative_directory)
        if output.parent != Path("."):
            raise SandboxPolicyError(
                "WORKER_OUTPUT_LAYOUT_INVALID",
                "Sandbox output must be one top-level attempt directory",
            )


def build_container_command(
    spec: ContainerAttemptSpec,
    limits: SandboxLimits,
    *,
    runtime: str,
    container_name: str,
    host_system: str | None = None,
    cidfile_path: Path | None = None,
) -> tuple[str, ...]:
    if runtime not in {"docker", "podman"}:
        raise SandboxPolicyError(
            "WORKER_RUNTIME_INVALID",
            "Only Docker or Podman container runtimes are supported",
        )
    if not _CONTAINER_NAME.fullmatch(container_name):
        raise SandboxPolicyError(
            "WORKER_CONTAINER_NAME_INVALID",
            "Container name has an invalid format",
        )
    cidfile_options: tuple[str, ...] = ()
    if cidfile_path is not None:
        cidfile_path = cidfile_path.resolve(strict=False)
        if cidfile_path.exists() or cidfile_path.parent.stat().st_mode & 0o077:
            raise SandboxPolicyError(
                "WORKER_CIDFILE_UNSAFE",
                "Container ID file must be new and stored in a private directory",
            )
        cidfile_options = ("--cidfile", str(cidfile_path))
    actual_host_system = host_system or platform.system()
    if runtime == "docker" and actual_host_system != "Darwin":
        raise SandboxPolicyError(
            "WORKER_RUNTIME_ISOLATION_UNAVAILABLE",
            "Docker bind execution is candidate-only on Docker Desktop; "
            "Linux workers must use rootless Podman keep-id isolation",
        )
    attempt_root = resolve_attempt_root(spec.attempt_root)
    source = resolve_input_file(
        attempt_root,
        spec.source_relative_path,
    )
    output = resolve_output_path(
        attempt_root,
        spec.output_relative_directory,
    )
    if output.exists():
        raise SandboxPolicyError(
            "WORKER_OUTPUT_EXISTS",
            "Attempt output already exists",
        )
    if source.stat().st_size > limits.max_input_bytes:
        raise SandboxPolicyError(
            "WORKER_INPUT_LIMIT_EXCEEDED",
            "Attempt input exceeds the configured byte limit",
        )
    if "," in str(attempt_root) or "," in str(source):
        raise SandboxPolicyError(
            "WORKER_MOUNT_PATH_INVALID",
            "Attempt paths must not contain mount separators",
        )
    attempt_uid, attempt_gid = _require_attempt_bind_permissions(
        attempt_root,
        source,
        output.parent,
    )

    container_source = (
        Path("/attempt") / Path(spec.source_relative_path)
    ).as_posix()
    root_mount = f"type=bind,src={attempt_root},dst=/attempt"
    source_mount = (
        f"type=bind,src={source},dst={container_source},readonly"
    )
    cpu_limit = f"{limits.cpu_cores:g}"
    if runtime == "docker":
        identity_options = ("--user", "65532:65532")
    else:
        identity_options = (
            "--user",
            f"{attempt_uid}:{attempt_gid}",
            "--userns",
            "keep-id",
        )
    return (
        runtime,
        "run",
        "--rm",
        "--init",
        "--name",
        container_name,
        *cidfile_options,
        "--network",
        "none",
        "--read-only",
        "--ipc",
        "none",
        "--cap-drop",
        "ALL",
        "--security-opt",
        "no-new-privileges=true",
        *identity_options,
        "--cpus",
        cpu_limit,
        "--memory",
        str(limits.memory_bytes),
        "--memory-swap",
        str(limits.memory_bytes),
        "--memory-swappiness",
        "0",
        "--pids-limit",
        str(limits.pids),
        "--ulimit",
        "nofile=4096:4096",
        "--tmpfs",
        (
            "/tmp:rw,noexec,nosuid,nodev,"
            f"size={limits.temp_bytes}"
        ),
        "--tmpfs",
        "/home/worker:rw,noexec,nosuid,nodev,size=16777216",
        "--mount",
        root_mount,
        "--mount",
        source_mount,
        "--workdir",
        "/attempt",
        "--env",
        "PYTHONDONTWRITEBYTECODE=1",
        "--label",
        f"com.zhuoyu.bim-lw.worker-build-id={spec.worker_build_id}",
        "--entrypoint",
        "zhuoyu-ifc-worker",
        spec.worker_image,
        "--attempt-root",
        "/attempt",
        "--source",
        Path(spec.source_relative_path).as_posix(),
        "--output",
        Path(spec.output_relative_directory).as_posix(),
        "--preset",
        spec.preset,
        "--threads",
        str(spec.threads),
        "--worker-build-id",
        spec.worker_build_id,
    )


def run_container_attempt(
    spec: ContainerAttemptSpec,
    limits: SandboxLimits,
    *,
    runtime: str = "docker",
    container_name: str,
    host_system: str | None = None,
    popen_factory: Callable[..., Any] = subprocess.Popen,
    control_runner: Callable[[tuple[str, ...]], Any] | None = None,
    monotonic: Callable[[], float] = time.monotonic,
    sleeper: Callable[[float], None] = time.sleep,
    process_group_killer: Callable[[int, int], None] = os.killpg,
) -> SandboxAttemptResult:
    host_environment = _sanitized_host_environment()
    run_control = control_runner or (
        lambda control_command: subprocess.run(
            control_command,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            env=host_environment,
            check=False,
            timeout=10,
        )
    )
    started_at = monotonic()
    with tempfile.TemporaryDirectory(prefix=".bim-lw-ifc-watchdog-") as logs:
        watchdog_root = Path(logs)
        watchdog_root.chmod(0o700)
        cidfile_path = watchdog_root / "container.cid"
        command = build_container_command(
            spec,
            limits,
            runtime=runtime,
            container_name=container_name,
            host_system=host_system,
            cidfile_path=cidfile_path,
        )
        stdout_path = watchdog_root / "stdout.log"
        stderr_path = watchdog_root / "stderr.log"
        with (
            stdout_path.open("wb") as stdout_stream,
            stderr_path.open("wb") as stderr_stream,
        ):
            process = popen_factory(
                command,
                stdin=subprocess.DEVNULL,
                stdout=stdout_stream,
                stderr=stderr_stream,
                env=host_environment,
                start_new_session=True,
                close_fds=True,
            )
            error_code: str | None = None
            while True:
                try:
                    if process.poll() is not None:
                        break
                    if monotonic() - started_at > limits.wall_seconds:
                        error_code = "WORKER_WALL_CLOCK_EXCEEDED"
                        break
                    if _output_usage_bytes(spec) > limits.max_output_bytes:
                        error_code = "WORKER_OUTPUT_LIMIT_EXCEEDED"
                        break
                    if _temporary_usage_bytes(spec) > limits.temp_bytes:
                        error_code = "WORKER_TEMP_LIMIT_EXCEEDED"
                        break
                    if (
                        stdout_path.stat().st_size
                        + stderr_path.stat().st_size
                        > limits.max_log_bytes
                    ):
                        error_code = "WORKER_LOG_LIMIT_EXCEEDED"
                        break
                except SandboxPolicyError as error:
                    error_code = error.code
                    break
                except Exception:
                    error_code = "WORKER_WATCHDOG_FAILED"
                    break
                sleeper(0.1)
            if error_code is not None:
                _force_stop_attempt(
                    process,
                    runtime=runtime,
                    cidfile_path=cidfile_path,
                    control_runner=run_control,
                    process_group_killer=process_group_killer,
                )
                _cleanup_failed_attempt(spec)
                return SandboxAttemptResult(
                    status="FAILED",
                    error_code=error_code,
                    exit_code=-9,
                    stdout="",
                )
            exit_code = int(process.returncode)
        stdout = _read_bounded_text(stdout_path, limits.max_log_bytes)
        try:
            output_limit_exceeded = (
                _output_usage_bytes(spec) > limits.max_output_bytes
            )
        except SandboxPolicyError as error:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code=error.code,
                exit_code=exit_code,
                stdout="",
            )
        except Exception:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code="WORKER_OUTPUT_VALIDATION_FAILED",
                exit_code=exit_code,
                stdout="",
            )
        if output_limit_exceeded:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code="WORKER_OUTPUT_LIMIT_EXCEEDED",
                exit_code=exit_code,
                stdout="",
            )
        if exit_code != 0:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code="WORKER_PROCESS_FAILED",
                exit_code=exit_code,
                stdout="",
            )
        try:
            _require_completed_output(spec)
        except SandboxPolicyError as error:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code=error.code,
                exit_code=exit_code,
                stdout="",
            )
        except Exception:
            _cleanup_failed_attempt(spec)
            return SandboxAttemptResult(
                status="FAILED",
                error_code="WORKER_OUTPUT_VALIDATION_FAILED",
                exit_code=exit_code,
                stdout="",
            )
        return SandboxAttemptResult(
            status="SUCCEEDED",
            error_code=None,
            exit_code=0,
            stdout=stdout,
        )


def _force_stop_attempt(
    process: Any,
    *,
    runtime: str,
    cidfile_path: Path,
    control_runner: Callable[[tuple[str, ...]], Any],
    process_group_killer: Callable[[int, int], None],
) -> None:
    _force_remove_container(runtime, cidfile_path, control_runner)
    try:
        process_group_killer(process.pid, signal.SIGKILL)
    except (OSError, ProcessLookupError):
        pass
    try:
        process.wait(timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        pass


def _force_remove_container(
    runtime: str,
    cidfile_path: Path,
    control_runner: Callable[[tuple[str, ...]], Any],
) -> None:
    container_id = _read_container_id(cidfile_path)
    if container_id is None:
        return
    try:
        control_runner((runtime, "rm", "--force", container_id))
    except Exception:
        pass


def _read_container_id(cidfile_path: Path) -> str | None:
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        descriptor = os.open(cidfile_path, flags)
    except OSError:
        return None
    try:
        file_stat = os.fstat(descriptor)
        if not stat.S_ISREG(file_stat.st_mode) or file_stat.st_size > 65:
            return None
        payload = os.read(descriptor, 66).decode("ascii", errors="strict").strip()
    except (OSError, UnicodeDecodeError):
        return None
    finally:
        os.close(descriptor)
    if not _CONTAINER_ID.fullmatch(payload):
        return None
    return payload


def _cleanup_failed_attempt(spec: ContainerAttemptSpec) -> None:
    root = resolve_attempt_root(spec.attempt_root)
    output = Path(spec.output_relative_directory)
    output_name = output.name
    output_parent = root / output.parent
    candidates = [
        output_parent / output_name,
        output_parent / f".{output_name}.lock",
        *output_parent.glob(f".{output_name}.*"),
        *output_parent.glob(".bim-lw-input.*"),
    ]
    for candidate in candidates:
        try:
            candidate_lstat = candidate.lstat()
        except OSError:
            continue
        del candidate_lstat
        if candidate.is_symlink() or candidate.is_file():
            candidate.unlink(missing_ok=True)
        elif candidate.is_dir():
            shutil.rmtree(candidate, ignore_errors=True)


def _read_bounded_text(path: Path, max_bytes: int) -> str:
    with path.open("rb") as stream:
        return stream.read(max_bytes).decode("utf-8", errors="replace")


def _output_usage_bytes(spec: ContainerAttemptSpec) -> int:
    root = resolve_attempt_root(spec.attempt_root)
    output = Path(spec.output_relative_directory)
    parent = root / output.parent
    candidates = {
        parent / output.name,
        *parent.glob(f".{output.name}.*"),
    }
    return sum(_tree_size_bytes(candidate) for candidate in candidates)


def _temporary_usage_bytes(spec: ContainerAttemptSpec) -> int:
    root = resolve_attempt_root(spec.attempt_root)
    output = Path(spec.output_relative_directory)
    parent = root / output.parent
    return sum(
        _tree_size_bytes(candidate)
        for candidate in parent.glob(".bim-lw-input.*")
    )


def _tree_size_bytes(path: Path) -> int:
    try:
        path_lstat = path.lstat()
    except OSError:
        return 0
    if path.is_symlink():
        raise SandboxPolicyError(
            "WORKER_OUTPUT_PATH_UNSAFE",
            "Worker output paths must not contain symlinks",
        )
    if path.is_file():
        return path_lstat.st_size
    if not path.is_dir():
        raise SandboxPolicyError(
            "WORKER_OUTPUT_PATH_UNSAFE",
            "Worker output paths must contain only files and directories",
        )
    return sum(_tree_size_bytes(child) for child in path.iterdir())


def _sanitized_host_environment() -> dict[str, str]:
    return {
        "LANG": "C.UTF-8",
        "LC_ALL": "C.UTF-8",
        "PATH": "/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin",
    }


def _require_completed_output(spec: ContainerAttemptSpec) -> None:
    root = resolve_attempt_root(spec.attempt_root)
    try:
        output = resolve_output_path(root, spec.output_relative_directory)
    except ValueError as error:
        raise SandboxPolicyError(
            "WORKER_OUTPUT_PATH_UNSAFE",
            "Worker output path failed sandbox validation",
        ) from error
    try:
        output_stat = output.lstat()
    except OSError as error:
        raise SandboxPolicyError(
            "WORKER_OUTPUT_MISSING",
            "Worker completed without publishing an artifact set",
        ) from error
    if output.is_symlink() or not output.is_dir():
        raise SandboxPolicyError(
            "WORKER_OUTPUT_PATH_UNSAFE",
            "Worker output must be one real directory",
        )
    manifest = output / "manifest.json"
    try:
        manifest_stat = manifest.lstat()
    except OSError as error:
        raise SandboxPolicyError(
            "WORKER_MANIFEST_MISSING",
            "Worker completed without publishing a manifest",
        ) from error
    del output_stat
    if manifest.is_symlink() or not manifest.is_file() or manifest_stat.st_size == 0:
        raise SandboxPolicyError(
            "WORKER_MANIFEST_INVALID",
            "Worker manifest must be one non-empty regular file",
        )
    decoded = _require_manifest_identity(manifest, spec.worker_build_id)
    _require_manifest_artifacts(output, decoded)


def _require_manifest_identity(
    manifest: Path,
    worker_build_id: str,
) -> dict[str, Any]:
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        descriptor = os.open(manifest, flags)
    except OSError as error:
        raise SandboxPolicyError(
            "WORKER_MANIFEST_INVALID",
            "Worker manifest could not be opened safely",
        ) from error
    try:
        manifest_stat = os.fstat(descriptor)
        if (
            not stat.S_ISREG(manifest_stat.st_mode)
            or manifest_stat.st_size <= 0
            or manifest_stat.st_size > _MAX_MANIFEST_BYTES
        ):
            raise SandboxPolicyError(
                "WORKER_MANIFEST_INVALID",
                "Worker manifest has an invalid file identity or size",
            )
        chunks: list[bytes] = []
        remaining = manifest_stat.st_size + 1
        while remaining > 0:
            chunk = os.read(descriptor, remaining)
            if not chunk:
                break
            chunks.append(chunk)
            remaining -= len(chunk)
        payload = b"".join(chunks)
        after = os.fstat(descriptor)
        if (
            len(payload) != manifest_stat.st_size
            or manifest_stat.st_dev != after.st_dev
            or manifest_stat.st_ino != after.st_ino
            or manifest_stat.st_size != after.st_size
            or manifest_stat.st_mtime_ns != after.st_mtime_ns
            or manifest_stat.st_ctime_ns != after.st_ctime_ns
        ):
            raise SandboxPolicyError(
                "WORKER_MANIFEST_INVALID",
                "Worker manifest changed while it was being verified",
            )
    finally:
        os.close(descriptor)
    try:
        decoded = json.loads(payload)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise SandboxPolicyError(
            "WORKER_MANIFEST_INVALID",
            "Worker manifest is not valid JSON",
        ) from error
    if not isinstance(decoded, dict):
        raise SandboxPolicyError(
            "WORKER_MANIFEST_IDENTITY_MISMATCH",
            "Worker manifest must contain one JSON object",
        )
    converter = decoded.get("converter")
    if (
        decoded.get("manifestSchemaVersion") != "bim-lw-artifact-set/1"
        or decoded.get("profile") != "QUICK_3D"
        or decoded.get("publicationState") != "CANDIDATE_UNBOUND"
        or decoded.get("readyForBimView") is not False
        or not isinstance(converter, dict)
        or converter.get("workerBuildId") != worker_build_id
    ):
        raise SandboxPolicyError(
            "WORKER_MANIFEST_IDENTITY_MISMATCH",
            "Worker manifest does not match the requested immutable candidate",
        )
    return decoded


def _require_manifest_artifacts(
    output: Path,
    manifest: Mapping[str, Any],
) -> None:
    artifacts = manifest.get("artifacts")
    if not isinstance(artifacts, list) or len(artifacts) != len(
        _QUICK_3D_ARTIFACT_SLOTS
    ):
        raise SandboxPolicyError(
            "WORKER_ARTIFACT_SET_INVALID",
            "Worker manifest does not contain the exact QUICK_3D artifact set",
        )
    observed_slots: set[str] = set()
    observed_paths: set[str] = set()
    for artifact in artifacts:
        if not isinstance(artifact, dict):
            raise SandboxPolicyError(
                "WORKER_ARTIFACT_SET_INVALID",
                "Worker artifact entries must be objects",
            )
        slot = artifact.get("slot")
        relative_path = artifact.get("path")
        checksum = artifact.get("checksum")
        size_bytes = artifact.get("sizeBytes")
        if (
            slot not in _QUICK_3D_ARTIFACT_SLOTS
            or not isinstance(relative_path, str)
            or Path(relative_path).parent != Path(".")
            or Path(relative_path).name != relative_path
            or relative_path == "manifest.json"
            or not isinstance(checksum, str)
            or not re.fullmatch(r"[0-9a-f]{64}", checksum)
            or not isinstance(size_bytes, int)
            or isinstance(size_bytes, bool)
            or size_bytes <= 0
            or slot in observed_slots
            or relative_path in observed_paths
        ):
            raise SandboxPolicyError(
                "WORKER_ARTIFACT_SET_INVALID",
                "Worker artifact identity is invalid or duplicated",
            )
        _require_one_artifact(
            output / relative_path,
            expected_size=size_bytes,
            expected_checksum=checksum,
        )
        observed_slots.add(slot)
        observed_paths.add(relative_path)
    if observed_slots != _QUICK_3D_ARTIFACT_SLOTS:
        raise SandboxPolicyError(
            "WORKER_ARTIFACT_SET_INVALID",
            "Worker manifest is missing one required QUICK_3D slot",
        )
    try:
        output_names = {child.name for child in output.iterdir()}
    except OSError as error:
        raise SandboxPolicyError(
            "WORKER_ARTIFACT_SET_INVALID",
            "Worker output directory could not be enumerated safely",
        ) from error
    if output_names != observed_paths | {"manifest.json"}:
        raise SandboxPolicyError(
            "WORKER_ARTIFACT_SET_INVALID",
            "Worker output contains unlisted or missing artifacts",
        )


def _require_one_artifact(
    path: Path,
    *,
    expected_size: int,
    expected_checksum: str,
) -> None:
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        descriptor = os.open(path, flags)
    except OSError as error:
        raise SandboxPolicyError(
            "WORKER_ARTIFACT_SET_INVALID",
            "Worker artifact could not be opened safely",
        ) from error
    try:
        before = os.fstat(descriptor)
        if not stat.S_ISREG(before.st_mode) or before.st_size != expected_size:
            raise SandboxPolicyError(
                "WORKER_ARTIFACT_SET_INVALID",
                "Worker artifact size or file identity does not match manifest",
            )
        digest = hashlib.sha256()
        while True:
            chunk = os.read(descriptor, 1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
        after = os.fstat(descriptor)
        if (
            before.st_dev != after.st_dev
            or before.st_ino != after.st_ino
            or before.st_size != after.st_size
            or before.st_mtime_ns != after.st_mtime_ns
            or before.st_ctime_ns != after.st_ctime_ns
            or digest.hexdigest() != expected_checksum
        ):
            raise SandboxPolicyError(
                "WORKER_ARTIFACT_SET_INVALID",
                "Worker artifact changed or failed checksum verification",
            )
    finally:
        os.close(descriptor)


def _require_attempt_bind_permissions(
    attempt_root: Path,
    source: Path,
    output_parent: Path,
) -> tuple[int, int]:
    root_stat = attempt_root.stat()
    root_mode = root_stat.st_mode & 0o777
    if (
        root_stat.st_uid == 0
        or root_mode != 0o700
    ):
        raise SandboxPolicyError(
            "WORKER_ATTEMPT_PERMISSIONS_UNSAFE",
            "Attempt root must be owned by a non-root user and not writable "
            "by group or other",
        )
    for path in (source, output_parent):
        path_stat = path.stat()
        path_mode = path_stat.st_mode & 0o777
        if (
            path_stat.st_uid != root_stat.st_uid
            or path_stat.st_gid != root_stat.st_gid
            or path_mode & 0o022
            or path_mode & 0o400 == 0
        ):
            raise SandboxPolicyError(
                "WORKER_ATTEMPT_PERMISSIONS_UNSAFE",
                "Attempt bind contents must use the private attempt owner",
            )
    if output_parent.stat().st_mode & 0o300 != 0o300:
        raise SandboxPolicyError(
            "WORKER_ATTEMPT_PERMISSIONS_UNSAFE",
            "Attempt output parent must be writable by its owner",
        )
    return root_stat.st_uid, root_stat.st_gid
