import json
from pathlib import Path

import ifcopenshell.api
import pytest

import zhuoyu_ifc_worker.cli as cli_module
from zhuoyu_ifc_worker.cli import main
from zhuoyu_ifc_worker.snapshot import SourceSnapshotError
from zhuoyu_ifc_worker.thumbnail import ThumbnailGenerationError

_WORKER_BUILD_ID = "git-" + ("a" * 40)


@pytest.fixture(autouse=True)
def _matching_image_build_id(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("BIM_LW_WORKER_BUILD_ID", _WORKER_BUILD_ID)


def _build_source(source: Path) -> None:
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="CLI"
    )
    ifcopenshell.api.run("unit.assign_unit", model)
    context = ifcopenshell.api.run(
        "context.add_context", model, context_type="Model"
    )
    body = ifcopenshell.api.run(
        "context.add_context",
        model,
        context_type="Model",
        context_identifier="Body",
        target_view="MODEL_VIEW",
        parent=context,
    )
    wall = ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcWall", name="W-01"
    )
    representation = ifcopenshell.api.run(
        "geometry.add_wall_representation",
        model,
        context=body,
        length=5.0,
        height=3.0,
        thickness=0.2,
    )
    ifcopenshell.api.run(
        "geometry.assign_representation",
        model,
        product=wall,
        representation=representation,
    )
    model.write(source)


def test_cli_builds_quick_3d_without_printing_physical_paths(
    tmp_path: Path,
    capsys,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--preset",
            "balanced",
            "--threads",
            "1",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 0
    assert payload == {
        "manifest": "artifact-set/manifest.json",
        "profile": "QUICK_3D",
        "status": "SUCCEEDED",
    }
    assert str(tmp_path) not in json.dumps(payload)


def test_cli_requires_one_immutable_worker_build_id(
    tmp_path: Path,
    capsys,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_BUILD_NOT_IMMUTABLE"
    assert not (tmp_path / "artifact-set").exists()


def test_cli_rejects_storage_credentials_before_running_pipeline(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    pipeline_called = False

    def forbidden_pipeline(*args, **kwargs):
        nonlocal pipeline_called
        pipeline_called = True

    monkeypatch.setattr(
        cli_module,
        "build_quick_3d_artifact_set",
        forbidden_pipeline,
    )
    monkeypatch.setenv("MINIO_SECRET_KEY", "must-never-enter-worker")

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_CREDENTIALS_FORBIDDEN"
    assert pipeline_called is False
    assert "must-never-enter-worker" not in json.dumps(payload)


def test_cli_rejects_a_worker_build_id_that_differs_from_the_image(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    pipeline_called = False

    def forbidden_pipeline(*args, **kwargs):
        nonlocal pipeline_called
        pipeline_called = True

    monkeypatch.setattr(
        cli_module,
        "build_quick_3d_artifact_set",
        forbidden_pipeline,
    )
    monkeypatch.setenv(
        "BIM_LW_WORKER_BUILD_ID",
        "git-" + ("b" * 40),
    )

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_BUILD_ID_MISMATCH"
    assert pipeline_called is False


def test_cli_rejects_an_image_without_one_baked_build_id(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    pipeline_called = False

    def forbidden_pipeline(*args, **kwargs):
        nonlocal pipeline_called
        pipeline_called = True

    monkeypatch.setattr(
        cli_module,
        "build_quick_3d_artifact_set",
        forbidden_pipeline,
    )
    monkeypatch.delenv("BIM_LW_WORKER_BUILD_ID")

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            source.name,
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "WORKER_IMAGE_BUILD_ID_MISSING"
    assert pipeline_called is False


def test_cli_returns_stable_error_without_leaking_attempt_path(
    tmp_path: Path,
    capsys,
) -> None:
    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "../outside.ifc",
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["status"] == "FAILED"
    assert payload["errorCode"] == "WORKER_INPUT_REJECTED"
    assert set(payload) == {"status", "errorCode", "message"}
    assert str(tmp_path) not in json.dumps(payload)


def test_cli_preserves_stable_ifc_validation_error_code(
    tmp_path: Path,
    capsys,
) -> None:
    (tmp_path / "source.ifc").write_text("not an IFC", encoding="utf-8")

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "source.ifc",
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] == "IFC_HEADER_INVALID"
    assert str(tmp_path) not in json.dumps(payload)


@pytest.mark.parametrize(
    "failure",
    (
        SourceSnapshotError(
            "IFC_SNAPSHOT_CHANGED",
            "sensitive snapshot detail",
        ),
        ThumbnailGenerationError(
            "THUMBNAIL_TIMEOUT",
            "sensitive thumbnail detail",
        ),
    ),
)
def test_cli_preserves_stable_pipeline_security_error_codes(
    tmp_path: Path,
    capsys,
    monkeypatch: pytest.MonkeyPatch,
    failure: Exception,
) -> None:
    monkeypatch.setattr(
        cli_module,
        "build_quick_3d_artifact_set",
        lambda *args, **kwargs: (_ for _ in ()).throw(failure),
    )

    exit_code = main(
        [
            "--attempt-root",
            str(tmp_path),
            "--source",
            "source.ifc",
            "--output",
            "artifact-set",
            "--worker-build-id",
            _WORKER_BUILD_ID,
        ]
    )

    payload = json.loads(capsys.readouterr().out)
    assert exit_code == 2
    assert payload["errorCode"] in {
        "IFC_SNAPSHOT_CHANGED",
        "THUMBNAIL_TIMEOUT",
    }
    assert "sensitive" not in json.dumps(payload)
