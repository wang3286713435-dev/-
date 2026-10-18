import json
from dataclasses import replace
from pathlib import Path

import ifcopenshell.api

import zhuoyu_ifc_worker.evidence_pipeline as evidence_pipeline
from zhuoyu_ifc_worker.analysis import analyze_ifc


_WORKER_BUILD_ID = "git-" + ("a" * 40)


def _build_source(source: Path) -> None:
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Evidence"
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


def test_analysis_evidence_records_geometry_warnings_without_blocking(
    tmp_path: Path,
    monkeypatch,
) -> None:
    input_directory = tmp_path / "input"
    output_directory = tmp_path / "output"
    input_directory.mkdir()
    output_directory.mkdir()
    source = input_directory / "source.ifc"
    _build_source(source)
    real_analysis = analyze_ifc(source)
    warned_analysis = replace(
        real_analysis,
        geometry_failure_ids=("recoverable-component",),
    )
    monkeypatch.setattr(
        evidence_pipeline,
        "analyze_ifc",
        lambda *args, **kwargs: warned_analysis,
    )

    manifest_path = evidence_pipeline.build_analysis_evidence_set(
        tmp_path,
        source_relative_path="input/source.ifc",
        output_relative_directory="output/evidence",
        worker_build_id=_WORKER_BUILD_ID,
    )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    quality = json.loads(
        (output_directory / "evidence" / "quality-report.json").read_text(
            encoding="utf-8"
        )
    )
    assert manifest["profile"] == "IFC_OPEN_SHELL_ANALYSIS_V1"
    assert manifest["converter"]["workerBuildId"] == _WORKER_BUILD_ID
    assert quality["status"] == "WARN"
    assert quality["geometryFailureIds"] == ["recoverable-component"]
    assert {path.name for path in (output_directory / "evidence").iterdir()} == {
        "manifest.json",
        "model-metadata.json",
        "component-index.json",
        "quality-report.json",
    }
    assert list(output_directory.glob(".bim-lw-input.*")) == []
