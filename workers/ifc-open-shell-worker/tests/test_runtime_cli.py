import json
from pathlib import Path
import subprocess
import sys

import zhuoyu_ifc_worker.runtime_cli as runtime_cli
from zhuoyu_ifc_worker.runtime import SandboxAttemptResult


def test_runtime_cli_launches_one_immutable_sandbox_attempt(
    tmp_path: Path,
    capsys,
    monkeypatch,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")
    observed = {}

    def fake_run(spec, limits, **kwargs):
        observed["spec"] = spec
        observed["limits"] = limits
        observed["kwargs"] = kwargs
        return SandboxAttemptResult(
            status="SUCCEEDED",
            error_code=None,
            exit_code=0,
            stdout="",
        )

    monkeypatch.setattr(runtime_cli, "run_container_attempt", fake_run)

    exit_code = runtime_cli.main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--worker-image",
            "registry.invalid/ifc@sha256:" + ("b" * 64),
            "--worker-build-id",
            "git-" + ("a" * 40),
            "--container-name",
            "bim-lw-ifc-cli-01",
            "--wall-seconds",
            "300",
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 0
    assert payload == {
        "manifest": "artifact-set/manifest.json",
        "profile": "QUICK_3D",
        "status": "SUCCEEDED",
    }
    assert observed["kwargs"] == {
        "runtime": "docker",
        "container_name": "bim-lw-ifc-cli-01",
    }
    assert observed["limits"].wall_seconds == 300
    assert str(tmp_path) not in json.dumps(payload)


def test_runtime_cli_module_entrypoint_fails_closed_as_json(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    source.write_bytes(b"ISO-10303-21;")

    completed = subprocess.run(
        [
            sys.executable,
            "-m",
            "zhuoyu_ifc_worker.runtime_cli",
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--worker-image",
            "mutable:latest",
            "--worker-build-id",
            "git-" + ("a" * 40),
        ],
        check=False,
        capture_output=True,
        text=True,
        timeout=10,
    )

    assert completed.returncode == 2
    assert completed.stderr == ""
    assert json.loads(completed.stdout) == {
        "errorCode": "WORKER_IMAGE_NOT_IMMUTABLE",
        "message": "IFC Worker 隔离执行未通过",
        "status": "FAILED",
    }
    assert str(tmp_path) not in completed.stdout
