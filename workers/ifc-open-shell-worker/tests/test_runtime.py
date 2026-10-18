import hashlib
import json
import math
import os
from pathlib import Path

import pytest

from zhuoyu_ifc_worker.runtime import (
    ContainerAttemptSpec,
    SandboxLimits,
    SandboxPolicyError,
    build_container_command,
    run_container_attempt,
)


def _publish_valid_artifact_set(output: Path, worker_build_id: str) -> None:
    output.mkdir(exist_ok=True)
    artifact_files = {
        "QUICK_3D_MODEL": ("quick-3d.glb", b"glTF-candidate"),
        "MODEL_METADATA": ("model-metadata.json", b'{"model":true}'),
        "COMPONENT_INDEX": ("component-index.json", b'{"items":[]}'),
        "QUALITY_REPORT": ("quality-report.json", b'{"passed":true}'),
        "THUMBNAIL_IMAGE": ("thumbnail.png", b"PNG-candidate"),
    }
    artifacts = []
    for slot, (name, payload) in artifact_files.items():
        (output / name).write_bytes(payload)
        artifacts.append(
            {
                "slot": slot,
                "path": name,
                "checksum": hashlib.sha256(payload).hexdigest(),
                "sizeBytes": len(payload),
            }
        )
    (output / "manifest.json").write_text(
        json.dumps(
            {
                "manifestSchemaVersion": "bim-lw-artifact-set/1",
                "profile": "QUICK_3D",
                "publicationState": "CANDIDATE_UNBOUND",
                "readyForBimView": False,
                "converter": {
                    "workerBuildId": worker_build_id,
                },
                "artifacts": artifacts,
            }
        ),
        encoding="utf-8",
    )


def test_container_spec_requires_immutable_image_and_worker_build_id(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")

    with pytest.raises(SandboxPolicyError) as mutable_image:
        ContainerAttemptSpec(
            attempt_root=tmp_path,
            source_relative_path=source.name,
            output_relative_directory="artifact-set",
            worker_image="registry.invalid/zhuoyu-ifc-worker:latest",
            worker_build_id="git-" + ("a" * 40),
        )
    assert mutable_image.value.code == "WORKER_IMAGE_NOT_IMMUTABLE"

    with pytest.raises(SandboxPolicyError) as mutable_build:
        ContainerAttemptSpec(
            attempt_root=tmp_path,
            source_relative_path=source.name,
            output_relative_directory="artifact-set",
            worker_image=(
                "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
            ),
            worker_build_id="UNVERSIONED_CANDIDATE",
        )
    assert mutable_build.value.code == "WORKER_BUILD_NOT_IMMUTABLE"

    with pytest.raises(SandboxPolicyError) as excessive_threads:
        ContainerAttemptSpec(
            attempt_root=tmp_path,
            source_relative_path=source.name,
            output_relative_directory="artifact-set",
            worker_image="sha256:" + ("b" * 64),
            worker_build_id="git-" + ("a" * 40),
            threads=9,
        )
    assert excessive_threads.value.code == "WORKER_THREADS_INVALID"


def test_container_command_is_fail_closed_and_resource_bounded(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image=(
            "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
        ),
        worker_build_id="git-" + ("a" * 40),
    )
    limits = SandboxLimits(
        cpu_cores=1.5,
        memory_bytes=512 * 1024 * 1024,
        pids=48,
        wall_seconds=300,
        temp_bytes=128 * 1024 * 1024,
        max_input_bytes=64 * 1024 * 1024,
        max_output_bytes=256 * 1024 * 1024,
    )

    command = build_container_command(
        spec,
        limits,
        runtime="docker",
        container_name="bim-lw-ifc-attempt-01",
        host_system="Darwin",
    )

    assert command[0] == "docker"
    assert _option(command, "--network") == "none"
    assert "--read-only" in command
    assert command.count("--cap-drop") == 1
    assert _option(command, "--cap-drop") == "ALL"
    assert _option(command, "--security-opt") == "no-new-privileges=true"
    assert _option(command, "--user") == "65532:65532"
    assert "--userns" not in command
    assert _option(command, "--cpus") == "1.5"
    assert _option(command, "--memory") == str(limits.memory_bytes)
    assert _option(command, "--memory-swap") == str(limits.memory_bytes)
    assert _option(command, "--pids-limit") == str(limits.pids)
    assert _option(command, "--entrypoint") == "zhuoyu-ifc-worker"
    assert _option(command, "--tmpfs").endswith(
        f"size={limits.temp_bytes}"
    )
    assert "--privileged" not in command
    assert not any(
        name in " ".join(command)
        for name in (
            "AWS_ACCESS_KEY_ID",
            "AWS_SECRET_ACCESS_KEY",
            "MINIO_ACCESS_KEY",
            "MINIO_SECRET_KEY",
        )
    )
    assert command[-2:] == (
        "--worker-build-id",
        spec.worker_build_id,
    )
    assert command[command.index(spec.worker_image) + 1] == "--attempt-root"
    root_mount = command[command.index("--mount") + 1]
    assert root_mount.endswith("dst=/attempt")
    assert ",rw" not in root_mount


@pytest.mark.parametrize("wall_seconds", (math.nan, math.inf, -math.inf))
def test_sandbox_rejects_non_finite_wall_clock_limits(
    wall_seconds: float,
) -> None:
    with pytest.raises(SandboxPolicyError) as raised:
        SandboxLimits(wall_seconds=wall_seconds)
    assert raised.value.code == "WORKER_LIMIT_INVALID"


def test_linux_worker_requires_rootless_podman_identity_isolation(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )

    with pytest.raises(SandboxPolicyError) as docker_error:
        build_container_command(
            spec,
            SandboxLimits(),
            runtime="docker",
            container_name="bim-lw-ifc-linux-docker",
            host_system="Linux",
        )
    assert docker_error.value.code == "WORKER_RUNTIME_ISOLATION_UNAVAILABLE"

    podman_command = build_container_command(
        spec,
        SandboxLimits(),
        runtime="podman",
        container_name="bim-lw-ifc-linux-podman",
        host_system="Linux",
    )
    assert _option(podman_command, "--user") == f"{os.getuid()}:{os.getgid()}"
    assert _option(podman_command, "--userns") == "keep-id"


def test_linux_rootless_podman_attempt_uses_the_formal_runner_path(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )
    observed: dict[str, tuple[str, ...]] = {}

    class PublishedProcess:
        pid = 4300
        returncode = 0

        def poll(self):
            _publish_valid_artifact_set(
                tmp_path / "artifact-set",
                spec.worker_build_id,
            )
            return 0

    def popen(command, **kwargs):
        observed["command"] = tuple(command)
        return PublishedProcess()

    result = run_container_attempt(
        spec,
        SandboxLimits(),
        runtime="podman",
        container_name="bim-lw-ifc-linux-formal",
        host_system="Linux",
        popen_factory=popen,
    )

    assert result.status == "SUCCEEDED"
    assert _option(observed["command"], "--userns") == "keep-id"
    assert _option(observed["command"], "--network") == "none"


def test_container_rejects_a_world_writable_attempt_bind(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    tmp_path.chmod(0o777)
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image=(
            "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
        ),
        worker_build_id="git-" + ("a" * 40),
    )

    with pytest.raises(SandboxPolicyError) as raised:
        build_container_command(
            spec,
            SandboxLimits(),
            runtime="docker",
            container_name="bim-lw-ifc-unsafe-bind",
            host_system="Darwin",
        )

    assert raised.value.code == "WORKER_ATTEMPT_PERMISSIONS_UNSAFE"


def test_container_rejects_an_attempt_bind_visible_to_other_users(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    tmp_path.chmod(0o755)
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )

    with pytest.raises(SandboxPolicyError) as raised:
        build_container_command(
            spec,
            SandboxLimits(),
            runtime="docker",
            container_name="bim-lw-ifc-visible-bind",
            host_system="Darwin",
        )

    assert raised.value.code == "WORKER_ATTEMPT_PERMISSIONS_UNSAFE"


def _option(command: tuple[str, ...], name: str) -> str:
    return command[command.index(name) + 1]


def test_external_watchdog_force_removes_a_native_hang(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    stale_snapshot = tmp_path / ".bim-lw-input.hung"
    stale_snapshot.mkdir()
    (stale_snapshot / "source.ifc").write_bytes(source.read_bytes())
    stale_staging = tmp_path / ".artifact-set.hung"
    stale_staging.mkdir()
    (stale_staging / "partial.glb").write_bytes(b"partial")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image=(
            "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
        ),
        worker_build_id="git-" + ("a" * 40),
    )
    limits = SandboxLimits(wall_seconds=5)
    observed: dict[str, object] = {}
    container_id = "d" * 64

    class HungProcess:
        pid = 4321
        returncode = None

        def poll(self):
            return None

        def wait(self, timeout=None):
            observed["wait_timeout"] = timeout
            return -9

    def popen(command, **kwargs):
        observed["command"] = tuple(command)
        observed["environment"] = kwargs["env"]
        Path(_option(tuple(command), "--cidfile")).write_text(
            container_id,
            encoding="ascii",
        )
        return HungProcess()

    control_commands: list[tuple[str, ...]] = []
    killed_process_groups: list[tuple[int, int]] = []
    times = iter((0.0, 0.0, 6.0))

    result = run_container_attempt(
        spec,
        limits,
        runtime="docker",
        container_name="bim-lw-ifc-hung-01",
        host_system="Darwin",
        popen_factory=popen,
        control_runner=lambda command: control_commands.append(tuple(command)),
        monotonic=lambda: next(times),
        sleeper=lambda _seconds: None,
        process_group_killer=lambda pid, signal_number: (
            killed_process_groups.append((pid, signal_number))
        ),
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_WALL_CLOCK_EXCEEDED"
    assert control_commands == [
        ("docker", "rm", "--force", container_id)
    ]
    assert killed_process_groups == [(4321, 9)]
    assert observed["environment"] == {
        "LANG": "C.UTF-8",
        "LC_ALL": "C.UTF-8",
        "PATH": (
            "/usr/local/bin:/opt/homebrew/bin:"
            "/usr/bin:/bin:/usr/sbin:/sbin"
        ),
    }
    assert observed["wait_timeout"] == 5
    assert not stale_snapshot.exists()
    assert not stale_staging.exists()


def test_nonzero_container_start_does_not_remove_an_unowned_name(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )
    control_commands: list[tuple[str, ...]] = []

    class NameCollisionProcess:
        pid = 4327
        returncode = 125

        def poll(self):
            return 125

    result = run_container_attempt(
        spec,
        SandboxLimits(),
        runtime="docker",
        container_name="bim-lw-ifc-name-collision",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: NameCollisionProcess(),
        control_runner=lambda command: control_commands.append(tuple(command)),
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_PROCESS_FAILED"
    assert control_commands == []


def test_external_watchdog_stops_output_limit_overrun(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image=(
            "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
        ),
        worker_build_id="git-" + ("a" * 40),
    )
    limits = SandboxLimits(
        wall_seconds=300,
        max_output_bytes=4,
    )
    staging = tmp_path / ".artifact-set.growing"

    class GrowingProcess:
        pid = 4322
        returncode = None

        def poll(self):
            staging.mkdir(exist_ok=True)
            (staging / "partial.glb").write_bytes(b"12345")
            return None

        def wait(self, timeout=None):
            return -9

    result = run_container_attempt(
        spec,
        limits,
        runtime="docker",
        container_name="bim-lw-ifc-growing-01",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: GrowingProcess(),
        control_runner=lambda command: None,
        monotonic=lambda: 0.0,
        sleeper=lambda _seconds: None,
        process_group_killer=lambda pid, signal_number: None,
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_OUTPUT_LIMIT_EXCEEDED"
    assert not staging.exists()


def test_watchdog_fail_closes_and_kills_on_output_symlink_race(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    outside = tmp_path.parent / "outside-sensitive"
    outside.mkdir(exist_ok=True)
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image=(
            "registry.invalid/zhuoyu-ifc-worker@sha256:" + ("b" * 64)
        ),
        worker_build_id="git-" + ("a" * 40),
    )
    staging = tmp_path / ".artifact-set.unsafe"
    killed: list[int] = []

    class SymlinkProcess:
        pid = 4323
        returncode = None

        def poll(self):
            if not staging.exists():
                staging.symlink_to(outside, target_is_directory=True)
            return None

        def wait(self, timeout=None):
            return -9

    result = run_container_attempt(
        spec,
        SandboxLimits(),
        runtime="docker",
        container_name="bim-lw-ifc-unsafe-01",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: SymlinkProcess(),
        control_runner=lambda command: None,
        monotonic=lambda: 0.0,
        sleeper=lambda _seconds: None,
        process_group_killer=lambda pid, signal_number: killed.append(pid),
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_OUTPUT_PATH_UNSAFE"
    assert killed == [4323]
    assert not staging.exists()
    assert outside.exists()


def test_success_requires_one_real_published_manifest(tmp_path: Path) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )

    class CompletedProcess:
        pid = 4324
        returncode = 0

        def poll(self):
            return 0

    missing = run_container_attempt(
        spec,
        SandboxLimits(),
        container_name="bim-lw-ifc-missing-output",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: CompletedProcess(),
    )
    assert missing.status == "FAILED"
    assert missing.error_code == "WORKER_OUTPUT_MISSING"

    class PublishedProcess:
        pid = 4325
        returncode = 0

        def poll(self):
            output = tmp_path / "artifact-set"
            _publish_valid_artifact_set(output, spec.worker_build_id)
            return 0

    succeeded = run_container_attempt(
        spec,
        SandboxLimits(),
        container_name="bim-lw-ifc-complete-output",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: PublishedProcess(),
    )
    assert succeeded.status == "SUCCEEDED"


def test_success_rejects_a_manifest_from_another_worker_build(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )

    class MismatchedProcess:
        pid = 4326
        returncode = 0

        def poll(self):
            output = tmp_path / "artifact-set"
            _publish_valid_artifact_set(
                output,
                "git-" + ("c" * 40),
            )
            return 0

    result = run_container_attempt(
        spec,
        SandboxLimits(),
        container_name="bim-lw-ifc-wrong-manifest",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: MismatchedProcess(),
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_MANIFEST_IDENTITY_MISMATCH"
    assert not (tmp_path / "artifact-set").exists()


def test_success_rejects_an_artifact_that_does_not_match_the_manifest(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    spec = ContainerAttemptSpec(
        attempt_root=tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_image="sha256:" + ("b" * 64),
        worker_build_id="git-" + ("a" * 40),
    )

    class CorruptedArtifactProcess:
        pid = 4328
        returncode = 0

        def poll(self):
            output = tmp_path / "artifact-set"
            _publish_valid_artifact_set(output, spec.worker_build_id)
            (output / "quick-3d.glb").write_bytes(b"changed-after-manifest")
            return 0

    result = run_container_attempt(
        spec,
        SandboxLimits(),
        container_name="bim-lw-ifc-corrupt-artifact",
        host_system="Darwin",
        popen_factory=lambda command, **kwargs: CorruptedArtifactProcess(),
    )

    assert result.status == "FAILED"
    assert result.error_code == "WORKER_ARTIFACT_SET_INVALID"
    assert not (tmp_path / "artifact-set").exists()
