import json
from pathlib import Path

import pytest

import zhuoyu_ifc_worker.evidence_cli as evidence_cli


_WORKER_BUILD_ID = "git-" + ("a" * 40)


@pytest.fixture(autouse=True)
def _matching_image_build_id(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("BIM_LW_WORKER_BUILD_ID", _WORKER_BUILD_ID)


def test_evidence_cli_emits_one_path_free_analysis_result(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    observed: dict[str, object] = {}

    def build(attempt_root, **kwargs):
        observed["attempt_root"] = attempt_root
        observed.update(kwargs)
        return tmp_path / "output" / "evidence" / "manifest.json"

    monkeypatch.setattr(evidence_cli, "build_analysis_evidence_set", build)

    exit_code = evidence_cli.main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "input/source.ifc",
            "--output",
            "output/evidence",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 0
    assert payload == {
        "manifest": "output/evidence/manifest.json",
        "profile": "IFC_OPEN_SHELL_ANALYSIS_V1",
        "status": "SUCCEEDED",
    }
    assert observed == {
        "attempt_root": tmp_path,
        "source_relative_path": "input/source.ifc",
        "output_relative_directory": "output/evidence",
        "worker_build_id": _WORKER_BUILD_ID,
    }
    assert str(tmp_path) not in json.dumps(payload)


def test_evidence_cli_rejects_storage_credentials_before_analysis(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    called = False

    def forbidden(*args, **kwargs):
        nonlocal called
        called = True

    monkeypatch.setattr(
        evidence_cli,
        "build_analysis_evidence_set",
        forbidden,
    )
    monkeypatch.setenv("MINIO_SECRET_KEY", "must-never-enter-worker")

    exit_code = evidence_cli.main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "input/source.ifc",
            "--output",
            "output/evidence",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_CREDENTIALS_FORBIDDEN"
    assert called is False
    assert "must-never-enter-worker" not in json.dumps(payload)
    assert str(tmp_path) not in json.dumps(payload)


def test_evidence_cli_rejects_a_build_id_mismatch_before_analysis(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    called = False

    def forbidden(*args, **kwargs):
        nonlocal called
        called = True

    monkeypatch.setattr(
        evidence_cli,
        "build_analysis_evidence_set",
        forbidden,
    )
    monkeypatch.setenv(
        "BIM_LW_WORKER_BUILD_ID",
        "git-" + ("b" * 40),
    )

    exit_code = evidence_cli.main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "input/source.ifc",
            "--output",
            "output/evidence",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_BUILD_ID_MISMATCH"
    assert called is False
    assert str(tmp_path) not in json.dumps(payload)
