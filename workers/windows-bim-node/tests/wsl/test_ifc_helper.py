from __future__ import annotations

import io
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, call, patch


WSL_SOURCE = Path(__file__).resolve().parents[2] / "wsl"
sys.path.insert(0, str(WSL_SOURCE))

from ifc_helper import (  # noqa: E402
    CommandResult,
    HelperError,
    IfcHelper as ProductionIfcHelper,
    parse_request,
    run_binary_once,
    run_once,
)

DOCKER_INFO_COMMAND = [
    "/usr/bin/docker",
    "info",
    "--format",
    "[{{json .SecurityOptions}},{{json .ID}},{{json .ServerVersion}}]",
]
TEST_ENGINE_ID = "YAAJ:AAAA:BBBB:CCCC"
TEST_SERVER_VERSION = "29.7.2"


def docker_runtime_proof(
    security_options: list[str] | None = None,
    engine_id: str = TEST_ENGINE_ID,
    server_version: str = TEST_SERVER_VERSION,
) -> CommandResult:
    options = security_options or [
        "name=seccomp,profile=builtin",
        "name=rootless",
        "name=cgroupns",
    ]
    return CommandResult(
        0,
        json.dumps([options, engine_id, server_version]) + "\n",
        "",
    )


class IfcHelper(ProductionIfcHelper):
    """Test helper with an explicit, proved rootless Docker fixture."""

    def __init__(self, *args: object, **kwargs: object) -> None:
        configured_runner = kwargs.get("command_runner")
        if callable(configured_runner):
            def proved_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                if arguments == DOCKER_INFO_COMMAND:
                    return docker_runtime_proof()
                return configured_runner(arguments, timeout_seconds)

            kwargs["command_runner"] = proved_runner
        super().__init__(*args, **kwargs)

    def _stage_inputs_and_create_conversion_container(
        self,
        workspace: Path,
        marker: dict[str, object],
        bindings: object,
    ) -> dict[str, object]:
        del workspace, bindings
        create_arguments = self._container_create_arguments(marker)
        created = self.command_runner(create_arguments, 60)
        if created.returncode != 0:
            self._remove_pending_run_container(marker)
            created = self._execute(create_arguments, 60)
        container_id = created.stdout.strip()
        if not __import__("ifc_helper").DIGEST.fullmatch(container_id):
            raise HelperError(
                "container create returned an invalid immutable identity"
            )
        inspected = self._inspect_named_container(marker)
        if inspected is None or inspected.get("Id") != container_id:
            raise HelperError(
                "created container immutable identity could not be verified"
            )
        observed = self._require_observed_container_security_spec(
            marker,
            inspected,
        )
        if observed != marker["containerSpecDigest"]:
            raise HelperError(
                "created container does not match the verified source and config"
            )
        marker["containerIdDigest"] = hashlib.sha256(
            container_id.encode("ascii")
        ).hexdigest()
        marker["inputArchiveProof"] = {
            "members": {
                "model.ifc": {
                    "sizeBytes": 1,
                    "contentSha256": HEX_A,
                }
            },
            "archiveContentDigest": HEX_B,
        }
        marker["inputArchiveProofDigest"] = __import__(
            "ifc_helper"
        )._json_digest(marker["inputArchiveProof"])
        return inspected

    def _verify_conversion_input_archive(
        self,
        marker: dict[str, object],
        container_id: str,
    ) -> None:
        del marker, container_id

    def _remove_staging_container(self, marker: dict[str, object]) -> None:
        del marker

    def _remove_attempt_volume(
        self,
        marker: dict[str, object],
        role: str,
    ) -> None:
        del marker, role

    def _complete_successful_output_import(
        self,
        workspace: Path,
        marker: dict[str, object],
        container_id: str,
    ) -> dict[str, object]:
        del container_id
        marker["state"] = "SUCCEEDED"
        marker["exitCode"] = 0
        __import__("ifc_helper")._write_json_atomic(
            workspace / ".attempt-marker.json",
            marker,
        )
        return self._container_run_response(marker, "SUCCEEDED")


def archive_bytes(
    entries: list[tuple[tarfile.TarInfo, bytes]],
) -> bytes:
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode="w:") as archive:
        for member, content in entries:
            archive.addfile(member, io.BytesIO(content) if member.isreg() else None)
    return output.getvalue()


HEX_A = "a" * 64
HEX_B = "b" * 64
HEX_C = "c" * 64
ATTEMPT = "bimattempt_" + HEX_A
NODE = "bimnode_" + HEX_A
JOB = "bimjob_" + HEX_B
MODEL = "bimmodel_" + HEX_C
REQUEST = "bimrequest_" + HEX_B
IMAGE = "sha256:" + HEX_C
REMOTE_WORKER_BUILD = "sha256:" + HEX_A
IMAGE_REF = "registry.internal/zhuoyu/bim-fragments@" + IMAGE
CONTAINER_ID = "d" * 64
CONFIG_JSON = (
    "{\n"
    '  "fragments": {\n'
    '    "compressed": true,\n'
    '    "coordinateToOrigin": true,\n'
    '    "includeRelationNames": true,\n'
    '    "includeUniqueAttributes": true,\n'
    '    "packageVersion": "3.4.7",\n'
    '    "webIfcVersion": "0.0.77"\n'
    "  },\n"
    '  "ifcAnalysis": {\n'
    '    "converter": {\n'
    f'      "imageDigest": "{IMAGE}",\n'
    '      "name": "IFCOPENSHELL",\n'
    '      "version": "0.8.3",\n'
    f'      "workerBuildId": "git-{"e" * 40}"\n'
    "    },\n"
    '    "manifestSchemaVersion": "bim-lw-ifc-analysis/1",\n'
    '    "profile": "IFC_OPEN_SHELL_ANALYSIS_V1"\n'
    "  },\n"
    '  "preview": {\n'
    '    "height": 900,\n'
    '    "renderer": "SOFTWARE_SURFACE_V1",\n'
    '    "width": 1600\n'
    "  },\n"
    '  "thumbnail": {\n'
    '    "height": 512,\n'
    '    "renderer": "SOFTWARE_SURFACE_V1",\n'
    '    "width": 512\n'
    "  }\n"
    "}\n"
)
CONFIG_DIGEST = hashlib.sha256(CONFIG_JSON.encode("utf-8")).hexdigest()


def request(verb: str, payload: dict[str, object]) -> dict[str, object]:
    return {
        "protocolVersion": "bim-wsl-ifc-helper/3",
        "requestId": REQUEST,
        "verb": verb,
        "payload": payload,
    }


def configured(payload: dict[str, object]) -> dict[str, object]:
    configured_payload = {
        **payload,
        "expectedConfigDigest": CONFIG_DIGEST,
        "canonicalConfigJson": CONFIG_JSON,
    }
    if payload.get("providerId") == "THAT_OPEN_FRAGMENTS":
        configured_payload["workerBuildId"] = REMOTE_WORKER_BUILD
    return configured_payload


def with_container_proof(
    payload: dict[str, object],
    proof: dict[str, object] | None = None,
) -> dict[str, object]:
    return {
        **payload,
        "expectedContainerSpecDigest": (
            proof["containerSpecDigest"] if proof is not None else None
        ),
        "expectedContainerIdDigest": (
            proof["containerIdDigest"] if proof is not None else None
        ),
    }


def container_inspect_from_create(
    create: list[str],
    *,
    container_id: str,
    container_name: str,
    state: str,
) -> dict[str, object]:
    def option(name: str) -> str:
        return create[create.index(name) + 1]

    labels: dict[str, str] = {}
    mounts: list[dict[str, object]] = []
    for index, value in enumerate(create):
        if value == "--label":
            key, label_value = create[index + 1].split("=", 1)
            labels[key] = label_value
        if value == "--mount":
            tokens = create[index + 1].split(",")
            fields: dict[str, str] = {}
            readonly = False
            for token in tokens:
                if token == "readonly":
                    readonly = True
                else:
                    key, field_value = token.split("=", 1)
                    fields[key] = field_value
            mounts.append(
                {
                    "Type": fields["type"],
                    "Source": fields["src"],
                    "Name": fields["src"] if fields["type"] == "volume" else None,
                    "Driver": "local" if fields["type"] == "volume" else None,
                    "Destination": fields["dst"],
                    "RW": not readonly,
                    "Propagation": "" if fields["type"] == "volume" else "rprivate",
                }
            )
    entrypoint_index = create.index("--entrypoint")
    image_index = entrypoint_index + 2
    tmpfs = option("--tmpfs")
    tmpfs_destination, tmpfs_options = tmpfs.split(":", 1)
    return {
        "Id": container_id,
        "Name": "/" + container_name,
        "Config": {
            "Image": create[image_index],
            "Labels": labels,
            "User": option("--user"),
            "Entrypoint": [option("--entrypoint")],
            "Cmd": create[image_index + 1 :],
        },
        "HostConfig": {
            "NetworkMode": option("--network"),
            "IpcMode": option("--ipc"),
            "ReadonlyRootfs": "--read-only" in create,
            "CapDrop": [option("--cap-drop")],
            "SecurityOpt": [option("--security-opt")],
            "PidsLimit": int(option("--pids-limit")),
            "Memory": 8 * 1024 * 1024 * 1024,
            "MemorySwap": 8 * 1024 * 1024 * 1024,
            "NanoCpus": int(float(option("--cpus")) * 1_000_000_000),
            "Tmpfs": {tmpfs_destination: tmpfs_options},
        },
        "Mounts": mounts,
        "State": {"Status": state, "ExitCode": 0},
    }


def attach_test_container_proof(
    helper: IfcHelper,
    root: Path,
    marker: dict[str, object],
    *,
    container_id: str = CONTAINER_ID,
) -> list[str]:
    effective_uid, effective_gid = helper.effective_ids()
    marker["fdKeeperPid"] = 111
    marker["fdKeeperSourceFd"] = 7
    marker["fdKeeperConfigFd"] = 8
    marker["fdKeeperModelIdFd"] = 9
    marker["fdKeeperOutputFd"] = 10
    spec = helper._container_security_spec(
        effective_uid,
        effective_gid,
        Path("/proc/111/fd/7"),
        Path("/proc/111/fd/8"),
        Path("/proc/111/fd/9"),
        Path("/proc/111/fd/10"),
    )
    marker["containerSpec"] = spec
    marker["containerSpecDigest"] = __import__("ifc_helper")._json_digest(spec)
    marker["containerIdDigest"] = hashlib.sha256(
        container_id.encode("utf-8")
    ).hexdigest()
    return helper._container_create_arguments(marker)


def import_payload(
    prepared: dict[str, object],
    source: bytes,
) -> dict[str, object]:
    return {
        "attemptHandle": ATTEMPT,
        "leaseEpoch": 7,
        "fencingTokenDigest": HEX_B,
        "markerDigest": prepared["markerDigest"],
        "sourceSha256": hashlib.sha256(source).hexdigest(),
        "sourceSizeBytes": len(source),
    }


def deletion_payload(
    bound: dict[str, object],
    tombstone_digest: str,
) -> dict[str, object]:
    return {
        **bound,
        "nodeId": NODE,
        "jobHandle": JOB,
        "deletionTombstoneDigest": tombstone_digest,
    }


def _digest(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


class StrictRequestTests(unittest.TestCase):
    def test_rejects_the_unreleased_v2_bind_mount_protocol(self) -> None:
        legacy = request("status", {})
        legacy["protocolVersion"] = "bim-wsl-ifc-helper/2"

        with self.assertRaisesRegex(HelperError, "protocolVersion is not supported"):
            parse_request(json.dumps(legacy))

    def test_rejects_the_unreleased_v1_protocol(self) -> None:
        legacy = request("status", {})
        legacy["protocolVersion"] = "bim-wsl-ifc-helper/1"

        with self.assertRaisesRegex(HelperError, "protocolVersion is not supported"):
            parse_request(json.dumps(legacy))

    def test_rejects_unknown_top_level_field(self) -> None:
        raw = json.dumps({**request("status", {}), "command": "id"})

        with self.assertRaisesRegex(HelperError, "unknown field"):
            parse_request(raw)

    def test_cli_emits_one_safe_json_error_for_rejected_request(self) -> None:
        output = io.StringIO()

        exit_code = run_once(
            io.StringIO('{"verb":"exec"}'),
            output,
            environ={},
        )

        self.assertEqual(2, exit_code)
        lines = output.getvalue().splitlines()
        self.assertEqual(1, len(lines))
        response = json.loads(lines[0])
        self.assertFalse(response["ok"])
        self.assertEqual("REQUEST_REJECTED", response["error"]["code"])

    def test_binary_entrypoint_preserves_the_normal_json_verbs(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            payload = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": HEX_C,
                "sourceSizeBytes": 1024,
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }
            stdin = io.BytesIO(
                json.dumps(request("prepare", payload)).encode("utf-8")
            )
            stdout = io.BytesIO()

            exit_code = run_binary_once(
                stdin,
                stdout,
                environ={
                    "ZHUOYU_BIM_WSL_ROOT": str(root),
                    "ZHUOYU_BIM_IFC_IMAGE": IMAGE_REF,
                },
                helper_factory=lambda configured_root, image: IfcHelper(
                    root=configured_root,
                    image_ref=image,
                    filesystem_type=lambda _: "ext4",
                ),
            )

            self.assertEqual(0, exit_code)
            response = json.loads(stdout.getvalue())
            self.assertTrue(response["ok"])
            self.assertEqual("PREPARED", response["result"]["state"])

    def test_rejects_duplicate_json_keys(self) -> None:
        raw = (
            '{"protocolVersion":"bim-wsl-ifc-helper/3",'
            f'"requestId":"{REQUEST}","verb":"status","verb":"run",'
            '"payload":{}}'
        )

        with self.assertRaisesRegex(HelperError, "duplicate JSON field"):
            parse_request(raw)

    def test_rejects_unlisted_verbs(self) -> None:
        raw = json.dumps(request("exec", {"command": "id"}))

        with self.assertRaisesRegex(HelperError, "verb is not supported"):
            parse_request(raw)


class CommandOutputBoundsTests(unittest.TestCase):
    def test_docker_metadata_output_larger_than_4096_is_not_truncated(self) -> None:
        metadata = json.dumps(
            [{"Id": CONTAINER_ID, "Padding": "x" * 8192}],
            separators=(",", ":"),
        )

        result = __import__("ifc_helper")._run_command(
            [
                sys.executable,
                "-c",
                "import sys;sys.stdout.write(" + repr(metadata) + ")",
            ],
            10,
        )

        self.assertGreater(len(result.stdout), 4096)
        self.assertEqual(CONTAINER_ID, json.loads(result.stdout)[0]["Id"])

    def test_command_output_over_the_fixed_cap_fails_without_returning_a_prefix(
        self,
    ) -> None:
        maximum = __import__("ifc_helper").COMMAND_STDOUT_MAX_BYTES

        with self.assertRaisesRegex(HelperError, "output exceeded its limit"):
            __import__("ifc_helper")._run_command(
                [
                    sys.executable,
                    "-c",
                    f"import sys;sys.stdout.write('x'*{maximum + 1})",
                ],
                10,
            )

    def test_archive_command_stderr_over_the_fixed_cap_is_killed_and_rejected(
        self,
    ) -> None:
        module = __import__("ifc_helper")
        maximum = module.COMMAND_STDERR_MAX_BYTES

        with self.assertRaisesRegex(HelperError, "output exceeded its limit"):
            module.IfcHelper._run_archive_process(
                [
                    sys.executable,
                    "-c",
                    (
                        "import sys;"
                        "sys.stdin.buffer.read();"
                        f"sys.stderr.buffer.write(b'x'*{maximum + 1})"
                    ),
                ],
                writer=lambda stream: stream.write(b"archive"),
                reader=None,
                timeout_seconds=10,
            )

    def test_archive_command_uses_the_same_fixed_safe_environment(self) -> None:
        module = __import__("ifc_helper")

        def write_archive(stream: io.BufferedWriter) -> None:
            stream.write(b"archive")

        with patch.dict(
            os.environ,
            {
                "DOCKER_HOST": "tcp://attacker.invalid:2375",
                "DOCKER_CONTEXT": "attacker",
            },
            clear=False,
        ):
            result = module.IfcHelper._run_archive_process(
                [
                    sys.executable,
                    "-c",
                    (
                        "import os,sys;"
                        "sys.stdin.buffer.read();"
                        "raise SystemExit(1 if "
                        "('DOCKER_HOST' in os.environ or "
                        "'DOCKER_CONTEXT' in os.environ) else 0)"
                    ),
                ],
                writer=write_archive,
                reader=None,
                timeout_seconds=10,
            )

        self.assertIsNone(result)


class PrepareTests(unittest.TestCase):
    def test_binds_one_opaque_model_identity_into_the_attempt_marker(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            result = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "modelHandle": MODEL,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "imageDigest": HEX_C,
                },
            )

            marker = json.loads(
                (root / "active" / ATTEMPT / ".attempt-marker.json").read_text()
            )
            self.assertEqual("PREPARED", result["state"])
            self.assertEqual(MODEL, marker["modelHandle"])

    def test_persists_deterministic_resource_names_before_any_docker_create(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = ProductionIfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            result = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "modelHandle": MODEL,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "imageDigest": HEX_C,
                },
            )
            marker = json.loads(
                (root / "active" / ATTEMPT / ".attempt-marker.json").read_text()
            )

            suffix = ATTEMPT.removeprefix("bimattempt_")[:32]
            self.assertEqual(
                "zhuoyu-bim-ifc-stage-" + suffix,
                marker["stagingContainerName"],
            )
            self.assertEqual(
                "zhuoyu-bim-ifc-input-" + suffix,
                marker["inputVolumeName"],
            )
            self.assertEqual(
                "zhuoyu-bim-ifc-output-" + suffix,
                marker["outputVolumeName"],
            )
            self.assertEqual(marker["containerName"], result["containerName"])

    def test_rejects_host_mounted_or_unc_style_workspace_roots(self) -> None:
        with self.assertRaisesRegex(HelperError, "WSL ext4"):
            IfcHelper(root=Path("/mnt/c/worker"), image_ref=IMAGE_REF)
        with self.assertRaisesRegex(HelperError, "WSL ext4"):
            IfcHelper(root=Path("/var/lib/\\\\wsl$/worker"), image_ref=IMAGE_REF)

    def test_creates_private_attempt_under_ext4_root_with_bound_marker(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = ProductionIfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            payload = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": HEX_C,
                "sourceSizeBytes": 1024,
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }
            result = helper.handle("prepare", payload)

            workspace = root / "active" / ATTEMPT
            marker = json.loads((workspace / ".attempt-marker.json").read_text())
            self.assertEqual("PREPARED", result["state"])
            self.assertEqual(ATTEMPT, marker["attemptHandle"])
            self.assertEqual(7, marker["leaseEpoch"])
            self.assertEqual(HEX_B, marker["fencingTokenDigest"])
            self.assertEqual(HEX_C, marker["imageDigest"])
            self.assertEqual(result["markerDigest"], marker["markerDigest"])
            self.assertEqual(0o700, workspace.stat().st_mode & 0o777)
            self.assertEqual(result, helper.handle("prepare", payload))

    def test_rejects_symlink_in_workspace_root_chain(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            parent = Path(temporary).resolve()
            actual = parent / "actual"
            actual.mkdir()
            link = parent / "linked"
            link.symlink_to(actual, target_is_directory=True)
            helper = IfcHelper(
                root=link / "worker",
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            with self.assertRaisesRegex(HelperError, "symbolic links"):
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": HEX_C,
                        "sourceSizeBytes": 1024,
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )

    def test_rejects_a_symlinked_control_directory_before_chmod(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            parent = Path(temporary).resolve()
            root = parent / "worker"
            root.mkdir(mode=0o700)
            outside = parent / "outside"
            outside.mkdir(mode=0o755)
            (root / "active").symlink_to(outside, target_is_directory=True)
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            with self.assertRaisesRegex(HelperError, "symbolic links"):
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": HEX_C,
                        "sourceSizeBytes": 1024,
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )

            self.assertEqual(0o755, outside.stat().st_mode & 0o777)


class SourceImportTests(unittest.TestCase):
    def _prepared(
        self,
        temporary: str,
        source: bytes,
    ) -> tuple[Path, IfcHelper, dict[str, object]]:
        root = Path(temporary).resolve() / "worker"
        helper = IfcHelper(
            root=root,
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
        )
        prepared = helper.handle(
            "prepare",
            {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            },
        )
        return root, helper, prepared

    def test_binary_frame_streams_a_large_source_into_private_ext4(self) -> None:
        source = b"ISO-10303-21;" + b"x" * (3 * 1024 * 1024)

        class BoundedReadStream(io.BytesIO):
            max_read = 0

            def read(self, size: int = -1) -> bytes:
                if size < 0 or size > 1024 * 1024:
                    raise AssertionError("source importer attempted an unbounded read")
                self.max_read = max(self.max_read, size)
                return super().read(size)

        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            payload = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": "0" * 64,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
            }
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": payload["sourceSha256"],
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            payload["markerDigest"] = prepared["markerDigest"]
            header = json.dumps(request("import-source", payload)).encode("utf-8")
            stream = BoundedReadStream(header + b"\n" + source)
            output = io.BytesIO()

            exit_code = run_binary_once(
                stream,
                output,
                environ={
                    "ZHUOYU_BIM_WSL_ROOT": str(root),
                    "ZHUOYU_BIM_IFC_IMAGE": IMAGE_REF,
                },
                helper_factory=lambda configured_root, image: IfcHelper(
                    root=configured_root,
                    image_ref=image,
                    filesystem_type=lambda _: "ext4",
                ),
            )

            self.assertEqual(0, exit_code)
            self.assertLessEqual(stream.max_read, 1024 * 1024)
            response = json.loads(output.getvalue())
            self.assertTrue(response["ok"])
            imported = root / "active" / ATTEMPT / "input" / "model.ifc"
            self.assertEqual(hashlib.sha256(source).hexdigest(), _digest(imported))
            self.assertEqual(0o400, imported.stat().st_mode & 0o777)
            self.assertFalse(imported.with_name("model.ifc.part").exists())

    def test_rejects_truncated_and_overlong_sources(self) -> None:
        source = b"ISO-10303-21;payload"
        for supplied in (source[:-1], source + b"x"):
            with self.subTest(size=len(supplied)):
                with tempfile.TemporaryDirectory() as temporary:
                    root, helper, prepared = self._prepared(temporary, source)
                    with self.assertRaisesRegex(HelperError, "source length"):
                        helper.import_source(
                            import_payload(prepared, source),
                            io.BytesIO(supplied),
                        )
                    self.assertFalse(
                        (root / "active" / ATTEMPT / "input" / "model.ifc").exists()
                    )

    def test_rejects_wrong_digest_and_replay(self) -> None:
        source = b"ISO-10303-21;payload"
        with tempfile.TemporaryDirectory() as temporary:
            _root, helper, prepared = self._prepared(temporary, source)
            wrong = {**import_payload(prepared, source), "sourceSha256": HEX_A}
            with self.assertRaisesRegex(HelperError, "marker"):
                helper.import_source(wrong, io.BytesIO(source))

            helper.import_source(import_payload(prepared, source), io.BytesIO(source))
            with self.assertRaisesRegex(HelperError, "already imported"):
                helper.import_source(
                    import_payload(prepared, source),
                    io.BytesIO(source),
                )

    def test_rejects_a_source_path_escape(self) -> None:
        source = b"ISO-10303-21;payload"
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, prepared = self._prepared(temporary, source)
            outside = root.parent / "outside.ifc"
            outside.write_bytes(b"do-not-touch")
            target = root / "active" / ATTEMPT / "input" / "model.ifc"
            target.symlink_to(outside)

            with self.assertRaisesRegex(HelperError, "links|already imported"):
                helper.import_source(
                    import_payload(prepared, source),
                    io.BytesIO(source),
                )
            self.assertEqual(b"do-not-touch", outside.read_bytes())

    def test_run_rejects_an_exact_source_with_an_extra_hardlink(self) -> None:
        source = b"ISO-10303-21;payload"
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, prepared = self._prepared(temporary, source)
            helper.import_source(import_payload(prepared, source), io.BytesIO(source))
            model = root / "active" / ATTEMPT / "input" / "model.ifc"
            hardlink = root / "active" / ATTEMPT / "input" / "copy.ifc"
            os.link(model, hardlink)

            with self.assertRaisesRegex(HelperError, "private regular file"):
                helper.handle(
                    "run",
                    configured(
                        {
                            "attemptHandle": ATTEMPT,
                            "leaseEpoch": 7,
                            "fencingTokenDigest": HEX_B,
                            "markerDigest": prepared["markerDigest"],
                        }
                    ),
                )


class FdKeeperPtraceTests(unittest.TestCase):
    def test_fd_keeper_allows_same_uid_reader_through_linux_ptrace_gate(self) -> None:
        module = __import__("ifc_helper")
        with (
            patch.object(module.sys, "platform", "linux"),
            patch("ifc_helper._prctl", side_effect=(1, 0)) as prctl,
        ):
            module._allow_same_uid_proc_fd_readers()

        self.assertEqual(
            [
                call(3, 0),
                call(0x59616D61, -1),
            ],
            prctl.call_args_list,
        )

    def test_fd_keeper_fails_closed_when_ptrace_policy_cannot_be_proved(self) -> None:
        module = __import__("ifc_helper")
        for proof in (
            [0],
            [1, 1],
            OSError("prctl unavailable"),
        ):
            with self.subTest(proof=proof):
                with (
                    patch.object(module.sys, "platform", "linux"),
                    patch(
                        "ifc_helper._prctl",
                        side_effect=proof if isinstance(proof, OSError) else proof,
                    ),
                ):
                    with self.assertRaisesRegex(HelperError, "fd keeper"):
                        module._allow_same_uid_proc_fd_readers()


@unittest.skipUnless(Path("/proc/self/fd").exists(), "requires Linux procfs")
class FdKeeperProcessTests(unittest.TestCase):
    def test_real_keeper_holds_and_proves_all_bind_descriptors_until_sentinel_exit(
        self,
    ) -> None:
        module = __import__("ifc_helper")
        with tempfile.TemporaryDirectory() as temporary:
            workspace = Path(temporary).resolve() / "attempt"
            workspace.mkdir(mode=0o700)
            source = workspace / "model.ifc"
            config = workspace / "conversion-config.json"
            model_id = workspace / "model-id"
            output = workspace / "output"
            source.write_bytes(b"ISO-10303-21;")
            config.write_bytes(CONFIG_JSON.encode("utf-8"))
            model_id.write_text(MODEL + "\n", encoding="ascii")
            source.chmod(0o400)
            config.chmod(0o400)
            model_id.chmod(0o400)
            output.mkdir(mode=0o700)
            source_fd = os.open(source, os.O_RDONLY)
            config_fd = os.open(config, os.O_RDONLY)
            model_id_fd = os.open(model_id, os.O_RDONLY)
            output_fd = os.open(output, os.O_RDONLY | os.O_DIRECTORY)
            marker: dict[str, object] = {
                "sourceSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
                "configDigest": CONFIG_DIGEST,
                "modelHandle": MODEL,
            }
            try:
                marker.update(
                    module._start_fd_keeper(
                        workspace,
                        source_fd,
                        config_fd,
                        model_id_fd,
                        output_fd,
                    )
                )
                paths = module._fd_keeper_paths(
                    workspace,
                    marker,
                    os.geteuid(),
                )
                self.assertEqual(source.read_bytes(), paths[0].read_bytes())
                self.assertEqual(config.read_bytes(), paths[1].read_bytes())
                self.assertEqual(model_id.read_bytes(), paths[2].read_bytes())
                self.assertEqual(output.stat().st_ino, paths[3].stat().st_ino)
                sibling_reader = subprocess.run(
                    [
                        sys.executable,
                        "-c",
                        (
                            "from pathlib import Path; import sys; "
                            "Path(sys.argv[1]).read_bytes()"
                        ),
                        str(paths[0]),
                    ],
                    check=False,
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    timeout=5,
                )
                self.assertEqual(
                    0,
                    sibling_reader.returncode,
                    sibling_reader.stderr.decode("utf-8", errors="replace"),
                )

                source.chmod(0o600)
                source.write_bytes(b"ISO-10303-22;")
                source.chmod(0o400)
                with self.assertRaisesRegex(HelperError, "content does not match"):
                    module._fd_keeper_paths(workspace, marker, os.geteuid())
                source.chmod(0o600)
                source.write_bytes(b"ISO-10303-21;")
                source.chmod(0o400)

                model_id.chmod(0o600)
                model_id.write_text(
                    "bimmodel_" + HEX_A + "\n",
                    encoding="ascii",
                )
                model_id.chmod(0o400)
                with self.assertRaisesRegex(HelperError, "content does not match"):
                    module._fd_keeper_paths(workspace, marker, os.geteuid())
                model_id.chmod(0o600)
                model_id.write_text(MODEL + "\n", encoding="ascii")
                model_id.chmod(0o400)

                forged = {
                    **marker,
                    "fdKeeperStartTime": int(marker["fdKeeperStartTime"]) + 1,
                }
                with self.assertRaisesRegex(HelperError, "process identity"):
                    module._fd_keeper_paths(workspace, forged, os.geteuid())

                sentinel = workspace / str(marker["fdKeeperSentinelName"])
                module._release_fd_keeper(
                    workspace,
                    marker,
                    os.geteuid(),
                )
                self.assertFalse(sentinel.exists())
            finally:
                os.close(output_fd)
                os.close(model_id_fd)
                os.close(config_fd)
                os.close(source_fd)
                if marker.get("fdKeeperPid") is not None:
                    try:
                        module._release_fd_keeper(
                            workspace,
                            marker,
                            os.geteuid(),
                            allow_missing=True,
                        )
                    except HelperError:
                        pass


class RunTests(unittest.TestCase):
    def setUp(self) -> None:
        def start_keeper(
            _workspace: Path,
            source_descriptor: int,
            config_descriptor: int,
            model_id_descriptor: int,
            output_descriptor: int,
        ) -> dict[str, object]:
            return {
                "fdKeeperPid": os.getpid(),
                "fdKeeperSourceFd": source_descriptor,
                "fdKeeperConfigFd": config_descriptor,
                "fdKeeperModelIdFd": model_id_descriptor,
                "fdKeeperOutputFd": output_descriptor,
            }

        def keeper_paths(
            _workspace: Path,
            marker: dict[str, object],
            _effective_uid: int,
        ) -> tuple[Path, Path, Path, Path]:
            return (
                Path(
                    f"/proc/{marker['fdKeeperPid']}/fd/"
                    f"{marker['fdKeeperSourceFd']}"
                ),
                Path(
                    f"/proc/{marker['fdKeeperPid']}/fd/"
                    f"{marker['fdKeeperConfigFd']}"
                ),
                Path(
                    f"/proc/{marker['fdKeeperPid']}/fd/"
                    f"{marker['fdKeeperModelIdFd']}"
                ),
                Path(
                    f"/proc/{marker['fdKeeperPid']}/fd/"
                    f"{marker['fdKeeperOutputFd']}"
                ),
            )

        self.start_keeper = patch(
            "ifc_helper._start_fd_keeper",
            side_effect=start_keeper,
        )
        self.keeper_paths = patch(
            "ifc_helper._fd_keeper_paths",
            side_effect=keeper_paths,
        )
        self.release_keeper = patch("ifc_helper._release_fd_keeper")
        self.start_keeper_mock = self.start_keeper.start()
        self.keeper_paths_mock = self.keeper_paths.start()
        self.release_keeper_mock = self.release_keeper.start()
        self.addCleanup(self.start_keeper.stop)
        self.addCleanup(self.keeper_paths.stop)
        self.addCleanup(self.release_keeper.stop)

    def test_first_run_creates_proof_pending_container_without_starting_it(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            commands: list[list[str]] = []
            create_command: list[str] | None = None
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1] == "start":
                    raise AssertionError("first run must not start the container")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            harness = V3DockerHarness(b"")
            commands = harness.commands
            helper = ArchiveHarnessHelper(
                harness,
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)

            result = helper.handle(
                "run",
                configured(
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }
                ),
            )

            self.assertEqual("CONTAINER_PROOF_PENDING", result["state"])
            self.assertFalse(any(command[1] == "start" for command in commands))
            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual("CONTAINER_PROOF_PENDING", marker["state"])
            self.assertEqual(result["containerSpecDigest"], marker["containerSpecDigest"])
            self.assertEqual(result["containerIdDigest"], marker["containerIdDigest"])

    def test_pending_container_can_be_canceled_with_or_without_returned_proof(
        self,
    ) -> None:
        for include_proof in (False, True):
            with self.subTest(include_proof=include_proof), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve() / "worker"
                commands: list[list[str]] = []
                create_command: list[str] | None = None
                container_present = False
                prepared: dict[str, object] = {}

                def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                    nonlocal create_command, container_present
                    del timeout_seconds
                    commands.append(arguments)
                    if arguments[1] == "create":
                        create_command = list(arguments)
                        container_present = True
                        return CommandResult(0, CONTAINER_ID + "\n", "")
                    if arguments[1] == "inspect":
                        if not container_present:
                            return CommandResult(1, "", "No such object")
                        if create_command is None:
                            raise AssertionError("container create command was not recorded")
                        return CommandResult(
                            0,
                            json.dumps([
                                container_inspect_from_create(
                                    create_command,
                                    container_id=CONTAINER_ID,
                                    container_name=str(prepared["containerName"]),
                                    state="created",
                                )
                            ]),
                            "",
                        )
                    if arguments[1:3] == ["container", "ls"]:
                        return CommandResult(
                            0,
                            (CONTAINER_ID + "\n") if container_present else "",
                            "",
                        )
                    if arguments[1] == "rm":
                        container_present = False
                        return CommandResult(0, "", "")
                    if arguments[1] == "start":
                        raise AssertionError("cancel must not start a pending container")
                    raise AssertionError(arguments)

                helper = IfcHelper(
                    root=root,
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=runner,
                    effective_ids=lambda: (1000, 1000),
                )
                source = b"ISO-10303-21;"
                prepared.update(helper.handle("prepare", {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                }))
                workspace = root / "active" / ATTEMPT
                (workspace / "input" / "model.ifc").write_bytes(source)
                base = {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
                pending = helper.handle("run", configured(base))
                cancel_payload = (
                    with_container_proof(base, pending) if include_proof else base
                )

                self.assertEqual(
                    "CANCELED",
                    helper.handle("cancel", cancel_payload)["state"],
                )
                self.assertFalse(container_present)
                self.assertFalse(any(command[1] == "start" for command in commands))
                self.assertTrue(self.release_keeper_mock.called)
                self.assertEqual(
                    "CANCELED",
                    helper.handle("status", base)["state"],
                )

    def test_no_proof_cancel_quarantine_replay_and_delete_close_cleanly(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_present = False
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_present
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    container_present = True
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    return CommandResult(
                        0,
                        json.dumps([
                            container_inspect_from_create(
                                create_command,
                                container_id=CONTAINER_ID,
                                container_name=str(prepared["containerName"]),
                                state="created",
                            )
                        ]),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    container_present = False
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    raise AssertionError("cleanup must not start a pending container")
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }))
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            base = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            }
            helper.handle("run", configured(base))

            self.assertEqual("CANCELED", helper.handle("cancel", base)["state"])
            cleanup = {**base, "cleanupAuthorizationDigest": HEX_A}
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def lose_response_after_pending(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "QUARANTINE_PENDING"
                ):
                    raise OSError("simulated lost quarantine response")

            with patch(
                "ifc_helper._write_json_atomic",
                lose_response_after_pending,
            ):
                with self.assertRaisesRegex(OSError, "lost quarantine response"):
                    helper.handle("quarantine", cleanup)
            self.assertEqual(
                "QUARANTINE_PENDING",
                json.loads(marker_path.read_text(encoding="utf-8"))["state"],
            )

            first_quarantine = helper.handle("quarantine", cleanup)
            self.assertEqual("QUARANTINED", first_quarantine["state"])

            # Model a lost first response: the caller repeats the same request
            # without ever possessing the container proof returned by run.
            replayed = helper.handle("quarantine", cleanup)
            self.assertEqual(first_quarantine, replayed)

            deleted = helper.handle(
                "delete",
                deletion_payload(cleanup, HEX_B),
            )
            self.assertEqual("DELETED", deleted["state"])
            self.assertFalse((root / "quarantine" / ATTEMPT).exists())

    def test_missing_input_archive_removes_proved_created_container_before_failing(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_present = False
            starts = 0
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_present, starts
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    container_present = True
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    return CommandResult(0, json.dumps([
                        container_inspect_from_create(
                            create_command,
                            container_id=CONTAINER_ID,
                            container_name=str(prepared["containerName"]),
                            state="created",
                        )
                    ]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    container_present = False
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    starts += 1
                    return CommandResult(0, "", "")
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }))
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            base = configured({
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            })
            pending = helper.handle("run", base)
            with patch.object(
                helper,
                "_verify_conversion_input_archive",
                side_effect=HelperError("input archive is unavailable"),
            ):
                with self.assertRaisesRegex(HelperError, "container was removed"):
                    helper.handle("run", with_container_proof(base, pending))

            self.assertFalse(container_present)
            self.assertEqual(0, starts)
            status = helper.handle(
                "status",
                with_container_proof(
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    },
                    pending,
                ),
            )
            self.assertEqual("FAILED", status["state"])

    def test_proved_cancel_contains_pending_attempt_after_wsl_reboot_absence(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_present = True
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_present
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    return CommandResult(0, json.dumps([
                        container_inspect_from_create(
                            create_command,
                            container_id=CONTAINER_ID,
                            container_name=str(prepared["containerName"]),
                            state="created",
                        )
                    ]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }))
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            base = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            }
            pending = helper.handle("run", configured(base))
            container_present = False

            canceled = helper.handle(
                "cancel",
                with_container_proof(base, pending),
            )

            self.assertEqual("CANCELED", canceled["state"])
            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertTrue(marker["containerRemoved"])

    def test_unproved_pending_run_never_removes_or_adopts_running_container(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_state = "created"
            removes = 0
            starts = 0
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_state, removes, starts
                del timeout_seconds
                if arguments[1] == "create":
                    if create_command is not None:
                        return CommandResult(1, "", "name already exists")
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    return CommandResult(0, json.dumps([
                        container_inspect_from_create(
                            create_command,
                            container_id=CONTAINER_ID,
                            container_name=str(prepared["containerName"]),
                            state=container_state,
                        )
                    ]), "")
                if arguments[1] == "rm":
                    removes += 1
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    starts += 1
                    return CommandResult(0, "", "")
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }))
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            base = configured({
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            })
            helper.handle("run", base)
            container_state = "running"

            with self.assertRaisesRegex(HelperError, "remain unstarted"):
                helper.handle("run", base)
            self.assertEqual(0, removes)
            self.assertEqual(0, starts)

    def test_proved_retry_recovers_start_before_marker_commit_without_second_start(
        self,
    ) -> None:
        for recovered_state, expected in (("running", "RUNNING"), ("exited", "SUCCEEDED")):
            with self.subTest(recovered_state=recovered_state), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve() / "worker"
                create_command: list[str] | None = None
                container_state = "created"
                starts = 0
                prepared: dict[str, object] = {}

                def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                    nonlocal create_command, container_state, starts
                    del timeout_seconds
                    if arguments[1] == "create":
                        create_command = list(arguments)
                        return CommandResult(0, CONTAINER_ID + "\n", "")
                    if arguments[1] == "inspect":
                        if create_command is None:
                            raise AssertionError("container create command was not recorded")
                        return CommandResult(0, json.dumps([
                            container_inspect_from_create(
                                create_command,
                                container_id=CONTAINER_ID,
                                container_name=str(prepared["containerName"]),
                                state=container_state,
                            )
                        ]), "")
                    if arguments[1] == "start":
                        starts += 1
                        container_state = recovered_state
                        return CommandResult(0, "", "")
                    raise AssertionError(arguments)

                helper = IfcHelper(
                    root=root,
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=runner,
                    effective_ids=lambda: (1000, 1000),
                )
                source = b"ISO-10303-21;"
                prepared.update(helper.handle("prepare", {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                }))
                workspace = root / "active" / ATTEMPT
                (workspace / "input" / "model.ifc").write_bytes(source)
                base = configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                })
                pending = helper.handle("run", base)
                marker_path = workspace / ".attempt-marker.json"
                real_write = __import__("ifc_helper")._write_json_atomic

                def crash_before_running_commit(path: Path, value: object) -> None:
                    if (
                        path == marker_path
                        and isinstance(value, dict)
                        and value.get("state") == "RUNNING"
                    ):
                        raise OSError("simulated crash before running commit")
                    real_write(path, value)

                proved = with_container_proof(base, pending)
                with patch("ifc_helper._write_json_atomic", crash_before_running_commit):
                    with self.assertRaisesRegex(OSError, "running commit"):
                        helper.handle("run", proved)
                self.assertEqual("CONTAINER_PROOF_PENDING", json.loads(
                    marker_path.read_text(encoding="utf-8")
                )["state"])

                self.assertEqual(expected, helper.handle("run", proved)["state"])
                self.assertEqual(1, starts)

    def test_start_before_marker_commit_requires_proof_to_cancel_running_container(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_state = "created"
            container_present = False
            starts = 0
            stops = 0
            removes = 0
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_state, container_present
                nonlocal starts, stops, removes
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    container_present = True
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    return CommandResult(0, json.dumps([
                        container_inspect_from_create(
                            create_command,
                            container_id=CONTAINER_ID,
                            container_name=str(prepared["containerName"]),
                            state=container_state,
                        )
                    ]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "start":
                    starts += 1
                    container_state = "running"
                    return CommandResult(0, "", "")
                if arguments[1] == "stop":
                    stops += 1
                    container_state = "exited"
                    return CommandResult(0, "", "")
                if arguments[1] == "rm":
                    removes += 1
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            }))
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            }
            run_payload = configured(bound)
            pending = helper.handle("run", run_payload)
            proved_run = with_container_proof(run_payload, pending)
            proved_bound = with_container_proof(bound, pending)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def lose_response_after_start(path: Path, value: object) -> None:
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "RUNNING"
                ):
                    raise OSError("simulated lost start response")
                real_write(path, value)

            with patch("ifc_helper._write_json_atomic", lose_response_after_start):
                with self.assertRaisesRegex(OSError, "lost start response"):
                    helper.handle("run", proved_run)
            self.assertEqual("CONTAINER_PROOF_PENDING", json.loads(
                marker_path.read_text(encoding="utf-8")
            )["state"])

            with self.assertRaisesRegex(HelperError, "remain unstarted"):
                helper.handle("cancel", bound)
            self.assertEqual((0, 0), (stops, removes))

            canceled = helper.handle("cancel", proved_bound)

            self.assertEqual("CANCELED", canceled["state"])
            self.assertEqual((1, 1, 1), (starts, stops, removes))
            self.assertFalse(container_present)
            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            self.assertEqual("CANCELED", marker["state"])
            self.assertTrue(marker["containerRemoved"])

    def test_status_persisted_state_can_be_replayed_only_by_proved_run(
        self,
    ) -> None:
        for observed_state, expected in (
            ("running", "RUNNING"),
            ("exited", "SUCCEEDED"),
        ):
            with self.subTest(observed_state=observed_state), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve() / "worker"
                create_command: list[str] | None = None
                container_state = "created"
                starts = 0
                prepared: dict[str, object] = {}

                def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                    nonlocal create_command, container_state, starts
                    del timeout_seconds
                    if arguments[1] == "create":
                        create_command = list(arguments)
                        return CommandResult(0, CONTAINER_ID + "\n", "")
                    if arguments[1] == "inspect":
                        if create_command is None:
                            raise AssertionError(
                                "container create command was not recorded"
                            )
                        return CommandResult(0, json.dumps([
                            container_inspect_from_create(
                                create_command,
                                container_id=CONTAINER_ID,
                                container_name=str(prepared["containerName"]),
                                state=container_state,
                            )
                        ]), "")
                    if arguments[1] == "start":
                        starts += 1
                        container_state = observed_state
                        return CommandResult(0, "", "")
                    raise AssertionError(arguments)

                helper = IfcHelper(
                    root=root,
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=runner,
                    effective_ids=lambda: (1000, 1000),
                )
                source = b"ISO-10303-21;"
                prepared.update(helper.handle("prepare", {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                }))
                workspace = root / "active" / ATTEMPT
                (workspace / "input" / "model.ifc").write_bytes(source)
                bound = {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
                run_payload = configured(bound)
                pending = helper.handle("run", run_payload)
                proved_run = with_container_proof(run_payload, pending)
                proved_bound = with_container_proof(bound, pending)
                self.assertEqual(
                    "RUNNING",
                    helper.handle("run", proved_run)["state"],
                )

                status = helper.handle("status", proved_bound)
                self.assertEqual(expected, status["state"])
                self.assertEqual(expected, json.loads(
                    (workspace / ".attempt-marker.json").read_text(
                        encoding="utf-8"
                    )
                )["state"])

                with self.assertRaisesRegex(HelperError, "proof|prepared"):
                    helper.handle("run", run_payload)
                replayed = helper.handle("run", proved_run)

                self.assertEqual(expected, replayed["state"])
                self.assertEqual(1, starts)

    def test_proved_pending_cancel_contains_each_post_start_docker_state(
        self,
    ) -> None:
        for initial_state, expected_stops in (
            ("paused", 0),
            ("restarting", 1),
            ("exited", 0),
        ):
            with self.subTest(initial_state=initial_state), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve() / "worker"
                container_state = initial_state
                container_present = True
                stops = 0
                removes = 0
                marker: dict[str, object] = {}
                create_command: list[str] | None = None

                def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                    nonlocal container_state, container_present, stops, removes
                    del timeout_seconds
                    if arguments[1] == "inspect":
                        if not container_present:
                            return CommandResult(1, "", "No such object")
                        if create_command is None:
                            raise AssertionError("container proof was not attached")
                        return CommandResult(0, json.dumps([
                            container_inspect_from_create(
                                create_command,
                                container_id=CONTAINER_ID,
                                container_name=str(marker["containerName"]),
                                state=container_state,
                            )
                        ]), "")
                    if arguments[1:3] == ["container", "ls"]:
                        return CommandResult(
                            0,
                            (CONTAINER_ID + "\n") if container_present else "",
                            "",
                        )
                    if arguments[1] == "stop":
                        if container_state == "paused":
                            return CommandResult(
                                1,
                                "",
                                "cannot stop a paused container",
                            )
                        stops += 1
                        container_state = "exited"
                        return CommandResult(0, "", "")
                    if arguments[1] == "rm":
                        self.assertEqual(
                            ["rm", "--force", "--volumes", CONTAINER_ID],
                            arguments[1:],
                        )
                        removes += 1
                        container_present = False
                        return CommandResult(0, "", "")
                    raise AssertionError(arguments)

                helper = IfcHelper(
                    root=root,
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=runner,
                    effective_ids=lambda: (1000, 1000),
                )
                prepared = helper.handle("prepare", {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                })
                marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
                marker.update(json.loads(marker_path.read_text(encoding="utf-8")))
                marker["state"] = "CONTAINER_PROOF_PENDING"
                create_command = attach_test_container_proof(helper, root, marker)
                marker_path.write_text(json.dumps(marker), encoding="utf-8")
                proved = with_container_proof({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }, marker)

                if initial_state in {"paused", "restarting"}:
                    with self.assertRaisesRegex(HelperError, "remain unstarted"):
                        helper.handle(
                            "cancel",
                            {
                                "attemptHandle": ATTEMPT,
                                "leaseEpoch": 7,
                                "fencingTokenDigest": HEX_B,
                                "markerDigest": prepared["markerDigest"],
                            },
                        )
                    self.assertEqual((0, 0), (stops, removes))

                result = helper.handle("cancel", proved)

                self.assertEqual("CANCELED", result["state"])
                self.assertEqual(expected_stops, stops)
                self.assertEqual(1, removes)
                self.assertFalse(container_present)

    def test_bound_verbs_accept_the_complete_host_proof_shape(self) -> None:
        verbs = (
            "status",
            "cancel",
            "quarantine",
            "export-package",
            "export-member",
        )
        for verb in verbs:
            with self.subTest(verb=verb), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve() / "worker"
                helper = IfcHelper(
                    root=root,
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=Mock(),
                    effective_ids=lambda: (1000, 1000),
                )
                prepared = helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": HEX_C,
                        "sourceSizeBytes": 1024,
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
                bound = with_container_proof(
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }
                )
                if verb == "status":
                    self.assertEqual("PREPARED", helper.handle(verb, bound)["state"])
                elif verb == "cancel":
                    self.assertEqual("CANCELED", helper.handle(verb, bound)["state"])
                elif verb == "quarantine":
                    with self.assertRaisesRegex(HelperError, "terminal attempt"):
                        helper.handle(
                            verb,
                            {**bound, "cleanupAuthorizationDigest": HEX_A},
                        )
                elif verb == "export-package":
                    with self.assertRaisesRegex(HelperError, "successful attempt"):
                        helper.handle(
                            verb,
                            configured(
                                {
                                    **bound,
                                    "providerId": "THAT_OPEN_FRAGMENTS",
                                    "engineVersion": "3.4.7",
                                    "webIfcVersion": "0.0.77",
                                }
                            ),
                        )
                else:
                    with self.assertRaisesRegex(HelperError, "exported package"):
                        helper.export_member(
                            {
                                **bound,
                                "slot": "FRAGMENTS_MODEL",
                                "fileName": "model.frag",
                                "expectedSizeBytes": 1,
                                "expectedSha256": HEX_A,
                            },
                            io.BytesIO(),
                        )

    def test_bound_verbs_reject_an_incomplete_host_proof(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=Mock(),
                effective_ids=lambda: (1000, 1000),
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            partial = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "expectedContainerSpecDigest": HEX_A,
                "expectedContainerIdDigest": None,
            }
            with self.assertRaisesRegex(HelperError, "host proof must be complete"):
                helper.handle("status", partial)

    def test_status_reports_prepared_without_inspecting_a_nonexistent_container(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            runner = Mock()
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )

            status = helper.handle(
                "status",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
            )

            self.assertEqual("PREPARED", status["state"])
            runner.assert_not_called()

    def test_cancel_prepared_attempt_without_creating_a_container(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            runner = Mock()
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            stale_temporary = (
                root / "active" / ATTEMPT / ".attempt-marker.json.tmp"
            )
            stale_temporary.write_text("stale", encoding="utf-8")

            canceled = helper.handle(
                "cancel",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
            )

            self.assertEqual("CANCELED", canceled["state"])
            runner.assert_not_called()

    def test_rejects_a_marker_with_duplicate_json_fields(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = marker_path.read_text(encoding="utf-8")
            marker_path.write_text(
                marker[:-1] + ',"state":"FAILED"}',
                encoding="utf-8",
            )

            with self.assertRaisesRegex(HelperError, "duplicate field"):
                helper.handle(
                    "status",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    },
                )

    def test_runs_digest_pinned_container_with_fixed_locked_down_arguments(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            commands: list[list[str]] = []
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=(
                            "zhuoyu-bim-ifc-"
                            + ATTEMPT.removeprefix("bimattempt_")[:24]
                        ),
                        state="created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1] == "start":
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            source_digest = hashlib.sha256(source).hexdigest()
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": source_digest,
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)

            pending = helper.handle(
                "run",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }),
            )
            self.assertEqual("CONTAINER_PROOF_PENDING", pending["state"])
            result = helper.handle(
                "run",
                with_container_proof(
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }),
                    pending,
                ),
            )

            self.assertEqual("RUNNING", result["state"])
            create = commands[0]
            self.assertEqual(["/usr/bin/docker", "create"], create[:2])
            self.assertIn("--network", create)
            self.assertIn("none", create)
            self.assertIn("--ipc", create)
            self.assertEqual("none", create[create.index("--ipc") + 1])
            self.assertIn("--read-only", create)
            self.assertIn("--cap-drop", create)
            self.assertIn("ALL", create)
            input_volume = (
                "zhuoyu-bim-ifc-input-"
                + ATTEMPT.removeprefix("bimattempt_")[:32]
            )
            output_volume = (
                "zhuoyu-bim-ifc-output-"
                + ATTEMPT.removeprefix("bimattempt_")[:32]
            )
            self.assertIn(
                f"type=volume,src={input_volume},dst=/input,readonly",
                create,
            )
            self.assertIn(
                f"type=volume,src={output_volume},dst=/output",
                create,
            )
            self.assertNotIn("/proc/", " ".join(create))
            model_identity = (
                root / "active" / ATTEMPT / "input" / "model-id"
            )
            self.assertEqual(MODEL + "\n", model_identity.read_text(encoding="ascii"))
            self.assertEqual(0o400, model_identity.stat().st_mode & 0o777)
            self.assertIn("no-new-privileges", create)
            self.assertIn("--pids-limit", create)
            self.assertIn("--memory", create)
            self.assertIn("--cpus", create)
            self.assertIn("--user", create)
            self.assertIn("--entrypoint", create)
            self.assertIn(IMAGE_REF, create)
            self.assertNotIn(CONFIG_DIGEST, " ".join(create))
            self.assertNotIn(CONFIG_JSON, " ".join(create))
            self.assertIn(
                ["/usr/bin/docker", "start", CONTAINER_ID],
                commands,
            )
            workspace = root / "active" / ATTEMPT
            persisted = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual(CONFIG_DIGEST, persisted["configDigest"])
            self.assertNotIn("canonicalConfigJson", persisted)
            self.assertEqual(
                CONFIG_JSON,
                (workspace / "input" / "conversion-config.json").read_text(
                    encoding="utf-8"
                ),
            )
            self.assertEqual(
                0o400,
                (workspace / "input" / "conversion-config.json").stat().st_mode
                & 0o777,
            )

    def test_rootless_docker_uses_namespace_root_and_persists_the_mode(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            engine_id = "YAAJ:AAAA:BBBB:CCCC"
            harness = V3DockerHarness(b"")
            commands = harness.commands
            helper = ArchiveHarnessHelper(
                harness,
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)

            helper.handle(
                "run",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }),
            )

            self.assertEqual(
                [
                    "/usr/bin/docker",
                    "info",
                    "--format",
                    "[{{json .SecurityOptions}},{{json .ID}},{{json .ServerVersion}}]",
                ],
                commands[0],
            )
            create_command = next(
                command
                for command in commands
                if command[1] == "create"
                and "-stage-" not in " ".join(command)
            )
            self.assertEqual(
                "0:0",
                create_command[create_command.index("--user") + 1],
            )
            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual(
                "ROOTLESS_USER_NAMESPACE",
                marker["containerSpec"]["runtimeIsolationMode"],
            )
            self.assertEqual(
                hashlib.sha256(engine_id.encode("ascii")).hexdigest(),
                marker["containerSpec"]["daemonIdentityDigest"],
            )
            self.assertEqual(
                TEST_SERVER_VERSION,
                marker["containerSpec"]["daemonServerVersion"],
            )

    def test_conversion_container_uses_proved_volumes_without_host_bind_paths(
        self,
    ) -> None:
        helper = ProductionIfcHelper(
            root=Path("/private/zhuoyu-bim-worker"),
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=lambda _arguments, _timeout: docker_runtime_proof(),
            effective_ids=lambda: (1000, 1000),
        )
        spec = helper._container_security_spec(
            1000,
            1000,
            Path("/proc/111/fd/7"),
            Path("/proc/111/fd/8"),
            Path("/proc/111/fd/9"),
            Path("/proc/111/fd/10"),
        )
        marker = {
            "attemptHandle": ATTEMPT,
            "leaseEpoch": 7,
            "fencingTokenDigest": HEX_B,
            "markerDigest": HEX_C,
            "containerName": "zhuoyu-bim-ifc-" + HEX_A[:24],
            "inputVolumeName": "zhuoyu-bim-ifc-input-" + HEX_A[:32],
            "outputVolumeName": "zhuoyu-bim-ifc-output-" + HEX_A[:32],
            "containerSpec": spec,
            "containerSpecDigest": __import__("ifc_helper")._json_digest(spec),
        }

        create = helper._container_create_arguments(marker)
        mounts = [
            create[index + 1]
            for index, value in enumerate(create)
            if value == "--mount"
        ]

        self.assertEqual(2, len(mounts))
        self.assertIn(
            "type=volume,src=" + marker["inputVolumeName"]
            + ",dst=/input,readonly",
            mounts,
        )
        self.assertIn(
            "type=volume,src=" + marker["outputVolumeName"]
            + ",dst=/output",
            mounts,
        )
        self.assertNotIn("/proc/", " ".join(create))

    def test_rejects_malformed_docker_security_options(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            helper = ProductionIfcHelper(
                root=Path(temporary).resolve() / "worker",
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=lambda _arguments, _timeout: CommandResult(
                    0,
                    json.dumps(
                        [["name=rootless", "unstructured-option"], TEST_ENGINE_ID]
                    ) + "\n",
                    "",
                ),
                effective_ids=lambda: (1000, 1000),
            )

            with self.assertRaisesRegex(
                HelperError,
                "runtime isolation proof is invalid",
            ):
                helper._container_security_spec(
                    1000,
                    1000,
                    Path("/proc/111/fd/7"),
                    Path("/proc/111/fd/8"),
                    Path("/proc/111/fd/9"),
                    Path("/proc/111/fd/10"),
                )

    def test_rejects_failed_or_empty_docker_runtime_proof(self) -> None:
        for result in (
            CommandResult(1, "", "daemon unavailable"),
            CommandResult(0, "", ""),
        ):
            with self.subTest(returncode=result.returncode, stdout=result.stdout):
                helper = ProductionIfcHelper(
                    root=Path("/private/zhuoyu-bim-worker"),
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=(
                        lambda _arguments, _timeout, value=result: value
                    ),
                    effective_ids=lambda: (1000, 1000),
                )

                with self.assertRaisesRegex(
                    HelperError,
                    "runtime isolation",
                ):
                    helper._container_security_spec(
                        1000,
                        1000,
                        Path("/proc/111/fd/7"),
                        Path("/proc/111/fd/8"),
                        Path("/proc/111/fd/9"),
                        Path("/proc/111/fd/10"),
                    )

    def test_rejects_rootful_docker_runtime(self) -> None:
        helper = ProductionIfcHelper(
            root=Path("/private/zhuoyu-bim-worker"),
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=lambda _arguments, _timeout: docker_runtime_proof([
                    "name=seccomp,profile=builtin",
                    "name=cgroupns",
                ]),
            effective_ids=lambda: (1000, 1001),
        )

        with self.assertRaisesRegex(HelperError, "rootless Docker is required"):
            helper._container_security_spec(
                1000,
                1001,
                Path("/proc/111/fd/7"),
                Path("/proc/111/fd/8"),
                Path("/proc/111/fd/9"),
                Path("/proc/111/fd/10"),
            )

    def test_rejects_userns_remap_and_unknown_runtime_modes(self) -> None:
        for security_options in (
            ["name=seccomp,profile=builtin", "name=userns"],
            ["name=seccomp,profile=builtin", "name=future-isolation"],
        ):
            with self.subTest(security_options=security_options):
                helper = ProductionIfcHelper(
                    root=Path("/private/zhuoyu-bim-worker"),
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=lambda _arguments, _timeout, value=security_options: (
                        docker_runtime_proof(value)
                    ),
                    effective_ids=lambda: (1000, 1000),
                )

                with self.assertRaisesRegex(
                    HelperError,
                    "rootless Docker is required",
                ):
                    helper._container_security_spec(
                        1000,
                        1000,
                        Path("/proc/111/fd/7"),
                        Path("/proc/111/fd/8"),
                        Path("/proc/111/fd/9"),
                        Path("/proc/111/fd/10"),
                    )

    def test_rejects_invalid_docker_engine_identity(self) -> None:
        for engine_id in ("", "engine id with spaces", "engine/id"):
            with self.subTest(engine_id=engine_id):
                helper = ProductionIfcHelper(
                    root=Path("/private/zhuoyu-bim-worker"),
                    image_ref=IMAGE_REF,
                    filesystem_type=lambda _: "ext4",
                    command_runner=lambda _arguments, _timeout, value=engine_id: (
                        docker_runtime_proof(engine_id=value)
                    ),
                    effective_ids=lambda: (1000, 1000),
                )

                with self.assertRaisesRegex(
                    HelperError,
                    "runtime isolation proof is invalid",
                ):
                    helper._container_security_spec(
                        1000,
                        1000,
                        Path("/proc/111/fd/7"),
                        Path("/proc/111/fd/8"),
                        Path("/proc/111/fd/9"),
                        Path("/proc/111/fd/10"),
                    )

    def test_rejects_rootless_to_rootful_runtime_mode_drift(self) -> None:
        runtime_proofs = iter(
            (
                docker_runtime_proof(),
                docker_runtime_proof([
                    "name=seccomp,profile=builtin",
                    "name=cgroupns",
                ]),
            )
        )
        helper = ProductionIfcHelper(
            root=Path("/private/zhuoyu-bim-worker"),
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=lambda _arguments, _timeout: next(runtime_proofs),
            effective_ids=lambda: (1000, 1000),
        )
        spec = helper._container_security_spec(
            1000,
            1000,
            Path("/proc/111/fd/7"),
            Path("/proc/111/fd/8"),
            Path("/proc/111/fd/9"),
            Path("/proc/111/fd/10"),
        )
        marker = {
            "attemptHandle": ATTEMPT,
            "fdKeeperPid": 111,
            "fdKeeperSourceFd": 7,
            "fdKeeperConfigFd": 8,
            "fdKeeperModelIdFd": 9,
            "fdKeeperOutputFd": 10,
            "containerSpec": spec,
            "containerSpecDigest": __import__("ifc_helper")._json_digest(spec),
        }

        with self.assertRaisesRegex(
            HelperError,
            "rootless Docker is required",
        ):
            helper._require_container_security_spec(marker)

    def test_restart_rejects_daemon_identity_drift_before_container_inspect(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"

            def rootless_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                del timeout_seconds
                if arguments == DOCKER_INFO_COMMAND:
                    return docker_runtime_proof()
                raise AssertionError(arguments)

            rootless = ProductionIfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=rootless_runner,
                effective_ids=lambda: (1000, 1000),
            )
            prepared = rootless.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            marker.update(
                {
                    "state": "CONTAINER_PROOF_PENDING",
                    "fdKeeperPid": 111,
                    "fdKeeperSourceFd": 7,
                    "fdKeeperConfigFd": 8,
                    "fdKeeperModelIdFd": 9,
                    "fdKeeperOutputFd": 10,
                }
            )
            spec = rootless._container_security_spec(
                1000,
                1000,
                Path("/proc/111/fd/7"),
                Path("/proc/111/fd/8"),
                Path("/proc/111/fd/9"),
                Path("/proc/111/fd/10"),
            )
            marker["containerSpec"] = spec
            marker["containerSpecDigest"] = __import__(
                "ifc_helper"
            )._json_digest(spec)
            marker["containerIdDigest"] = hashlib.sha256(
                CONTAINER_ID.encode("ascii")
            ).hexdigest()
            __import__("ifc_helper")._write_json_atomic(marker_path, marker)

            commands: list[list[str]] = []

            def changed_daemon_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                del timeout_seconds
                commands.append(arguments)
                if arguments == DOCKER_INFO_COMMAND:
                    return docker_runtime_proof(
                        engine_id="YAAJ:DDDD:EEEE:FFFF"
                    )
                raise AssertionError(
                    f"container operation preceded isolation proof: {arguments}"
                )

            restarted = ProductionIfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=changed_daemon_runner,
                effective_ids=lambda: (1000, 1000),
            )
            proof = {
                "containerSpecDigest": marker["containerSpecDigest"],
                "containerIdDigest": marker["containerIdDigest"],
            }

            with self.assertRaisesRegex(
                HelperError,
                "Docker daemon identity changed",
            ):
                restarted.handle(
                    "status",
                    with_container_proof(
                        {
                            "attemptHandle": ATTEMPT,
                            "leaseEpoch": 7,
                            "fencingTokenDigest": HEX_B,
                            "markerDigest": prepared["markerDigest"],
                        },
                        proof,
                    ),
                )

            self.assertEqual(
                [DOCKER_INFO_COMMAND],
                commands,
            )

    def test_rejects_daemon_identity_drift_immediately_before_start(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = ProductionIfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=lambda _arguments, _timeout: docker_runtime_proof(),
                effective_ids=lambda: (1000, 1000),
            )
            spec = helper._container_security_spec(
                1000,
                1000,
                Path("/proc/111/fd/7"),
                Path("/proc/111/fd/8"),
                Path("/proc/111/fd/9"),
                Path("/proc/111/fd/10"),
            )
            marker = {
                "attemptHandle": ATTEMPT,
                "fdKeeperPid": 111,
                "fdKeeperSourceFd": 7,
                "fdKeeperConfigFd": 8,
                "fdKeeperModelIdFd": 9,
                "fdKeeperOutputFd": 10,
                "containerSpec": spec,
                "containerSpecDigest": __import__("ifc_helper")._json_digest(spec),
                "containerIdDigest": hashlib.sha256(
                    CONTAINER_ID.encode("ascii")
                ).hexdigest(),
            }
            operations: list[list[str]] = []

            def changed_daemon_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                del timeout_seconds
                operations.append(arguments)
                if arguments == DOCKER_INFO_COMMAND:
                    return docker_runtime_proof(
                        engine_id="YAAJ:DDDD:EEEE:FFFF"
                    )
                raise AssertionError(f"unsafe container operation: {arguments}")

            helper.command_runner = changed_daemon_runner
            inspected = {
                "Id": CONTAINER_ID,
                "State": {"Status": "created", "ExitCode": 0},
            }
            with (
                patch.object(
                    helper,
                    "_verify_host_container_proof",
                    return_value=inspected,
                ),
                patch.object(helper, "_verify_conversion_input_archive"),
            ):
                with self.assertRaisesRegex(
                    HelperError,
                    "Docker daemon identity changed",
                ):
                    helper._start_proved_container(
                        root / "active" / ATTEMPT,
                        marker,
                        {},
                    )

            self.assertEqual([DOCKER_INFO_COMMAND], operations)

    def test_daemon_identity_drift_blocks_stop_and_remove_commands(self) -> None:
        helper = ProductionIfcHelper(
            root=Path("/private/zhuoyu-bim-worker"),
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=lambda _arguments, _timeout: docker_runtime_proof(),
            effective_ids=lambda: (1000, 1000),
        )
        spec = helper._container_security_spec(
            1000,
            1000,
            Path("/proc/111/fd/7"),
            Path("/proc/111/fd/8"),
            Path("/proc/111/fd/9"),
            Path("/proc/111/fd/10"),
        )
        marker = {
            "attemptHandle": ATTEMPT,
            "fdKeeperPid": 111,
            "fdKeeperSourceFd": 7,
            "fdKeeperConfigFd": 8,
            "fdKeeperModelIdFd": 9,
            "fdKeeperOutputFd": 10,
            "containerSpec": spec,
            "containerSpecDigest": __import__("ifc_helper")._json_digest(spec),
        }
        operations: list[list[str]] = []

        def changed_daemon_runner(
            arguments: list[str],
            timeout_seconds: int,
        ) -> CommandResult:
            del timeout_seconds
            operations.append(arguments)
            if arguments == DOCKER_INFO_COMMAND:
                return docker_runtime_proof(engine_id="YAAJ:DDDD:EEEE:FFFF")
            raise AssertionError(f"unsafe container operation: {arguments}")

        helper.command_runner = changed_daemon_runner
        for operation in (
            ["/usr/bin/docker", "stop", "--time", "10", CONTAINER_ID],
            ["/usr/bin/docker", "rm", "--force", "--volumes", CONTAINER_ID],
        ):
            with self.subTest(operation=operation[1]):
                with self.assertRaisesRegex(
                    HelperError,
                    "Docker daemon identity changed",
                ):
                    helper._execute_proved_container_command(
                        marker,
                        operation,
                        30,
                    )

        self.assertEqual([DOCKER_INFO_COMMAND, DOCKER_INFO_COMMAND], operations)

    def test_persists_container_identity_before_starting_it(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            marker_seen_at_start: dict[str, object] = {}
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=(
                            "zhuoyu-bim-ifc-"
                            + ATTEMPT.removeprefix("bimattempt_")[:24]
                        ),
                        state="created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1] == "start":
                    marker_path = (
                        root / "active" / ATTEMPT / ".attempt-marker.json"
                    )
                    marker_seen_at_start.update(
                        json.loads(marker_path.read_text(encoding="utf-8"))
                    )
                    return CommandResult(0, "", "")
                raise AssertionError(arguments)

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)

            pending = helper.handle(
                "run",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }),
            )
            result = helper.handle(
                "run",
                with_container_proof(
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }),
                    pending,
                ),
            )

            self.assertEqual(
                hashlib.sha256(CONTAINER_ID.encode("utf-8")).hexdigest(),
                marker_seen_at_start["containerIdDigest"],
            )
            self.assertEqual(
                marker_seen_at_start["containerSpecDigest"],
                result["containerSpecDigest"],
            )
            self.assertEqual(
                marker_seen_at_start["containerIdDigest"],
                result["containerIdDigest"],
            )

    def test_run_rejects_tampered_host_config_with_persisted_container_id(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            start_calls = 0
            tamper_recovery = False
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, start_calls, tamper_recovery
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    if tamper_recovery:
                        inspected["HostConfig"]["NetworkMode"] = "bridge"  # type: ignore[index]
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1] == "start":
                    start_calls += 1
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_container_digest(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("containerIdDigest") is not None
                ):
                    raise OSError("simulated crash after container digest commit")

            bound = configured(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
            )
            with patch("ifc_helper._write_json_atomic", crash_after_container_digest):
                with self.assertRaisesRegex(OSError, "container digest commit"):
                    helper.handle("run", bound)

            persisted = json.loads(marker_path.read_text(encoding="utf-8"))
            self.assertEqual("CONTAINER_PROOF_PENDING", persisted["state"])
            self.assertIn("containerIdDigest", persisted)
            tamper_recovery = True

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            with self.assertRaisesRegex(HelperError, "security specification"):
                restarted.handle("run", bound)
            self.assertEqual(0, start_calls)

    def test_run_rejects_marker_replacement_that_recomputes_id_and_spec_digests(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_command: list[str] | None = None
            container_id = CONTAINER_ID
            container_present = False
            create_calls = 0
            forge_recovery = False
            removed_ids: list[str] = []
            started_ids: list[str] = []
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_id, container_present, create_calls
                nonlocal forge_recovery
                del timeout_seconds
                if arguments[1] == "create":
                    if container_present:
                        return CommandResult(1, "", "name already exists")
                    create_calls += 1
                    create_command = list(arguments)
                    container_id = CONTAINER_ID if create_calls == 1 else "f" * 64
                    container_present = True
                    return CommandResult(0, container_id + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    marker = json.loads(marker_path.read_text(encoding="utf-8"))
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=container_id,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    if forge_recovery and create_calls == 1:
                        inspected["Config"]["Labels"][  # type: ignore[index]
                            "com.zhuoyu.bim.container-spec-digest"
                        ] = marker["containerSpecDigest"]
                        for mount in inspected["Mounts"]:  # type: ignore[union-attr]
                            if mount["Destination"] == "/input":
                                mount["Source"] = "attacker-controlled-volume"
                                mount["Name"] = "attacker-controlled-volume"
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (container_id + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    removed_ids.append(arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    started_ids.append(arguments[-1])
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_container_digest(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("containerIdDigest") is not None
                ):
                    raise OSError("simulated crash after container digest commit")

            bound = configured(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
            )
            with patch("ifc_helper._write_json_atomic", crash_after_container_digest):
                with self.assertRaisesRegex(OSError, "container digest commit"):
                    helper.handle("run", bound)

            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            source_mount = next(
                mount
                for mount in marker["containerSpec"]["mounts"]
                if mount["destination"] == "/input"
            )
            source_mount["readOnly"] = False
            marker["containerSpecDigest"] = hashlib.sha256(
                json.dumps(
                    marker["containerSpec"],
                    sort_keys=True,
                    separators=(",", ":"),
                ).encode("utf-8")
            ).hexdigest()
            marker["containerIdDigest"] = hashlib.sha256(
                ("e" * 64).encode("utf-8")
            ).hexdigest()
            marker_path.write_text(json.dumps(marker), encoding="utf-8")
            container_id = "e" * 64
            forge_recovery = True

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            with self.assertRaisesRegex(HelperError, "volume identity was substituted"):
                restarted.handle("run", bound)

            self.assertEqual([], removed_ids)
            self.assertEqual([], started_ids)

    def test_cross_process_pending_container_is_removed_and_rebuilt_with_current_fd(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_commands: list[list[str]] = []
            container_id = ""
            container_present = False
            removed_ids: list[str] = []
            started_ids: list[str] = []
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_id, container_present
                del timeout_seconds
                if arguments[1] == "create":
                    if container_present:
                        return CommandResult(1, "", "name already exists")
                    create_commands.append(list(arguments))
                    container_id = "d" * 64 if len(create_commands) == 1 else "f" * 64
                    container_present = True
                    return CommandResult(0, container_id + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    inspected = container_inspect_from_create(
                        create_commands[-1],
                        container_id=container_id,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (container_id + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    removed_ids.append(arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    started_ids.append(arguments[-1])
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_container_digest(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("containerIdDigest") is not None
                ):
                    raise OSError("simulated crash after container digest commit")

            bound = configured(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
            )
            with patch("ifc_helper.os.getpid", return_value=111):
                with patch(
                    "ifc_helper._write_json_atomic",
                    crash_after_container_digest,
                ):
                    with self.assertRaisesRegex(OSError, "container digest commit"):
                        helper.handle("run", bound)

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            persisted = json.loads(marker_path.read_text(encoding="utf-8"))
            mismatched_host_proof = {
                **bound,
                "expectedContainerSpecDigest": persisted["containerSpecDigest"],
                "expectedContainerIdDigest": HEX_A,
            }
            with patch("ifc_helper.os.getpid", return_value=222):
                with self.assertRaisesRegex(HelperError, "durable host proof"):
                    restarted.handle("run", mismatched_host_proof)
            self.assertEqual([], removed_ids)
            self.assertEqual([], started_ids)

            with patch("ifc_helper.os.getpid", return_value=222):
                pending = restarted.handle("run", bound)
                result = restarted.handle(
                    "run",
                    with_container_proof(bound, pending),
                )

            first_mounts = " ".join(create_commands[0])
            second_mounts = " ".join(create_commands[1])
            self.assertEqual("RUNNING", result["state"])
            attempt_suffix = ATTEMPT.removeprefix("bimattempt_")[:32]
            input_volume = "zhuoyu-bim-ifc-input-" + attempt_suffix
            output_volume = "zhuoyu-bim-ifc-output-" + attempt_suffix
            for mounts in (first_mounts, second_mounts):
                self.assertIn(f"src={input_volume},dst=/input,readonly", mounts)
                self.assertIn(f"src={output_volume},dst=/output", mounts)
                self.assertNotIn("/proc/", mounts)
            self.assertEqual(["d" * 64], removed_ids)
            self.assertEqual(["f" * 64], started_ids)

    def test_pending_recovery_uses_only_the_deterministic_input_volume(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            create_commands: list[list[str]] = []
            input_mounts: list[str] = []
            container_id = ""
            container_present = False
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_id, container_present
                del timeout_seconds
                if arguments[1] == "create":
                    if container_present:
                        return CommandResult(1, "", "name already exists")
                    create_commands.append(list(arguments))
                    config_mount = next(
                        arguments[index + 1]
                        for index, value in enumerate(arguments)
                        if value == "--mount"
                        and "dst=/input,readonly" in arguments[index + 1]
                    )
                    input_mounts.append(config_mount)
                    container_id = "d" * 64 if len(create_commands) == 1 else "f" * 64
                    container_present = True
                    return CommandResult(0, container_id + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    inspected = container_inspect_from_create(
                        create_commands[-1],
                        container_id=container_id,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (container_id + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    container_present = False
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_container_digest(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("containerIdDigest") is not None
                ):
                    raise OSError("simulated crash after container digest commit")

            bound = configured(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
            )
            with patch("ifc_helper._write_json_atomic", crash_after_container_digest):
                with self.assertRaisesRegex(OSError, "container digest commit"):
                    helper.handle("run", bound)

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            restarted.handle("run", bound)

            self.assertEqual(2, len(input_mounts))
            self.assertEqual(input_mounts[0], input_mounts[1])
            expected_input_volume = (
                "zhuoyu-bim-ifc-input-"
                + ATTEMPT.removeprefix("bimattempt_")[:32]
            )
            self.assertIn(
                f"src={expected_input_volume},dst=/input,readonly",
                input_mounts[0],
            )
            self.assertNotIn("/proc/", input_mounts[0])

    def test_run_reclaims_exact_container_after_create_before_digest_commit_crash(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            container_present = False
            container_running = False
            create_calls = 0
            start_calls = 0
            create_command: list[str] | None = None
            prepared: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present, container_running, create_calls, start_calls
                nonlocal create_command
                del timeout_seconds
                if arguments[1] == "create":
                    if container_present:
                        return CommandResult(1, "", "name already exists")
                    create_calls += 1
                    container_present = True
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(prepared["containerName"]),
                        state="running" if container_running else "created",
                    )
                    return CommandResult(0, json.dumps([inspected]), "")
                if arguments[1:3] == ["container", "ls"]:
                    self.assertIn(
                        "name=^/" + str(prepared["containerName"]) + "$",
                        arguments,
                    )
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "start":
                    start_calls += 1
                    container_running = True
                    return CommandResult(0, "", "")
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    container_running = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            bound = configured(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }
            )
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_before_container_digest(path: Path, value: object) -> None:
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("containerIdDigest") is not None
                ):
                    raise OSError("simulated crash before container digest commit")
                real_write(path, value)

            with patch("ifc_helper._write_json_atomic", crash_before_container_digest):
                with self.assertRaisesRegex(OSError, "container digest commit"):
                    helper.handle("run", bound)

            self.assertEqual(
                "CONTAINER_STAGING_PENDING",
                json.loads(marker_path.read_text())["state"],
            )
            def stranger_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                result = runner(arguments, timeout_seconds)
                if arguments[1] != "inspect" or result.returncode != 0:
                    return result
                decoded = json.loads(result.stdout)
                decoded[0]["Config"]["Labels"][
                    "com.zhuoyu.bim.fencing-digest"
                ] = HEX_C
                return CommandResult(0, json.dumps(decoded), "")

            stranger = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=stranger_runner,
                effective_ids=lambda: (1000, 1000),
            )
            with self.assertRaisesRegex(HelperError, "container identity"):
                stranger.handle("run", bound)
            self.assertEqual(1, create_calls)
            self.assertEqual(0, start_calls)

            def unsafe_spec_runner(
                arguments: list[str],
                timeout_seconds: int,
            ) -> CommandResult:
                result = runner(arguments, timeout_seconds)
                if arguments[1] != "inspect" or result.returncode != 0:
                    return result
                decoded = json.loads(result.stdout)
                decoded[0]["HostConfig"]["NetworkMode"] = "bridge"
                return CommandResult(0, json.dumps(decoded), "")

            unsafe_spec = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=unsafe_spec_runner,
                effective_ids=lambda: (1000, 1000),
            )
            with self.assertRaisesRegex(HelperError, "security specification"):
                unsafe_spec.handle("run", bound)
            self.assertEqual(1, create_calls)
            self.assertEqual(0, start_calls)

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )

            status = restarted.handle(
                "status",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
            )
            self.assertEqual("PREPARED", status["state"])
            self.assertNotIn(
                "containerIdDigest",
                json.loads(marker_path.read_text()),
            )

            pending = restarted.handle("run", bound)
            result = restarted.handle(
                "run",
                with_container_proof(bound, pending),
            )

            self.assertEqual("RUNNING", result["state"])
            self.assertEqual(2, create_calls)
            self.assertEqual(1, start_calls)
            persisted = json.loads(marker_path.read_text())
            self.assertEqual("RUNNING", persisted["state"])
            self.assertEqual(
                hashlib.sha256(CONTAINER_ID.encode("utf-8")).hexdigest(),
                persisted["containerIdDigest"],
            )

    def test_start_failure_removal_intent_recovers_after_rm_before_terminal_commit(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            container_present = False
            prepared: dict[str, object] = {}
            commands: list[list[str]] = []
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present, create_command
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "create":
                    container_present = True
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "start":
                    return CommandResult(1, "", "start failed")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(prepared["containerName"]),
                        state="created",
                    )
                    return CommandResult(
                        0,
                        json.dumps([inspected]),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            marker_path = workspace / ".attempt-marker.json"
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_rm_before_terminal(path: Path, value: object) -> None:
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "FAILED"
                    and not container_present
                ):
                    raise OSError("simulated crash before failed terminal commit")
                real_write(path, value)

            create_result = helper.handle(
                "run",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }),
            )
            with patch("ifc_helper._write_json_atomic", crash_after_rm_before_terminal):
                with self.assertRaisesRegex(OSError, "failed terminal commit"):
                    helper.handle(
                        "run",
                        with_container_proof(
                            configured({
                                "attemptHandle": ATTEMPT,
                                "leaseEpoch": 7,
                                "fencingTokenDigest": HEX_B,
                                "markerDigest": prepared["markerDigest"],
                            }),
                            create_result,
                        ),
                    )

            pending = json.loads(marker_path.read_text(encoding="utf-8"))
            self.assertEqual("FAILED_REMOVAL_PENDING", pending["state"])
            self.assertFalse(container_present)
            proved_bound = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
                pending,
            )

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            status = restarted.handle(
                "status",
                proved_bound,
            )

            self.assertEqual("FAILED", status["state"])
            self.assertEqual(
                "FAILED",
                json.loads(marker_path.read_text(encoding="utf-8"))["state"],
            )
            self.assertIn(
                [
                    "/usr/bin/docker",
                    "rm",
                    "--force",
                    "--volumes",
                    CONTAINER_ID,
                ],
                commands,
            )

    def test_invalid_create_identity_never_removes_an_unverified_name(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            commands: list[list[str]] = []

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "create":
                    return CommandResult(0, "truncated-container-id\n", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)

            with self.assertRaisesRegex(HelperError, "invalid immutable identity"):
                helper.handle(
                    "run",
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }),
                )

            self.assertFalse(any(command[1] == "rm" for command in commands))

    def test_status_accepts_only_the_exact_bound_container_identity(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            marker: dict[str, object] = {}
            create_command: list[str] | None = None
            container_state = "created"
            tamper_network = False

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_state, tamper_network
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(marker["containerName"]),
                        state=container_state,
                    )
                    inspected["Config"]["Labels"][  # type: ignore[index]
                        "org.opencontainers.image.vendor"
                    ] = "Zhuoyu"
                    if tamper_network:
                        inspected["HostConfig"]["NetworkMode"] = "bridge"  # type: ignore[index]
                    return CommandResult(
                        0,
                        json.dumps([inspected]),
                        "",
                    )
                if arguments[1] == "start":
                    container_state = "running"
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            marker.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": marker["markerDigest"],
            }
            run_result = helper.handle("run", configured(bound))
            self.assertEqual("PREPARED", helper.handle("status", bound)["state"])
            helper.handle(
                "run",
                with_container_proof(configured(bound), run_result),
            )
            bound = with_container_proof(bound, run_result)

            status = helper.handle("status", bound)

            self.assertEqual("RUNNING", status["state"])
            self.assertEqual(ATTEMPT, status["attemptHandle"])
            tamper_network = True
            with self.assertRaisesRegex(HelperError, "security specification"):
                helper.handle("status", bound)

    def test_status_persists_success_before_package_export(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            marker: dict[str, object] = {}
            create_command: list[str] | None = None
            container_state = "created"

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal create_command, container_state
                del timeout_seconds
                if arguments[1] == "create":
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(marker["containerName"]),
                        state=container_state,
                    )
                    return CommandResult(
                        0,
                        json.dumps([inspected]),
                        "",
                    )
                if arguments[1] == "start":
                    container_state = "exited"
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            marker.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            workspace = root / "active" / ATTEMPT
            (workspace / "input" / "model.ifc").write_bytes(source)
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": marker["markerDigest"],
            }
            run_result = helper.handle("run", configured(bound))
            helper.handle(
                "run",
                with_container_proof(configured(bound), run_result),
            )
            bound = with_container_proof(bound, run_result)

            self.assertEqual("SUCCEEDED", helper.handle("status", bound)["state"])
            persisted = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual("SUCCEEDED", persisted["state"])

    def test_run_refuses_a_root_wsl_runtime(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=lambda _arguments, _timeout: CommandResult(0, "", ""),
                effective_ids=lambda: (0, 0),
            )
            source = b"ISO-10303-21;"
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": hashlib.sha256(source).hexdigest(),
                    "sourceSizeBytes": len(source),
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)

            with self.assertRaisesRegex(HelperError, "non-root"):
                helper.handle(
                    "run",
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    }),
                )

    def test_cancel_inspects_exact_identity_before_stopping_container(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            marker: dict[str, object] = {}
            commands: list[list[str]] = []
            container_present = False
            container_state = "created"
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present, container_state, create_command
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "create":
                    container_present = True
                    create_command = list(arguments)
                    return CommandResult(0, CONTAINER_ID + "\n", "")
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container create command was not recorded")
                    inspected = container_inspect_from_create(
                        create_command,
                        container_id=CONTAINER_ID,
                        container_name=str(marker["containerName"]),
                        state=container_state,
                    )
                    return CommandResult(
                        0,
                        json.dumps([inspected]),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "stop":
                    container_state = "exited"
                    return CommandResult(0, "", "")
                if arguments[1] == "start":
                    container_state = "running"
                    return CommandResult(0, "", "")
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;"
            marker.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": hashlib.sha256(source).hexdigest(),
                        "sourceSizeBytes": len(source),
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            (root / "active" / ATTEMPT / "input" / "model.ifc").write_bytes(source)
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": marker["markerDigest"],
            }
            run_result = helper.handle("run", configured(bound))
            helper.handle(
                "run",
                with_container_proof(configured(bound), run_result),
            )
            bound = with_container_proof(bound, run_result)

            canceled = helper.handle("cancel", bound)

            self.assertEqual("CANCELED", canceled["state"])
            self.assertIn(
                ["/usr/bin/docker", "stop", "--time", "10", CONTAINER_ID],
                commands,
            )
            self.assertIn(
                [
                    "/usr/bin/docker",
                    "rm",
                    "--force",
                    "--volumes",
                    CONTAINER_ID,
                ],
                commands,
            )

    def test_cancel_removal_intent_recovers_after_rm_before_terminal_commit(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            container_present = True
            container_state = "running"
            prepared: dict[str, object] = {}
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present, container_state
                del timeout_seconds
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container proof was not attached")
                    return CommandResult(
                        0,
                        json.dumps(
                            [
                                container_inspect_from_create(
                                    create_command,
                                    container_id=CONTAINER_ID,
                                    container_name=str(prepared["containerName"]),
                                    state=container_state,
                                )
                            ]
                        ),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "stop":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_state = "exited"
                    return CommandResult(0, "", "")
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            prepared.update(
                helper.handle(
                    "prepare",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "sourceSha256": HEX_C,
                        "sourceSizeBytes": 1024,
                        "modelHandle": MODEL,
                        "imageDigest": HEX_C,
                    },
                )
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            marker["state"] = "RUNNING"
            create_command = attach_test_container_proof(helper, root, marker)
            marker_path.write_text(json.dumps(marker), encoding="utf-8")
            bound = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
                marker,
            )
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_rm_before_terminal(path: Path, value: object) -> None:
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "CANCELED"
                    and not container_present
                ):
                    raise OSError("simulated crash before canceled terminal commit")
                real_write(path, value)

            with patch("ifc_helper._write_json_atomic", crash_after_rm_before_terminal):
                with self.assertRaisesRegex(OSError, "canceled terminal commit"):
                    helper.handle("cancel", bound)

            pending = json.loads(marker_path.read_text(encoding="utf-8"))
            self.assertEqual("CANCELED_REMOVAL_PENDING", pending["state"])

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
                effective_ids=lambda: (1000, 1000),
            )
            status = restarted.handle("status", bound)

            self.assertEqual("CANCELED", status["state"])
            self.assertEqual(
                "CANCELED",
                json.loads(marker_path.read_text(encoding="utf-8"))["state"],
            )


class ConfigBindingTests(unittest.TestCase):
    def _prepared(
        self,
        temporary: str,
    ) -> tuple[IfcHelper, dict[str, object]]:
        root = Path(temporary).resolve() / "worker"
        helper = IfcHelper(
            root=root,
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=Mock(),
            effective_ids=lambda: (1000, 1000),
        )
        prepared = helper.handle(
            "prepare",
            {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": HEX_C,
                "sourceSizeBytes": 1024,
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            },
        )
        return helper, {
            "attemptHandle": ATTEMPT,
            "leaseEpoch": 7,
            "fencingTokenDigest": HEX_B,
            "markerDigest": prepared["markerDigest"],
        }

    def test_rejects_a_config_digest_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            helper, bound = self._prepared(temporary)

            with self.assertRaisesRegex(HelperError, "config digest"):
                helper.handle(
                    "run",
                    {
                        **configured(bound),
                        "expectedConfigDigest": HEX_A,
                    },
                )

    def test_rejects_noncanonical_config_json(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            helper, bound = self._prepared(temporary)

            with self.assertRaisesRegex(HelperError, "not canonical"):
                helper.handle(
                    "run",
                    {
                        **configured(bound),
                        "canonicalConfigJson": json.dumps(json.loads(CONFIG_JSON)),
                    },
                )

    def test_rejects_duplicate_config_json_fields(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            helper, bound = self._prepared(temporary)

            with self.assertRaisesRegex(HelperError, "duplicate field"):
                helper.handle(
                    "run",
                    {
                        **configured(bound),
                        "canonicalConfigJson": '{"fragments":{},"fragments":{}}',
                    },
                )

    def test_rejects_an_unknown_canonical_config(self) -> None:
        unknown = '{\n  "unknown": true\n}\n'
        with tempfile.TemporaryDirectory() as temporary:
            helper, bound = self._prepared(temporary)

            with self.assertRaisesRegex(HelperError, "supported IFC config"):
                helper.handle(
                    "run",
                    {
                        **bound,
                        "expectedConfigDigest": hashlib.sha256(
                            unknown.encode("utf-8")
                        ).hexdigest(),
                        "canonicalConfigJson": unknown,
                    },
                )


class CleanupTests(unittest.TestCase):
    def test_bind_cleanup_rotates_only_a_pending_predelete_authorization(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=Mock(),
                effective_ids=lambda: (1000, 1000),
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "QUARANTINE_PENDING"
            marker["quarantineSourceState"] = "FAILED"
            marker["cleanupAuthorizationDigest"] = HEX_A
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_C,
            }

            rebound = helper.handle("bind-cleanup", bound)

            self.assertEqual("BOUND_FOR_CLEANUP", rebound["state"])
            self.assertEqual(
                HEX_C,
                json.loads(marker_path.read_text())["cleanupAuthorizationDigest"],
            )
            self.assertFalse(
                (root / "deletion-tombstones" / f"{ATTEMPT}.json").exists()
            )
            quarantined = helper.handle("quarantine", bound)
            self.assertEqual("QUARANTINED", quarantined["state"])

    def test_status_preserves_durable_quarantine_intent_until_exact_replay(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            container_present = True
            marker: dict[str, object] = {}
            create_command: list[str] | None = None
            commands: list[list[str]] = []
            create_command: list[str] | None = None

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present
                del timeout_seconds
                commands.append(arguments)
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container proof was not attached")
                    return CommandResult(
                        0,
                        json.dumps(
                            [
                                container_inspect_from_create(
                                    create_command,
                                    container_id=CONTAINER_ID,
                                    container_name=str(marker["containerName"]),
                                    state="exited",
                                )
                            ]
                        ),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker.update(json.loads(marker_path.read_text()))
            marker["state"] = "SUCCEEDED"
            create_command = attach_test_container_proof(helper, root, marker)
            marker_path.write_text(json.dumps(marker))
            bound = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                },
                marker,
            )
            cleanup = {**bound, "cleanupAuthorizationDigest": HEX_A}
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_durable_intent(path: Path, value: object) -> None:
                real_write(path, value)
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "QUARANTINE_PENDING"
                ):
                    __import__("ifc_helper")._fsync_directory(path.parent)
                    raise OSError("simulated crash after durable quarantine intent")

            with patch(
                "ifc_helper._write_json_atomic",
                crash_after_durable_intent,
            ):
                with self.assertRaisesRegex(OSError, "durable quarantine intent"):
                    helper.handle("quarantine", cleanup)

            persisted = json.loads(marker_path.read_text())
            self.assertEqual("QUARANTINE_PENDING", persisted["state"])
            self.assertEqual(HEX_A, persisted["cleanupAuthorizationDigest"])
            command_count = len(commands)

            with self.assertRaisesRegex(HelperError, "quarantine is pending"):
                helper.handle("status", bound)

            self.assertEqual(command_count + 1, len(commands))
            self.assertEqual("inspect", commands[-1][1])
            persisted = json.loads(marker_path.read_text())
            self.assertEqual("QUARANTINE_PENDING", persisted["state"])
            self.assertEqual(HEX_A, persisted["cleanupAuthorizationDigest"])

            with self.assertRaisesRegex(HelperError, "authorization"):
                helper.handle(
                    "quarantine",
                    {**bound, "cleanupAuthorizationDigest": HEX_C},
                )

            self.assertEqual(command_count + 2, len(commands))
            self.assertEqual("inspect", commands[-1][1])
            persisted = json.loads(marker_path.read_text())
            self.assertEqual("QUARANTINE_PENDING", persisted["state"])
            self.assertEqual(HEX_A, persisted["cleanupAuthorizationDigest"])

            completed = helper.handle("quarantine", cleanup)
            self.assertEqual("QUARANTINED", completed["state"])
            self.assertEqual(HEX_A, completed["cleanupAuthorizationDigest"])

    def test_quarantine_replays_after_container_removal_before_marker_commit(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            container_present = True
            marker: dict[str, object] = {}

            def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
                nonlocal container_present
                del timeout_seconds
                if arguments[1] == "inspect":
                    if not container_present:
                        return CommandResult(1, "", "No such object")
                    if create_command is None:
                        raise AssertionError("container proof was not attached")
                    return CommandResult(
                        0,
                        json.dumps(
                            [
                                container_inspect_from_create(
                                    create_command,
                                    container_id=CONTAINER_ID,
                                    container_name=str(marker["containerName"]),
                                    state="exited",
                                )
                            ]
                        ),
                        "",
                    )
                if arguments[1:3] == ["container", "ls"]:
                    return CommandResult(
                        0,
                        (CONTAINER_ID + "\n") if container_present else "",
                        "",
                    )
                if arguments[1] == "rm":
                    self.assertEqual(CONTAINER_ID, arguments[-1])
                    container_present = False
                    return CommandResult(0, "", "")
                raise AssertionError(f"unexpected Docker command: {arguments}")

            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker.update(json.loads(marker_path.read_text()))
            marker["state"] = "SUCCEEDED"
            create_command = attach_test_container_proof(helper, root, marker)
            marker_path.write_text(json.dumps(marker))
            bound = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                    "cleanupAuthorizationDigest": HEX_A,
                },
                marker,
            )
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_after_removal(path: Path, value: object) -> None:
                if path == marker_path and not container_present:
                    raise OSError("simulated crash after docker rm")
                real_write(path, value)

            with patch("ifc_helper._write_json_atomic", crash_after_removal):
                with self.assertRaisesRegex(OSError, "simulated crash"):
                    helper.handle("quarantine", bound)

            persisted = json.loads(marker_path.read_text())
            self.assertEqual("QUARANTINE_PENDING", persisted["state"])
            self.assertEqual(HEX_A, persisted["cleanupAuthorizationDigest"])
            self.assertFalse(container_present)

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=runner,
            )
            result = restarted.handle("quarantine", bound)

            self.assertEqual("QUARANTINED", result["state"])
            self.assertFalse((root / "active" / ATTEMPT).exists())
            self.assertTrue((root / "quarantine" / ATTEMPT).is_dir())

    def test_quarantine_replays_after_final_marker_before_directory_rename(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }

            with patch("ifc_helper.os.rename", side_effect=OSError("rename crash")):
                with self.assertRaisesRegex(OSError, "rename crash"):
                    helper.handle("quarantine", bound)

            persisted = json.loads(marker_path.read_text())
            self.assertEqual("QUARANTINED", persisted["state"])
            self.assertEqual("FAILED", persisted["quarantineSourceState"])
            self.assertTrue((root / "active" / ATTEMPT).is_dir())
            self.assertFalse((root / "quarantine" / ATTEMPT).exists())

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            result = restarted.handle("quarantine", bound)

            self.assertEqual("QUARANTINED", result["state"])
            self.assertFalse((root / "active" / ATTEMPT).exists())
            self.assertTrue((root / "quarantine" / ATTEMPT).is_dir())

    def test_quarantine_pending_replay_rejects_a_different_authorization(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }
            real_write = __import__("ifc_helper")._write_json_atomic

            def crash_before_final_marker(path: Path, value: object) -> None:
                if (
                    path == marker_path
                    and isinstance(value, dict)
                    and value.get("state") == "QUARANTINED"
                ):
                    raise OSError("simulated final marker crash")
                real_write(path, value)

            with patch("ifc_helper._write_json_atomic", crash_before_final_marker):
                with self.assertRaisesRegex(OSError, "final marker crash"):
                    helper.handle("quarantine", bound)

            self.assertEqual(
                "QUARANTINE_PENDING",
                json.loads(marker_path.read_text())["state"],
            )
            with self.assertRaisesRegex(HelperError, "authorization"):
                helper.handle(
                    "quarantine",
                    {**bound, "cleanupAuthorizationDigest": HEX_C},
                )
            self.assertEqual(
                "QUARANTINE_PENDING",
                json.loads(marker_path.read_text())["state"],
            )

            completed = helper.handle("quarantine", bound)
            self.assertEqual("QUARANTINED", completed["state"])

    def test_quarantine_rejects_a_replaced_parent_instead_of_moving_outside(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "SUCCEEDED"
            marker_path.write_text(json.dumps(marker))
            outside = root.parent / "outside-quarantine"
            outside.mkdir()
            (root / "quarantine").rmdir()
            (root / "quarantine").symlink_to(outside, target_is_directory=True)

            with self.assertRaisesRegex(HelperError, "symbolic links"):
                helper.handle(
                    "quarantine",
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                        "cleanupAuthorizationDigest": HEX_A,
                    },
                )

            self.assertFalse((outside / ATTEMPT).exists())

    def test_quarantine_is_atomic_and_delete_requires_matching_authorization_digest(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            active_marker = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(active_marker.read_text())
            marker["state"] = "SUCCEEDED"
            active_marker.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }

            quarantined = helper.handle("quarantine", bound)

            self.assertEqual("QUARANTINED", quarantined["state"])
            self.assertFalse((root / "active" / ATTEMPT).exists())
            self.assertTrue((root / "quarantine" / ATTEMPT).is_dir())
            self.assertEqual(quarantined, helper.handle("quarantine", bound))
            with self.assertRaisesRegex(HelperError, "authorization"):
                helper.handle(
                    "delete",
                    deletion_payload(
                        {**bound, "cleanupAuthorizationDigest": HEX_C}, HEX_B
                    ),
                )
            delete_request = deletion_payload(bound, HEX_B)
            deleted = helper.handle("delete", delete_request)
            self.assertEqual("DELETED", deleted["state"])
            self.assertFalse((root / "quarantine" / ATTEMPT).exists())

            replayed = helper.handle("delete", delete_request)
            self.assertEqual(deleted, replayed)
            tombstone = json.loads(
                (root / "deletion-tombstones" / f"{ATTEMPT}.json").read_text()
            )
            self.assertEqual("DELETED", tombstone["state"])
            self.assertEqual(ATTEMPT, tombstone["attemptHandle"])
            self.assertEqual(prepared["markerDigest"], tombstone["markerDigest"])
            self.assertEqual(HEX_A, tombstone["cleanupAuthorizationDigest"])
            self.assertEqual(HEX_B, tombstone["deletionTombstoneDigest"])
            self.assertNotIn("sourceSha256", tombstone)
            self.assertNotIn("sourceSizeBytes", tombstone)

            with self.assertRaisesRegex(HelperError, "deletion receipt"):
                helper.handle(
                    "delete",
                    {**delete_request, "fencingTokenDigest": HEX_C},
                )

    def test_delete_rejects_a_symlinked_tombstone_root_before_chmod(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }
            helper.handle("quarantine", bound)

            outside = Path(temporary) / "outside"
            outside.mkdir(mode=0o755)
            (root / "deletion-tombstones").symlink_to(
                outside,
                target_is_directory=True,
            )

            with self.assertRaisesRegex(HelperError, "symbolic links"):
                helper.handle(
                    "delete",
                    deletion_payload(bound, HEX_B),
                )

            self.assertEqual(0o755, outside.stat().st_mode & 0o777)
            self.assertTrue((root / "quarantine" / ATTEMPT).exists())

    def test_delete_intent_survives_failure_and_exact_replay_finishes_cleanup(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }
            helper.handle("quarantine", bound)
            delete_request = deletion_payload(bound, HEX_B)

            with patch("ifc_helper._rmtree_private_at", side_effect=OSError("boom")):
                with self.assertRaisesRegex(HelperError, "cleanup could not complete"):
                    helper.handle("delete", delete_request)

            pending = json.loads(
                (root / "deletion-tombstones" / f"{ATTEMPT}.json").read_text()
            )
            self.assertEqual("DELETE_PENDING", pending["state"])
            self.assertTrue((root / "quarantine" / ATTEMPT).exists())

            deleted = helper.handle("delete", delete_request)
            self.assertEqual("DELETED", deleted["state"])
            self.assertFalse((root / "quarantine" / ATTEMPT).exists())

    def test_delete_replays_after_marker_was_removed_before_recursive_delete_crashed(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }
            helper.handle("quarantine", bound)
            delete_request = deletion_payload(bound, HEX_B)
            real_unlink = os.unlink

            def crash_after_marker_unlink(
                path: str,
                *,
                dir_fd: int | None = None,
            ) -> None:
                real_unlink(path, dir_fd=dir_fd)
                if path == ".attempt-marker.json":
                    raise OSError("simulated crash after marker deletion")

            with patch("ifc_helper.os.unlink", crash_after_marker_unlink):
                with self.assertRaisesRegex(HelperError, "cleanup could not complete"):
                    helper.handle("delete", delete_request)

            self.assertFalse(
                (root / "quarantine" / ATTEMPT / ".attempt-marker.json").exists()
            )
            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )

            deleted = restarted.handle("delete", delete_request)

            self.assertEqual("DELETED", deleted["state"])
            self.assertFalse((root / "quarantine" / ATTEMPT).exists())

    def test_delete_pending_replay_rejects_a_replaced_workspace_inode(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "FAILED"
            marker_path.write_text(json.dumps(marker))
            bound = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
            }
            helper.handle("quarantine", bound)
            delete_request = deletion_payload(bound, HEX_B)

            with patch("ifc_helper._rmtree_private_at", side_effect=OSError("boom")):
                with self.assertRaisesRegex(HelperError, "cleanup could not complete"):
                    helper.handle("delete", delete_request)

            workspace = root / "quarantine" / ATTEMPT
            original = root / "quarantine" / (ATTEMPT + "-original")
            workspace.rename(original)
            workspace.mkdir(mode=0o700)
            sentinel = workspace / "do-not-delete.txt"
            sentinel.write_text("replacement", encoding="utf-8")

            with self.assertRaisesRegex(HelperError, "workspace identity changed"):
                helper.handle("delete", delete_request)

            self.assertEqual("replacement", sentinel.read_text(encoding="utf-8"))
            self.assertTrue(original.is_dir())

    def test_deletion_receipt_survives_restart_and_ack_clears_only_exact_tombstone(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "SUCCEEDED"
            marker_path.write_text(json.dumps(marker))
            identity = {
                "nodeId": NODE,
                "jobHandle": JOB,
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
                "cleanupAuthorizationDigest": HEX_A,
                "deletionTombstoneDigest": HEX_B,
            }
            helper.handle("quarantine", {
                key: value
                for key, value in identity.items()
                if key not in {"nodeId", "jobHandle", "deletionTombstoneDigest"}
            })
            helper.handle("delete", identity)

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            receipt = restarted.handle("deletion-receipt", identity)
            self.assertEqual("DELETED", receipt["state"])
            with self.assertRaisesRegex(HelperError, "does not match"):
                restarted.handle(
                    "deletion-receipt",
                    {**identity, "cleanupAuthorizationDigest": HEX_C},
                )

            acknowledged = restarted.handle(
                "acknowledge-deletion",
                {**identity, "dataHubAcknowledgementDigest": HEX_C},
            )
            self.assertEqual("ACKNOWLEDGED", acknowledged["state"])
            self.assertFalse(
                (root / "deletion-tombstones" / f"{ATTEMPT}.json").exists()
            )
            self.assertTrue(
                (root / "deletion-acknowledgements" / f"{ATTEMPT}.json").exists()
            )
            self.assertEqual(
                acknowledged,
                restarted.handle(
                    "acknowledge-deletion",
                    {**identity, "dataHubAcknowledgementDigest": HEX_C},
                ),
            )
            self.assertEqual(
                "ACKNOWLEDGED",
                restarted.handle("deletion-receipt", identity)["state"],
            )
            with self.assertRaisesRegex(HelperError, "does not match"):
                restarted.handle(
                    "acknowledge-deletion",
                    {**identity, "dataHubAcknowledgementDigest": HEX_A},
                )


class ExportPackageTests(unittest.TestCase):
    def test_exports_only_the_canonical_eight_files_and_generates_manifest(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve() / "worker"
            helper = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
            )
            prepared = helper.handle(
                "prepare",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "sourceSha256": HEX_C,
                    "sourceSizeBytes": 1024,
                    "modelHandle": MODEL,
                    "imageDigest": HEX_C,
                },
            )
            workspace = root / "active" / ATTEMPT
            marker_path = workspace / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "SUCCEEDED"
            marker["configDigest"] = CONFIG_DIGEST
            marker_path.write_text(json.dumps(marker))
            output = workspace / "output"
            payloads = {
                "model.frag": b"FRAGMENTS",
                "properties.json": b'{"records":[]}',
                "relations.json": b'{"relations":[]}',
                "component-index.json": b'{"components":[{"id":"A"}]}',
                "model-metadata.json": b'{"ifcSchema":"IFC4","componentCount":1}',
                "quality-report.json": b'{"status":"PASS"}',
                "thumbnail.png": b"\x89PNG\r\n\x1a\nthumbnail",
                "preview.png": b"\x89PNG\r\n\x1a\npreview",
            }
            for name, content in payloads.items():
                (output / name).write_bytes(content)

            exported = helper.handle(
                "export-package",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                    "providerId": "THAT_OPEN_FRAGMENTS",
                    "engineVersion": "3.4.7",
                    "webIfcVersion": "0.0.77",
                }),
            )

            manifest = json.loads((output / "manifest.json").read_text())
            self.assertEqual("EXPORTED", exported["state"])
            self.assertEqual(
                "bim-lw-artifact-set/1", manifest["manifestSchemaVersion"]
            )
            self.assertEqual(
                CONFIG_DIGEST,
                manifest["config"]["hash"],
            )
            self.assertEqual(
                json.loads(CONFIG_JSON),
                manifest["config"]["parameters"],
            )
            self.assertEqual(
                REMOTE_WORKER_BUILD,
                manifest["converter"]["workerBuildId"],
            )
            self.assertEqual(8, len(manifest["artifacts"]))
            self.assertEqual(
                list(payloads), [member["path"] for member in manifest["artifacts"]]
            )
            self.assertRegex(exported["inventoryDigest"], r"^[0-9a-f]{64}$")
            self.assertEqual(
                "application/octet-stream", exported["members"][0]["mimeType"]
            )
            replayed = helper.handle(
                "export-package",
                configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                    "providerId": "THAT_OPEN_FRAGMENTS",
                    "engineVersion": "3.4.7",
                    "webIfcVersion": "0.0.77",
                }),
            )
            self.assertEqual(exported, replayed)
            with self.assertRaisesRegex(HelperError, "export metadata"):
                helper.handle(
                    "export-package",
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                        "providerId": "THAT_OPEN_FRAGMENTS",
                        "engineVersion": "3.4.8",
                        "webIfcVersion": "0.0.77",
                    }),
                )
            (output / "model.frag").write_bytes(b"CHANGED")
            with self.assertRaisesRegex(HelperError, "changed after export"):
                helper.handle(
                    "export-package",
                    configured({
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                        "providerId": "THAT_OPEN_FRAGMENTS",
                        "engineVersion": "3.4.7",
                        "webIfcVersion": "0.0.77",
                    }),
                )
            quarantined = helper.handle(
                "quarantine",
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                    "cleanupAuthorizationDigest": HEX_A,
                },
            )
            self.assertEqual("QUARANTINED", quarantined["state"])

    def test_status_preserves_exported_inventory_and_replay_rejects_drift(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, package, _payloads = ExportMemberTests._exported(temporary)
            workspace = root / "active" / ATTEMPT
            marker_path = workspace / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            frozen_inventory = marker["inventoryDigest"]

            restarted = IfcHelper(
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                command_runner=helper.command_runner,
            )
            status = restarted.handle(
                "status",
                with_container_proof(
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": package["markerDigest"],
                    },
                    marker,
                ),
            )

            self.assertEqual("SUCCEEDED", status["state"])
            persisted = json.loads(marker_path.read_text(encoding="utf-8"))
            self.assertEqual("EXPORTED", persisted["state"])
            self.assertEqual(frozen_inventory, persisted["inventoryDigest"])

            (workspace / "output" / "model.frag").write_bytes(b"CHANGED")
            with self.assertRaisesRegex(HelperError, "changed after export"):
                helper.handle(
                    "export-package",
                    configured({
                        **with_container_proof(
                            {
                                "attemptHandle": ATTEMPT,
                                "leaseEpoch": 7,
                                "fencingTokenDigest": HEX_B,
                                "markerDigest": package["markerDigest"],
                            },
                            marker,
                        ),
                        "providerId": "THAT_OPEN_FRAGMENTS",
                        "engineVersion": "3.4.7",
                        "webIfcVersion": "0.0.77",
                    }),
                )


class ExportMemberTests(unittest.TestCase):
    @staticmethod
    def _exported(
        temporary: str,
    ) -> tuple[Path, IfcHelper, dict[str, object], dict[str, bytes]]:
        root = Path(temporary).resolve() / "worker"
        marker: dict[str, object] = {}
        create_command: list[str] | None = None

        def runner(arguments: list[str], timeout_seconds: int) -> CommandResult:
            del timeout_seconds
            if arguments[1] == "inspect":
                if create_command is None:
                    raise AssertionError("container proof was not attached")
                return CommandResult(
                    0,
                    json.dumps(
                        [
                            container_inspect_from_create(
                                create_command,
                                container_id=CONTAINER_ID,
                                container_name=str(marker["containerName"]),
                                state="exited",
                            )
                        ]
                    ),
                    "",
                )
            raise AssertionError(f"unexpected Docker command: {arguments}")

        helper = IfcHelper(
            root=root,
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            command_runner=runner,
        )
        prepared = helper.handle(
            "prepare",
            {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": HEX_C,
                "sourceSizeBytes": 1024,
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            },
        )
        workspace = root / "active" / ATTEMPT
        marker_path = workspace / ".attempt-marker.json"
        marker.update(json.loads(marker_path.read_text()))
        marker["state"] = "SUCCEEDED"
        marker["configDigest"] = CONFIG_DIGEST
        create_command = attach_test_container_proof(helper, root, marker)
        marker_path.write_text(json.dumps(marker))
        payloads = {
            "model.frag": b"FRAGMENTS",
            "properties.json": b'{"records":[]}',
            "relations.json": b'{"relations":[]}',
            "component-index.json": b'{"components":[{"id":"A"}]}',
            "model-metadata.json": b'{"ifcSchema":"IFC4","componentCount":1}',
            "quality-report.json": b'{"status":"PASS"}',
            "thumbnail.png": b"\x89PNG\r\n\x1a\nthumbnail",
            "preview.png": b"\x89PNG\r\n\x1a\npreview",
        }
        output = workspace / "output"
        for name, content in payloads.items():
            (output / name).write_bytes(content)
        package = helper.handle(
            "export-package",
            configured({
                **with_container_proof(
                    {
                        "attemptHandle": ATTEMPT,
                        "leaseEpoch": 7,
                        "fencingTokenDigest": HEX_B,
                        "markerDigest": prepared["markerDigest"],
                    },
                    marker,
                ),
                "providerId": "THAT_OPEN_FRAGMENTS",
                "engineVersion": "3.4.7",
                "webIfcVersion": "0.0.77",
            }),
        )
        return root, helper, package, payloads

    def test_binary_export_member_writes_only_the_exact_bound_bytes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, package, payloads = self._exported(temporary)
            marker = json.loads(
                (root / "active" / ATTEMPT / ".attempt-marker.json").read_text()
            )
            member = next(
                item for item in package["members"]
                if item["slot"] == "FRAGMENTS_MODEL"
            )
            payload = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": package["markerDigest"],
                    "slot": member["slot"],
                    "fileName": member["fileName"],
                    "expectedSizeBytes": member["sizeBytes"],
                    "expectedSha256": member["contentSha256"],
                },
                marker,
            )
            stdin = io.BytesIO(json.dumps(request("export-member", payload)).encode())
            stdout = io.BytesIO()

            exit_code = run_binary_once(
                stdin,
                stdout,
                environ={
                    "ZHUOYU_BIM_WSL_ROOT": str(root),
                    "ZHUOYU_BIM_IFC_IMAGE": IMAGE_REF,
                },
                helper_factory=lambda configured_root, image: IfcHelper(
                    root=configured_root,
                    image_ref=image,
                    filesystem_type=lambda _: "ext4",
                    command_runner=helper.command_runner,
                ),
            )

            self.assertEqual(0, exit_code)
            self.assertEqual(payloads["model.frag"], stdout.getvalue())

    def test_export_member_rejects_slot_path_size_digest_and_link_drift(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, package, _payloads = self._exported(temporary)
            marker = json.loads(
                (root / "active" / ATTEMPT / ".attempt-marker.json").read_text()
            )
            member = next(
                item for item in package["members"]
                if item["slot"] == "PROPERTIES"
            )
            payload = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": package["markerDigest"],
                    "slot": member["slot"],
                    "fileName": member["fileName"],
                    "expectedSizeBytes": member["sizeBytes"],
                    "expectedSha256": member["contentSha256"],
                },
                marker,
            )

            for drift in (
                {"slot": "RELATIONS"},
                {"fileName": "relations.json"},
                {"expectedSizeBytes": member["sizeBytes"] + 1},
                {"expectedSha256": HEX_A},
            ):
                with self.subTest(drift=drift):
                    with self.assertRaisesRegex(HelperError, "package member binding"):
                        helper.export_member({**payload, **drift}, io.BytesIO())

            path = root / "active" / ATTEMPT / "output" / "properties.json"
            hardlink = path.with_name("properties-hardlink.json")
            os.link(path, hardlink)
            try:
                with self.assertRaisesRegex(HelperError, "private regular file"):
                    helper.export_member(payload, io.BytesIO())
            finally:
                hardlink.unlink()

            original = path.read_bytes()
            path.unlink()
            path.symlink_to("relations.json")
            try:
                with self.assertRaisesRegex(HelperError, "symbolic links"):
                    helper.export_member(payload, io.BytesIO())
            finally:
                path.unlink()
                path.write_bytes(original)

    def test_export_member_rejects_noncanonical_or_stale_package_state(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root, helper, package, _payloads = self._exported(temporary)
            marker = json.loads(
                (root / "active" / ATTEMPT / ".attempt-marker.json").read_text()
            )
            member = package["members"][0]
            payload = with_container_proof(
                {
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": package["markerDigest"],
                    "slot": member["slot"],
                    "fileName": member["fileName"],
                    "expectedSizeBytes": member["sizeBytes"],
                    "expectedSha256": member["contentSha256"],
                },
                marker,
            )
            marker_path = root / "active" / ATTEMPT / ".attempt-marker.json"
            marker = json.loads(marker_path.read_text())
            marker["state"] = "SUCCEEDED"
            marker_path.write_text(json.dumps(marker))

            with self.assertRaisesRegex(HelperError, "current exported package"):
                helper.export_member(payload, io.BytesIO())

class ArchiveStagingPrimitiveTests(unittest.TestCase):
    def test_input_archive_streams_exact_bound_members_and_round_trips(self) -> None:
        module = __import__("ifc_helper")
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            content = {
                "model.ifc": b"ISO-10303-21;\nEND-ISO-10303-21;\n",
                "conversion-config.json": b'{"profile":"fixed"}\n',
                "model-id": (MODEL + "\n").encode("ascii"),
            }
            descriptors: list[int] = []
            bindings: dict[str, tuple[int, os.stat_result, str]] = {}
            try:
                for name, value in content.items():
                    path = root / name
                    path.write_bytes(value)
                    path.chmod(0o400)
                    descriptor = os.open(path, os.O_RDONLY)
                    descriptors.append(descriptor)
                    details = os.fstat(descriptor)
                    bindings[name] = (
                        descriptor,
                        details,
                        hashlib.sha256(value).hexdigest(),
                    )
                output = io.BytesIO()

                proof = module._write_input_archive(output, bindings)
                observed = module._validate_exact_archive(
                    io.BytesIO(output.getvalue()),
                    {
                        name: {
                            "sizeBytes": len(value),
                            "contentSha256": hashlib.sha256(value).hexdigest(),
                        }
                        for name, value in content.items()
                    },
                    description="staged input",
                )

                self.assertEqual(proof, observed)
                self.assertEqual(set(content), set(proof["members"]))
            finally:
                for descriptor in descriptors:
                    os.close(descriptor)

    def test_output_archive_rejects_every_unsafe_member_shape(self) -> None:
        module = __import__("ifc_helper")
        attacks: list[tuple[str, list[tuple[tarfile.TarInfo, bytes]]]] = []

        traversal = tarfile.TarInfo("../model.frag")
        traversal.size = 1
        attacks.append(("path", [(traversal, b"x")]))
        unknown = tarfile.TarInfo("surprise.bin")
        unknown.size = 1
        attacks.append(("unknown", [(unknown, b"x")]))
        symlink = tarfile.TarInfo("model.frag")
        symlink.type = tarfile.SYMTYPE
        symlink.linkname = "/etc/passwd"
        attacks.append(("symbolic", [(symlink, b"")]))
        hardlink = tarfile.TarInfo("model.frag")
        hardlink.type = tarfile.LNKTYPE
        hardlink.linkname = "properties.json"
        attacks.append(("hard", [(hardlink, b"")]))
        fifo = tarfile.TarInfo("model.frag")
        fifo.type = tarfile.FIFOTYPE
        attacks.append(("special", [(fifo, b"")]))
        first = tarfile.TarInfo("model.frag")
        first.size = 1
        second = tarfile.TarInfo("model.frag")
        second.size = 1
        attacks.append(("duplicate", [(first, b"a"), (second, b"b")]))

        for label, entries in attacks:
            with self.subTest(label=label), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary)
                descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
                try:
                    with self.assertRaises(HelperError):
                        module._extract_output_archive(
                            io.BytesIO(archive_bytes(entries)),
                            descriptor,
                        )
                finally:
                    os.close(descriptor)

    def test_output_archive_imports_exact_artifact_set_with_private_modes(self) -> None:
        module = __import__("ifc_helper")
        entries: list[tuple[tarfile.TarInfo, bytes]] = []
        expected: dict[str, bytes] = {}
        for _slot, name, _mime, _limit in module.ARTIFACTS:
            value = (name + "\n").encode("utf-8")
            member = tarfile.TarInfo("./" + name)
            member.size = len(value)
            entries.append((member, value))
            expected[name] = value
        converter_manifest = tarfile.TarInfo("./manifest.json")
        converter_manifest_bytes = b'{"producer":"composite-ifc-worker"}\n'
        converter_manifest.size = len(converter_manifest_bytes)
        entries.append((converter_manifest, converter_manifest_bytes))

        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
            try:
                proof = module._extract_output_archive(
                    io.BytesIO(archive_bytes(entries)),
                    descriptor,
                )
            finally:
                os.close(descriptor)

            self.assertEqual(set(expected), set(proof["members"]))
            self.assertFalse((directory / "manifest.json").exists())
            for name, value in expected.items():
                path = directory / name
                self.assertEqual(value, path.read_bytes())
                self.assertEqual(0o400, path.stat().st_mode & 0o777)


class V3DockerHarness:
    def __init__(self, output_archive: bytes) -> None:
        self.commands: list[list[str]] = []
        self.volumes: dict[str, dict[str, object]] = {}
        self.containers: dict[str, dict[str, object]] = {}
        self.input_archive = b""
        self.output_archive = output_archive
        self.copy_operations: list[tuple[str, str, str]] = []
        self.fail_output_copy_once = False
        self.fail_volume_remove_once = False
        self.image_labels: dict[str, str] = {}

    @staticmethod
    def _labels(arguments: list[str]) -> dict[str, str]:
        result: dict[str, str] = {}
        for index, value in enumerate(arguments):
            if value == "--label":
                key, label_value = arguments[index + 1].split("=", 1)
                result[key] = label_value
        return result

    def runner(self, arguments: list[str], timeout_seconds: int) -> CommandResult:
        del timeout_seconds
        self.commands.append(list(arguments))
        if arguments == DOCKER_INFO_COMMAND:
            return docker_runtime_proof()
        if arguments[1:3] == ["volume", "inspect"]:
            record = self.volumes.get(arguments[3])
            return (
                CommandResult(0, json.dumps([record]), "")
                if record is not None
                else CommandResult(1, "", "missing")
            )
        if arguments[1:3] == ["volume", "ls"]:
            requested = arguments[-1].removeprefix("name=^").removesuffix("$")
            return CommandResult(
                0,
                (requested + "\n") if requested in self.volumes else "",
                "",
            )
        if arguments[1:3] == ["volume", "create"]:
            name = arguments[-1]
            self.volumes[name] = {
                "Name": name,
                "Driver": "local",
                "Scope": "local",
                "Labels": self._labels(arguments),
                "Options": None,
            }
            return CommandResult(0, name + "\n", "")
        if arguments[1:3] == ["volume", "rm"]:
            if self.fail_volume_remove_once:
                self.fail_volume_remove_once = False
                return CommandResult(1, "", "injected remove failure")
            self.volumes.pop(arguments[3], None)
            return CommandResult(0, arguments[3] + "\n", "")
        if arguments[1] == "create":
            name = arguments[arguments.index("--name") + 1]
            container_id = ("e" if "-stage-" in name else "d") * 64
            self.containers[name] = container_inspect_from_create(
                arguments,
                container_id=container_id,
                container_name=name,
                state="created",
            )
            self.containers[name]["Config"]["Labels"].update(self.image_labels)
            return CommandResult(0, container_id + "\n", "")
        if arguments[1] == "inspect":
            record = self.containers.get(arguments[-1])
            return (
                CommandResult(0, json.dumps([record]), "")
                if record is not None
                else CommandResult(1, "", "missing")
            )
        if arguments[1:3] == ["container", "ls"]:
            requested = arguments[-3].removeprefix("name=^/").removesuffix("$")
            record = self.containers.get(requested)
            return CommandResult(
                0,
                (str(record["Id"]) + "\n") if record is not None else "",
                "",
            )
        if arguments[1] == "start":
            record = self._container_by_id(arguments[2])
            record["State"] = {"Status": "running", "ExitCode": 0}
            return CommandResult(0, arguments[2] + "\n", "")
        if arguments[1] == "rm":
            container_id = arguments[-1]
            name = next(
                (
                    candidate
                    for candidate, record in self.containers.items()
                    if record["Id"] == container_id
                ),
                None,
            )
            if name is not None:
                del self.containers[name]
            return CommandResult(0, container_id + "\n", "")
        raise AssertionError(f"unexpected Docker command: {arguments}")

    def _container_by_id(self, container_id: str) -> dict[str, object]:
        return next(
            record
            for record in self.containers.values()
            if record["Id"] == container_id
        )

    def set_run_exited(self, exit_code: int) -> None:
        record = next(
            record
            for name, record in self.containers.items()
            if "-stage-" not in name
        )
        record["State"] = {"Status": "exited", "ExitCode": exit_code}


class ArchiveHarnessHelper(ProductionIfcHelper):
    def __init__(self, harness: V3DockerHarness, **kwargs: object) -> None:
        self.harness = harness
        super().__init__(command_runner=harness.runner, **kwargs)

    def _copy_archive_to_container(
        self,
        container_id: str,
        destination: str,
        writer: object,
        timeout_seconds: int,
    ) -> object:
        del timeout_seconds
        output = io.BytesIO()
        result = writer(output)
        self.harness.input_archive = output.getvalue()
        self.harness.copy_operations.append(("IN", container_id, destination))
        return result

    def _copy_archive_from_container(
        self,
        container_id: str,
        source: str,
        reader: object,
        timeout_seconds: int,
    ) -> object:
        del timeout_seconds
        self.harness.copy_operations.append(("OUT", container_id, source))
        if source == "/output/." and self.harness.fail_output_copy_once:
            self.harness.fail_output_copy_once = False
            raise HelperError("injected docker cp interruption")
        content = (
            self.harness.input_archive
            if source == "/input/."
            else self.harness.output_archive
        )
        return reader(io.BytesIO(content))


class ArchiveStagingLifecycleTests(unittest.TestCase):
    @staticmethod
    def _output_archive() -> bytes:
        module = __import__("ifc_helper")
        entries: list[tuple[tarfile.TarInfo, bytes]] = []
        for _slot, name, _mime, _limit in module.ARTIFACTS:
            value = (name + "\n").encode("utf-8")
            member = tarfile.TarInfo("./" + name)
            member.size = len(value)
            entries.append((member, value))
        manifest = b'{"producer":"composite-ifc-worker"}\n'
        manifest_member = tarfile.TarInfo("./manifest.json")
        manifest_member.size = len(manifest)
        entries.append((manifest_member, manifest))
        return archive_bytes(entries)

    def _running(
        self,
        temporary: str,
        harness: V3DockerHarness,
    ) -> tuple[ArchiveHarnessHelper, dict[str, object], dict[str, object], Path]:
        root = Path(temporary).resolve() / "worker"
        helper = ArchiveHarnessHelper(
            harness,
            root=root,
            image_ref=IMAGE_REF,
            filesystem_type=lambda _: "ext4",
            effective_ids=lambda: (1000, 1000),
        )
        source = b"ISO-10303-21;\nEND-ISO-10303-21;\n"
        prepared = helper.handle("prepare", {
            "attemptHandle": ATTEMPT,
            "leaseEpoch": 7,
            "fencingTokenDigest": HEX_B,
            "sourceSha256": hashlib.sha256(source).hexdigest(),
            "sourceSizeBytes": len(source),
            "modelHandle": MODEL,
            "imageDigest": HEX_C,
        })
        workspace = root / "active" / ATTEMPT
        source_path = workspace / "input" / "model.ifc"
        source_path.write_bytes(source)
        source_path.chmod(0o400)
        base = {
            "attemptHandle": ATTEMPT,
            "leaseEpoch": 7,
            "fencingTokenDigest": HEX_B,
            "markerDigest": prepared["markerDigest"],
        }
        pending = helper.handle("run", configured(base))
        running = helper.handle(
            "run",
            with_container_proof(configured(base), pending),
        )
        self.assertEqual("RUNNING", running["state"])
        return helper, base, pending, workspace

    def test_full_v3_staging_run_import_and_zero_residual_cleanup(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            helper, base, pending, workspace = self._running(temporary, harness)

            stage_create = next(
                command
                for command in harness.commands
                if command[1] == "create" and "-stage-" in " ".join(command)
            )
            run_create = next(
                command
                for command in harness.commands
                if command[1] == "create" and "-stage-" not in " ".join(command)
            )
            self.assertNotIn(
                ("start", "e" * 64),
                [(command[1], command[-1]) for command in harness.commands],
            )
            self.assertIn("dst=/input", " ".join(stage_create))
            self.assertNotIn("dst=/input,readonly", " ".join(stage_create))
            self.assertIn("dst=/input,readonly", " ".join(run_create))
            self.assertIn("dst=/output", " ".join(run_create))
            self.assertNotIn("/proc/", " ".join(stage_create + run_create))
            self.assertEqual(
                [
                    ("IN", "e" * 64, "/input"),
                    ("OUT", "e" * 64, "/input/."),
                    ("OUT", "d" * 64, "/input/."),
                ],
                harness.copy_operations,
            )

            harness.set_run_exited(0)
            status = helper.handle(
                "status",
                with_container_proof(base, pending),
            )

            self.assertEqual("SUCCEEDED", status["state"])
            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertTrue(marker["containerRemoved"])
            self.assertTrue(marker["volumesRemoved"])
            self.assertEqual({}, harness.containers)
            self.assertEqual({}, harness.volumes)
            self.assertEqual(
                {name for _slot, name, _mime, _limit in __import__("ifc_helper").ARTIFACTS},
                {entry.name for entry in (workspace / "output").iterdir()},
            )
            self.assertTrue(
                all(
                    command[2:4] == ["--force", "--volumes"]
                    for command in harness.commands
                    if command[1] == "rm"
                )
            )

    def test_staging_identity_allows_non_control_labels_inherited_from_image(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            harness.image_labels = {
                "com.zhuoyu.bim-lw.profile": "IFC_OPEN_SHELL_PLUS_FRAGMENTS",
                "org.opencontainers.image.architecture": "amd64",
            }

            _helper, _base, _pending, _workspace = self._running(
                temporary,
                harness,
            )

            self.assertTrue(
                any(command[1] == "start" for command in harness.commands)
            )

    def test_staging_identity_rejects_an_unexpected_worker_control_label(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            harness.image_labels = {
                "com.zhuoyu.bim.unexpected-control": "foreign",
            }
            root = Path(temporary).resolve() / "worker"
            helper = ArchiveHarnessHelper(
                harness,
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;\nEND-ISO-10303-21;\n"
            prepared = helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            })
            source_path = root / "active" / ATTEMPT / "input" / "model.ifc"
            source_path.write_bytes(source)
            source_path.chmod(0o400)

            with self.assertRaisesRegex(HelperError, "substituted"):
                helper.handle("run", configured({
                    "attemptHandle": ATTEMPT,
                    "leaseEpoch": 7,
                    "fencingTokenDigest": HEX_B,
                    "markerDigest": prepared["markerDigest"],
                }))

            self.assertFalse(
                any(command[1] == "start" for command in harness.commands)
            )

    def test_corrupt_output_is_failed_and_all_runtime_resources_are_removed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(b"not-a-tar")
            helper, base, pending, workspace = self._running(temporary, harness)
            harness.set_run_exited(0)

            with self.assertRaisesRegex(HelperError, "structurally invalid"):
                helper.handle("status", with_container_proof(base, pending))

            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual("FAILED", marker["state"])
            self.assertEqual({}, harness.containers)
            self.assertEqual({}, harness.volumes)

    def test_interrupted_output_copy_replays_then_succeeds(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            helper, base, pending, workspace = self._running(temporary, harness)
            harness.set_run_exited(0)
            harness.fail_output_copy_once = True

            with self.assertRaisesRegex(HelperError, "interruption"):
                helper.handle("status", with_container_proof(base, pending))
            marker_path = workspace / ".attempt-marker.json"
            self.assertEqual(
                "OUTPUT_IMPORT_PENDING",
                json.loads(marker_path.read_text())["state"],
            )
            self.assertTrue(harness.containers)
            self.assertTrue(harness.volumes)

            replay = helper.handle(
                "status",
                with_container_proof(base, pending),
            )
            self.assertEqual("SUCCEEDED", replay["state"])
            self.assertEqual({}, harness.containers)
            self.assertEqual({}, harness.volumes)

    def test_success_cleanup_crash_replays_from_durable_intent(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            helper, base, pending, workspace = self._running(temporary, harness)
            harness.set_run_exited(0)
            harness.fail_volume_remove_once = True

            with self.assertRaisesRegex(HelperError, "fixed container operation"):
                helper.handle("status", with_container_proof(base, pending))
            marker_path = workspace / ".attempt-marker.json"
            self.assertEqual(
                "SUCCEEDED_REMOVAL_PENDING",
                json.loads(marker_path.read_text())["state"],
            )

            replay = helper.handle(
                "status",
                with_container_proof(base, pending),
            )
            self.assertEqual("SUCCEEDED", replay["state"])
            self.assertEqual({}, harness.containers)
            self.assertEqual({}, harness.volumes)

    def test_substituted_input_volume_is_never_started_or_deleted(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            harness = V3DockerHarness(self._output_archive())
            root = Path(temporary).resolve() / "worker"
            helper = ArchiveHarnessHelper(
                harness,
                root=root,
                image_ref=IMAGE_REF,
                filesystem_type=lambda _: "ext4",
                effective_ids=lambda: (1000, 1000),
            )
            source = b"ISO-10303-21;\nEND-ISO-10303-21;\n"
            prepared = helper.handle("prepare", {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "sourceSha256": hashlib.sha256(source).hexdigest(),
                "sourceSizeBytes": len(source),
                "modelHandle": MODEL,
                "imageDigest": HEX_C,
            })
            workspace = root / "active" / ATTEMPT
            source_path = workspace / "input" / "model.ifc"
            source_path.write_bytes(source)
            source_path.chmod(0o400)
            base = {
                "attemptHandle": ATTEMPT,
                "leaseEpoch": 7,
                "fencingTokenDigest": HEX_B,
                "markerDigest": prepared["markerDigest"],
            }
            pending = helper.handle("run", configured(base))
            marker = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            input_name = marker["inputVolumeName"]
            harness.volumes[input_name]["Labels"] = {
                "com.zhuoyu.bim.volume-role": "FOREIGN",
            }

            with self.assertRaisesRegex(HelperError, "substituted"):
                helper.handle(
                    "run",
                    with_container_proof(configured(base), pending),
                )

            self.assertIn(input_name, harness.volumes)
            self.assertFalse(
                any(command[1] == "start" for command in harness.commands)
            )
            persisted = json.loads(
                (workspace / ".attempt-marker.json").read_text(encoding="utf-8")
            )
            self.assertEqual("FAILED_REMOVAL_PENDING", persisted["state"])


if __name__ == "__main__":
    unittest.main()
