import hashlib
import json
from pathlib import Path
import struct

import ifcopenshell.api
import pytest

from dataclasses import replace

from zhuoyu_ifc_worker.analysis import analyze_ifc
from zhuoyu_ifc_worker.quick3d import (
    Quick3dGenerationError,
    Quick3dPreset,
    write_quick_3d,
)


def _build_source(source: Path):
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Quick 3D"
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
    return wall


def _read_glb_document(path: Path) -> dict:
    content = path.read_bytes()
    magic, version, total_length = struct.unpack_from("<4sII", content, 0)
    assert magic == b"glTF"
    assert version == 2
    assert total_length == len(content)
    json_length, json_chunk_type = struct.unpack_from("<II", content, 12)
    assert json_chunk_type == 0x4E4F534A
    return json.loads(
        content[20 : 20 + json_length].decode("utf-8").rstrip("\x00 ")
    )


def test_write_quick_3d_produces_verifiable_glb_with_stable_component_names(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    wall = _build_source(source)
    analysis = analyze_ifc(source)
    output = tmp_path / "quick-3d.glb"

    result = write_quick_3d(
        source,
        analysis=analysis,
        output_path=output,
        preset=Quick3dPreset.BALANCED,
        thread_count=1,
    )

    document = _read_glb_document(output)
    node_names = {
        node["name"]
        for node in document["nodes"]
        if isinstance(node.get("name"), str)
    }
    assert wall.GlobalId in node_names
    assert node_names == set(analysis.geometric_component_ids)
    assert result.preset == "IFC_QUICK_3D_BALANCED_V1"
    assert result.node_count == len(document["nodes"])
    assert result.unique_component_count == len(node_names)
    assert result.size_bytes == output.stat().st_size
    assert result.checksum == hashlib.sha256(output.read_bytes()).hexdigest()


def test_write_quick_3d_never_overwrites_an_existing_artifact(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    output = tmp_path / "quick-3d.glb"
    output.write_bytes(b"existing")

    with pytest.raises(FileExistsError):
        write_quick_3d(
            source,
            analysis=analyze_ifc(source),
            output_path=output,
        )

    assert output.read_bytes() == b"existing"


def test_write_quick_3d_rejects_incomplete_source_geometry(
    tmp_path: Path,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)
    analysis = replace(
        analyze_ifc(source),
        geometry_failure_ids=("failed-component",),
    )

    with pytest.raises(Quick3dGenerationError) as captured:
        write_quick_3d(
            source,
            analysis=analysis,
            output_path=tmp_path / "quick-3d.glb",
        )

    assert captured.value.code == "IFC_QUICK_3D_SOURCE_INCOMPLETE"


@pytest.mark.parametrize("thread_count", (0, 9))
def test_write_quick_3d_rejects_unsafe_thread_counts(
    tmp_path: Path,
    thread_count: int,
) -> None:
    source = tmp_path / "source.ifc"
    _build_source(source)

    with pytest.raises(ValueError, match="thread_count"):
        write_quick_3d(
            source,
            analysis=analyze_ifc(source),
            output_path=tmp_path / "quick-3d.glb",
            thread_count=thread_count,
        )
