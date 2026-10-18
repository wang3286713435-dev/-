import hashlib
import json
from pathlib import Path
from types import SimpleNamespace

import ifcopenshell.api
import pytest

import zhuoyu_ifc_worker.pipeline as pipeline_module
from zhuoyu_ifc_worker.pipeline import build_quick_3d_artifact_set
from zhuoyu_ifc_worker.quick3d import Quick3dPreset
from zhuoyu_ifc_worker.snapshot import SourceSnapshotError

_WORKER_BUILD_ID = "git-" + ("a" * 40)


def _build_source(source: Path) -> None:
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Pipeline"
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


def test_build_quick_3d_artifact_set_publishes_one_atomic_manifest(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    output = tmp_path / "artifact-set"

    manifest_path = build_quick_3d_artifact_set(
        tmp_path,
        source_relative_path=source.name,
        output_relative_directory=output.name,
        preset=Quick3dPreset.BALANCED,
        thread_count=1,
        worker_build_id=_WORKER_BUILD_ID,
    )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["manifestSchemaVersion"] == "bim-lw-artifact-set/1"
    assert manifest["profile"] == "QUICK_3D"
    assert manifest["publicationState"] == "CANDIDATE_UNBOUND"
    assert manifest["readyForThumbnail"] is True
    assert manifest["readyForQuick3d"] is True
    assert manifest["readyForBimView"] is False
    assert manifest["binding"] == {
        "state": "UNBOUND_CANDIDATE",
        "revisionId": None,
        "artifactSetId": None,
    }
    assert manifest["checksumAlgorithm"] == "SHA-256"
    assert manifest["converter"]["workerBuildId"] == _WORKER_BUILD_ID
    assert len(manifest["config"]["hash"]) == 64
    artifacts = {item["slot"]: item for item in manifest["artifacts"]}
    assert set(artifacts) == {
        "QUICK_3D_MODEL",
        "MODEL_METADATA",
        "COMPONENT_INDEX",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
    }
    assert artifacts["QUICK_3D_MODEL"]["mimeType"] == "model/gltf-binary"
    for artifact in artifacts.values():
        content = (output / artifact["path"]).read_bytes()
        assert artifact["sizeBytes"] == len(content)
        assert artifact["checksum"] == hashlib.sha256(content).hexdigest()
    assert manifest["componentCoverage"]["complete"] is True
    assert (
        manifest["componentCoverage"]["mappedGeometryComponents"]
        == manifest["componentCoverage"]["expectedGeometryComponents"]
    )


def test_build_quick_3d_artifact_set_does_not_publish_partial_outputs(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    output = tmp_path / "artifact-set"

    def fail_conversion(*args, **kwargs):
        raise RuntimeError("simulated conversion failure")

    monkeypatch.setattr(
        pipeline_module,
        "write_quick_3d",
        fail_conversion,
    )

    with pytest.raises(RuntimeError, match="simulated conversion failure"):
        build_quick_3d_artifact_set(
            tmp_path,
            source_relative_path=source.name,
            output_relative_directory=output.name,
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert not output.exists()
    assert list(tmp_path.glob(".artifact-set.*")) == []


def test_build_quick_3d_artifact_set_records_validated_worker_build_id(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)

    manifest_path = build_quick_3d_artifact_set(
        tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_build_id=_WORKER_BUILD_ID,
    )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["converter"]["workerBuildId"] == _WORKER_BUILD_ID


def test_build_quick_3d_artifact_set_rejects_unsafe_worker_build_id(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)

    with pytest.raises(ValueError, match="build id"):
        build_quick_3d_artifact_set(
            tmp_path,
            source_relative_path=source.name,
            output_relative_directory="artifact-set",
            worker_build_id="../../secret",
        )

    assert not (tmp_path / "artifact-set").exists()


def test_pipeline_uses_one_private_immutable_source_snapshot(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    original_checksum = hashlib.sha256(source.read_bytes()).hexdigest()
    real_analyze = pipeline_module.analyze_ifc
    real_write = pipeline_module.write_quick_3d
    observed_snapshot: Path | None = None

    def analyze_snapshot(snapshot: Path, **kwargs):
        nonlocal observed_snapshot
        observed_snapshot = snapshot
        assert snapshot != source
        assert snapshot.parent.parent == tmp_path
        assert snapshot.stat().st_mode & 0o777 == 0o400
        result = real_analyze(snapshot, **kwargs)
        source.write_text("source changed after snapshot", encoding="utf-8")
        return result

    def convert_snapshot(snapshot: Path, **kwargs):
        assert snapshot == observed_snapshot
        assert hashlib.sha256(snapshot.read_bytes()).hexdigest() == (
            original_checksum
        )
        return real_write(snapshot, **kwargs)

    monkeypatch.setattr(pipeline_module, "analyze_ifc", analyze_snapshot)
    monkeypatch.setattr(pipeline_module, "write_quick_3d", convert_snapshot)

    manifest_path = build_quick_3d_artifact_set(
        tmp_path,
        source_relative_path=source.name,
        output_relative_directory="artifact-set",
        worker_build_id=_WORKER_BUILD_ID,
    )

    assert manifest_path.exists()
    assert list(tmp_path.glob(".bim-lw-input.*")) == []


def test_pipeline_rejects_snapshot_changed_during_conversion(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    real_write = pipeline_module.write_quick_3d

    def corrupt_snapshot_after_conversion(snapshot: Path, **kwargs):
        result = real_write(snapshot, **kwargs)
        content = bytearray(snapshot.read_bytes())
        content[-1] ^= 1
        snapshot.chmod(0o600)
        snapshot.write_bytes(content)
        snapshot.chmod(0o400)
        return result

    monkeypatch.setattr(
        pipeline_module,
        "write_quick_3d",
        corrupt_snapshot_after_conversion,
    )

    with pytest.raises(SourceSnapshotError) as raised:
        build_quick_3d_artifact_set(
            tmp_path,
            source_relative_path=source.name,
            output_relative_directory="artifact-set",
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert raised.value.code == "IFC_SNAPSHOT_CHANGED"
    assert not (tmp_path / "artifact-set").exists()
    assert list(tmp_path.glob(".bim-lw-input.*")) == []


def test_build_quick_3d_artifact_set_includes_one_thumbnail_candidate(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    output = tmp_path / "artifact-set"

    def fake_thumbnail(attempt_root: Path, **kwargs):
        glb = attempt_root / kwargs["glb_relative_path"]
        assert hashlib.sha256(glb.read_bytes()).hexdigest() == (
            kwargs["expected_glb_checksum"]
        )
        target = attempt_root / kwargs["output_relative_path"]
        target.write_bytes(b"thumbnail")
        return SimpleNamespace(
            profile="SOFTWARE_GLTF_BOUNDS_THUMBNAIL_V1",
            checksum=hashlib.sha256(target.read_bytes()).hexdigest(),
            size_bytes=target.stat().st_size,
            width=512,
            height=512,
        )

    monkeypatch.setattr(
        pipeline_module,
        "render_glb_thumbnail",
        fake_thumbnail,
    )

    manifest_path = build_quick_3d_artifact_set(
        tmp_path,
        source_relative_path=source.name,
        output_relative_directory=output.name,
        worker_build_id=_WORKER_BUILD_ID,
    )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    artifacts = {item["slot"]: item for item in manifest["artifacts"]}
    assert manifest["readyForThumbnail"] is True
    assert artifacts["THUMBNAIL_IMAGE"]["mimeType"] == "image/png"
    assert artifacts["THUMBNAIL_IMAGE"]["profile"] == (
        "SOFTWARE_GLTF_BOUNDS_THUMBNAIL_V1"
    )
    assert artifacts["THUMBNAIL_IMAGE"]["width"] == 512
    assert artifacts["THUMBNAIL_IMAGE"]["height"] == 512
    assert manifest["config"]["parameters"]["thumbnail"] == {
        "profile": "SOFTWARE_GLTF_BOUNDS_THUMBNAIL_V1",
        "width": 512,
        "height": 512,
    }


def test_thumbnail_failure_does_not_publish_partial_artifact_set(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    output = tmp_path / "artifact-set"

    def fail_thumbnail(*args, **kwargs):
        raise RuntimeError("thumbnail failed")

    monkeypatch.setattr(
        pipeline_module,
        "render_glb_thumbnail",
        fail_thumbnail,
    )

    with pytest.raises(RuntimeError, match="thumbnail failed"):
        build_quick_3d_artifact_set(
            tmp_path,
            source_relative_path=source.name,
            output_relative_directory=output.name,
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert not output.exists()
    assert list(tmp_path.glob(".artifact-set.*")) == []


def test_pipeline_rejects_parent_symlink_output_escape(tmp_path: Path) -> None:
    attempt_root = tmp_path / "attempt"
    attempt_root.mkdir()
    source = attempt_root / "source.ifc"
    _build_source(source)
    outside = tmp_path / "outside"
    outside.mkdir()
    (attempt_root / "parent-link").symlink_to(outside, target_is_directory=True)

    with pytest.raises(ValueError, match="sandbox"):
        build_quick_3d_artifact_set(
            attempt_root,
            source_relative_path="source.ifc",
            output_relative_directory="parent-link/escaped",
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert not (outside / "escaped").exists()


def test_pipeline_rejects_absolute_job_paths(tmp_path: Path) -> None:
    attempt_root = tmp_path / "attempt"
    attempt_root.mkdir()
    source = attempt_root / "source.ifc"
    _build_source(source)

    with pytest.raises(ValueError, match="relative"):
        build_quick_3d_artifact_set(
            attempt_root,
            source_relative_path=source,
            output_relative_directory="artifact-set",
            worker_build_id=_WORKER_BUILD_ID,
        )
