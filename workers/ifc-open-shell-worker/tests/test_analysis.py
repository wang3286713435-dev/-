from pathlib import Path

import ifcopenshell
import ifcopenshell.api
import pytest

from zhuoyu_ifc_worker.analysis import (
    IfcAnalysisLimits,
    IfcValidationError,
    _safe_by_type,
    analyze_ifc,
)


def _build_geometric_model(source: Path, *, version: str = "IFC4"):
    model = ifcopenshell.api.run("project.create_file", version=version)
    if version == "IFC2X3":
        person = ifcopenshell.api.run(
            "owner.add_person",
            model,
            identification="TEST",
            family_name="Tester",
            given_name="IFC",
        )
        organisation = ifcopenshell.api.run(
            "owner.add_organisation",
            model,
            identification="TEST",
            name="Test",
        )
        ifcopenshell.api.run(
            "owner.add_person_and_organisation",
            model,
            person=person,
            organisation=organisation,
        )
        ifcopenshell.api.run(
            "owner.add_application",
            model,
            application_developer=organisation,
            version="1",
            application_full_name="Test",
            application_identifier="TEST",
        )
    project = ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="示例项目"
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
    return model, project, wall, body


def test_analyze_rejects_non_ifc_header(tmp_path: Path) -> None:
    source = tmp_path / "fake.ifc"
    source.write_text("this is not an IFC file", encoding="utf-8")

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_HEADER_INVALID"


def test_analyze_returns_schema_and_component_inventory(tmp_path: Path) -> None:
    source = tmp_path / "model.ifc"
    _, project, wall, _ = _build_geometric_model(source)

    result = analyze_ifc(source)

    assert result.schema == "IFC4"
    assert result.project_global_id == project.GlobalId
    assert result.component_count == 1
    assert result.components[0].source_stable_id == wall.GlobalId
    assert result.components[0].ifc_class == "IfcWall"


def test_analyze_supports_ifc2x3_without_ifc4_only_external_types(
    tmp_path: Path,
) -> None:
    source = tmp_path / "ifc2x3.ifc"
    _build_geometric_model(source, version="IFC2X3")

    result = analyze_ifc(source)

    assert result.schema == "IFC2X3"
    assert result.geometric_component_count == 1


def test_safe_by_type_only_ignores_schema_missing_entity() -> None:
    class BrokenModel:
        def by_type(self, _ifc_class):
            raise RuntimeError("native scanner failed unexpectedly")

    with pytest.raises(IfcValidationError) as raised:
        _safe_by_type(BrokenModel(), "IfcExternalInformation")

    assert raised.value.code == "IFC_EXTERNAL_SCAN_FAILED"


def test_analyze_rejects_ifc_without_geometric_components(tmp_path: Path) -> None:
    source = tmp_path / "empty-model.ifc"
    model = ifcopenshell.api.run("project.create_file", version="IFC4")
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcProject", name="Empty"
    )
    ifcopenshell.api.run("unit.assign_unit", model)
    ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcWall", name="No geometry"
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_GEOMETRY_EMPTY"


def test_analyze_reports_unit_scale_and_model_bounds(tmp_path: Path) -> None:
    source = tmp_path / "bounded-model.ifc"
    _build_geometric_model(source)

    result = analyze_ifc(source)

    assert result.unit_scale == pytest.approx(0.001)
    assert result.geometric_component_count == 1
    assert result.geometric_component_ids == (result.components[0].source_stable_id,)
    assert result.bounds.minimum == pytest.approx((0.0, 0.0, 0.0))
    assert result.bounds.maximum == pytest.approx((5.0, 0.2, 3.0))


def test_analyze_reads_only_a_bounded_header_prefix(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "bounded-read.ifc"
    _build_geometric_model(source)

    def reject_unbounded_read(_: Path) -> bytes:
        raise AssertionError("analyze_ifc must not read the whole source file")

    monkeypatch.setattr(Path, "read_bytes", reject_unbounded_read)

    assert analyze_ifc(source).geometric_component_count == 1


def test_analyze_rejects_duplicate_component_global_ids(tmp_path: Path) -> None:
    source = tmp_path / "duplicate-global-id.ifc"
    model, _, wall, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcWall",
        GlobalId=wall.GlobalId,
        Name="W-duplicate",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_GLOBAL_ID_DUPLICATE"


def test_analyze_rejects_invalid_component_global_id(tmp_path: Path) -> None:
    source = tmp_path / "invalid-global-id.ifc"
    model, _, wall, _ = _build_geometric_model(source)
    wall.GlobalId = "$"
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_GLOBAL_ID_INVALID"


@pytest.mark.parametrize(
    "location",
    (
        "../../etc/passwd",
        "/private/company/model.dwg",
        r"\\fileserver\secret\model.dwg",
        "https://example.invalid/model.dwg",
        "file:///private/company/model.dwg",
    ),
)
def test_analyze_rejects_external_file_or_network_references(
    tmp_path: Path,
    location: str,
) -> None:
    source = tmp_path / "external-reference.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity("IfcDocumentReference", Location=location)
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_EXTERNAL_REFERENCE_FORBIDDEN"


def test_analyze_allows_https_classification_metadata(tmp_path: Path) -> None:
    source = tmp_path / "classification-reference.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcClassificationReference",
        Location="https://example.invalid/classification/standard",
        Identification="STANDARD-01",
        Name="标准分类",
    )
    model.write(source)

    assert analyze_ifc(source).geometric_component_count == 1


def test_analyze_rejects_classification_file_paths(tmp_path: Path) -> None:
    source = tmp_path / "classification-file-reference.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcClassificationReference",
        Location="../../company/classification.xml",
        Identification="STANDARD-01",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_EXTERNAL_REFERENCE_FORBIDDEN"


def test_analyze_rejects_external_image_texture(tmp_path: Path) -> None:
    source = tmp_path / "external-texture.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcImageTexture",
        RepeatS=True,
        RepeatT=True,
        URLReference="textures/wall.png",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_EXTERNAL_REFERENCE_FORBIDDEN"


def test_analyze_rejects_ifc2x3_external_image_texture(tmp_path: Path) -> None:
    source = tmp_path / "ifc2x3-external-texture.ifc"
    model, _, _, _ = _build_geometric_model(source, version="IFC2X3")
    model.create_entity(
        "IfcImageTexture",
        RepeatS=True,
        RepeatT=True,
        UrlReference="textures/wall.png",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_EXTERNAL_REFERENCE_FORBIDDEN"


def test_analyze_rejects_external_document_information_location(
    tmp_path: Path,
) -> None:
    source = tmp_path / "external-document-information.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcDocumentInformation",
        Identification="DOC-01",
        Name="External document",
        Location="../../etc/passwd",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_EXTERNAL_REFERENCE_FORBIDDEN"


def test_analyze_reports_partial_geometry_failures(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "partial-geometry.ifc"
    model, _, wall, body = _build_geometric_model(source)
    second_wall = ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcWall", name="W-02"
    )
    representation = ifcopenshell.api.run(
        "geometry.add_wall_representation",
        model,
        context=body,
        length=2.0,
        height=2.0,
        thickness=0.2,
    )
    ifcopenshell.api.run(
        "geometry.assign_representation",
        model,
        product=second_wall,
        representation=representation,
    )
    model.write(source)
    original_create_shape = ifcopenshell.geom.create_shape

    def create_shape_with_one_failure(settings, product):
        if product.GlobalId == second_wall.GlobalId:
            raise RuntimeError("unsupported geometry")
        return original_create_shape(settings, product)

    monkeypatch.setattr(
        ifcopenshell.geom,
        "create_shape",
        create_shape_with_one_failure,
    )

    result = analyze_ifc(source)

    assert result.geometric_component_count == 1
    assert result.geometry_failure_ids == (second_wall.GlobalId,)
    assert wall.GlobalId not in result.geometry_failure_ids


def test_analyze_does_not_treat_axis_only_products_as_broken_meshes(
    tmp_path: Path,
) -> None:
    source = tmp_path / "axis-only-product.ifc"
    model, _, wall, _ = _build_geometric_model(source)
    model_context = next(
        context
        for context in model.by_type("IfcGeometricRepresentationContext")
        if not context.is_a("IfcGeometricRepresentationSubContext")
    )
    axis_context = ifcopenshell.api.run(
        "context.add_context",
        model,
        context_type="Model",
        context_identifier="Axis",
        target_view="GRAPH_VIEW",
        parent=model_context,
    )
    beam = ifcopenshell.api.run(
        "root.create_entity", model, ifc_class="IfcBeam", name="Axis only"
    )
    axis = ifcopenshell.api.run(
        "geometry.add_axis_representation",
        model,
        context=axis_context,
        axis=((0.0, 0.0, 0.0), (0.0, 0.0, 5.0)),
    )
    ifcopenshell.api.run(
        "geometry.assign_representation",
        model,
        product=beam,
        representation=axis,
    )
    model.write(source)

    result = analyze_ifc(source)

    assert result.geometric_component_ids == (wall.GlobalId,)
    assert result.geometry_failure_ids == ()
    assert result.non_mesh_representation_ids == (beam.GlobalId,)


def test_analyze_rejects_model_without_declared_units(tmp_path: Path) -> None:
    source = tmp_path / "missing-units.ifc"
    model, project, _, _ = _build_geometric_model(source)
    project.UnitsInContext = None
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_UNITS_INVALID"


def test_analyze_rejects_units_without_length_unit(tmp_path: Path) -> None:
    source = tmp_path / "missing-length-unit.ifc"
    model, project, _, _ = _build_geometric_model(source)
    project.UnitsInContext.Units = tuple(
        unit
        for unit in project.UnitsInContext.Units
        if getattr(unit, "UnitType", None) != "LENGTHUNIT"
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(source)

    assert captured.value.code == "IFC_UNITS_INVALID"


def test_analyze_rejects_a_symlink_source(tmp_path: Path) -> None:
    source = tmp_path / "source.ifc"
    _build_geometric_model(source)
    symlink = tmp_path / "linked.ifc"
    symlink.symlink_to(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(symlink)

    assert captured.value.code == "IFC_SOURCE_UNSAFE"


def test_analyze_enforces_source_and_product_limits(tmp_path: Path) -> None:
    source = tmp_path / "limited.ifc"
    model, _, _, _ = _build_geometric_model(source)
    model.create_entity(
        "IfcWall",
        GlobalId=ifcopenshell.guid.new(),
        Name="W-02",
    )
    model.write(source)

    with pytest.raises(IfcValidationError) as source_error:
        analyze_ifc(
            source,
            limits=IfcAnalysisLimits(max_source_size_bytes=96),
        )
    assert source_error.value.code == "IFC_SOURCE_TOO_LARGE"

    with pytest.raises(IfcValidationError) as product_error:
        analyze_ifc(
            source,
            limits=IfcAnalysisLimits(max_product_count=1),
        )
    assert product_error.value.code == "IFC_PRODUCT_LIMIT_EXCEEDED"


def test_analyze_enforces_total_vertex_limit(tmp_path: Path) -> None:
    source = tmp_path / "vertex-limited.ifc"
    _build_geometric_model(source)

    with pytest.raises(IfcValidationError) as captured:
        analyze_ifc(
            source,
            limits=IfcAnalysisLimits(max_total_vertex_count=1),
        )

    assert captured.value.code == "IFC_GEOMETRY_LIMIT_EXCEEDED"
