import hashlib
import json
from dataclasses import replace
from pathlib import Path

import ifcopenshell.api
import pytest

from zhuoyu_ifc_worker.analysis import analyze_ifc
import zhuoyu_ifc_worker.artifacts as artifacts_module
from zhuoyu_ifc_worker.artifacts import write_analysis_artifacts

_WORKER_BUILD_ID = "git-" + ("a" * 40)


def test_write_analysis_artifacts_builds_a_verifiable_partial_manifest(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Artifacts"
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
        length=2.0,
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
    source_bytes = source.read_bytes()

    output = tmp_path / "output"
    manifest_path = write_analysis_artifacts(
        analyze_ifc(source),
        output_directory=output,
        worker_build_id=_WORKER_BUILD_ID,
    )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["manifestSchemaVersion"] == "bim-lw-ifc-analysis/1"
    assert manifest["stage"] == "IFC_ANALYSIS"
    assert manifest["readyForBimView"] is False
    assert manifest["source"]["format"] == "IFC"
    assert manifest["source"]["ifcSchema"] == "IFC4"
    assert manifest["source"]["checksum"] == hashlib.sha256(source_bytes).hexdigest()
    assert manifest["source"]["sizeBytes"] == len(source_bytes)
    assert manifest["profile"] == "IFC_OPEN_SHELL_ANALYSIS_V1"
    assert manifest["publicationState"] == "CANDIDATE_UNBOUND"
    assert manifest["converter"]["name"] == "IFCOPENSHELL"
    assert manifest["converter"]["version"]
    assert manifest["converter"]["workerBuildId"] == _WORKER_BUILD_ID
    assert {item["slot"] for item in manifest["artifacts"]} == {
        "MODEL_METADATA",
        "COMPONENT_INDEX",
        "QUALITY_REPORT",
    }
    for artifact in manifest["artifacts"]:
        assert artifact["mimeType"] == "application/json"
        artifact_path = output / artifact["path"]
        content = artifact_path.read_bytes()
        assert artifact["sizeBytes"] == len(content)
        assert artifact["checksum"] == hashlib.sha256(content).hexdigest()

    quality = json.loads(
        (output / "quality-report.json").read_text(encoding="utf-8")
    )
    assert quality["geometryFailureCount"] == 0
    assert quality["geometryFailureIds"] == []


def test_artifact_batch_is_not_published_when_generation_fails(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "source.ifc"
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Atomic"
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
        length=2.0,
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
    source_bytes = source.read_bytes()
    analysis = analyze_ifc(source)
    original_json_bytes = artifacts_module._json_bytes
    call_count = 0

    def fail_during_generation(value: object) -> bytes:
        nonlocal call_count
        call_count += 1
        if call_count == 2:
            raise RuntimeError("simulated crash")
        return original_json_bytes(value)

    monkeypatch.setattr(artifacts_module, "_json_bytes", fail_during_generation)
    output = tmp_path / "output"

    with pytest.raises(RuntimeError, match="simulated crash"):
        write_analysis_artifacts(
            analysis,
            output_directory=output,
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert not output.exists()
    assert list(tmp_path.glob(".output.*")) == []


def test_artifact_batch_never_overwrites_an_existing_run(tmp_path: Path) -> None:
    source = tmp_path / "source.ifc"
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Immutable"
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
        length=2.0,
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
    source_bytes = source.read_bytes()
    output = tmp_path / "output"
    output.mkdir()
    marker = output / "keep.txt"
    marker.write_text("existing run", encoding="utf-8")

    with pytest.raises(FileExistsError):
        write_analysis_artifacts(
            analyze_ifc(source),
            output_directory=output,
            worker_build_id=_WORKER_BUILD_ID,
        )

    assert marker.read_text(encoding="utf-8") == "existing run"


def test_analysis_with_geometry_failures_is_never_reported_as_pass(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Partial"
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
        length=2.0,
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
    analysis = replace(
        analyze_ifc(source),
        geometry_failure_ids=("failed-component",),
    )
    output = tmp_path / "output"

    write_analysis_artifacts(
        analysis,
        output_directory=output,
        worker_build_id=_WORKER_BUILD_ID,
    )

    quality = json.loads(
        (output / "quality-report.json").read_text(encoding="utf-8")
    )
    manifest = json.loads(
        (output / "manifest.json").read_text(encoding="utf-8")
    )
    assert quality["status"] == "WARN"
    assert quality["geometryComplete"] is False
    assert quality["geometryFailureIds"] == ["failed-component"]
    assert quality["meshRepresentationGeometryFailureIds"] == [
        "failed-component"
    ]
    assert (
        quality["geometryFailureClassification"]
        == "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1"
    )
    assert manifest["readyForBimView"] is False
