import hashlib
import ifcopenshell
import json
import os
from pathlib import Path
import shutil
import tempfile
from typing import Any

from zhuoyu_ifc_worker.analysis import IfcAnalysis
from zhuoyu_ifc_worker.runtime import require_immutable_worker_build_id


def write_analysis_artifacts(
    analysis: IfcAnalysis,
    *,
    output_directory: Path,
    worker_build_id: str,
) -> Path:
    worker_build_id = require_immutable_worker_build_id(worker_build_id)
    output_directory = output_directory.resolve()
    output_directory.parent.mkdir(parents=True, exist_ok=True)
    lock_directory = output_directory.parent / f".{output_directory.name}.lock"
    try:
        lock_directory.mkdir()
    except FileExistsError as error:
        raise FileExistsError(
            f"artifact run is already being published: {output_directory}"
        ) from error
    staging_directory: Path | None = None
    try:
        if output_directory.exists():
            raise FileExistsError(
                f"artifact run already exists: {output_directory}"
            )
        staging_directory = Path(
            tempfile.mkdtemp(
                prefix=f".{output_directory.name}.",
                dir=output_directory.parent,
            )
        )
        _write_analysis_artifacts_to_staging(
            analysis,
            staging_directory=staging_directory,
            worker_build_id=worker_build_id,
        )
        os.rename(staging_directory, output_directory)
        staging_directory = None
        return output_directory / "manifest.json"
    finally:
        if staging_directory is not None:
            shutil.rmtree(staging_directory, ignore_errors=True)
        lock_directory.rmdir()


def _write_analysis_artifacts_to_staging(
    analysis: IfcAnalysis,
    *,
    staging_directory: Path,
    worker_build_id: str,
) -> None:
    artifacts = _write_json_artifacts(
        staging_directory,
        _analysis_payloads(analysis),
    )

    converter = {
        "name": "IFCOPENSHELL",
        "version": ifcopenshell.version,
    }
    converter["workerBuildId"] = worker_build_id

    manifest = {
        "manifestSchemaVersion": "bim-lw-ifc-analysis/1",
        "profile": "IFC_OPEN_SHELL_ANALYSIS_V1",
        "stage": "IFC_ANALYSIS",
        "publicationState": "CANDIDATE_UNBOUND",
        "readyForBimView": False,
        "converter": converter,
        "source": {
            "format": "IFC",
            "ifcSchema": analysis.schema,
            "checksum": analysis.source_checksum,
            "sizeBytes": analysis.source_size_bytes,
        },
        "artifacts": artifacts,
    }
    (staging_directory / "manifest.json").write_bytes(_json_bytes(manifest))


def _analysis_payloads(
    analysis: IfcAnalysis,
) -> tuple[tuple[str, str, dict[str, Any]], ...]:
    return (
        (
            "MODEL_METADATA",
            "model-metadata.json",
            {
                "schema": analysis.schema,
                "unitScale": analysis.unit_scale,
                "componentCount": analysis.component_count,
                "geometricComponentCount": analysis.geometric_component_count,
                "geometricComponentIds": list(
                    analysis.geometric_component_ids
                ),
                "nonMeshRepresentationCount": len(
                    analysis.non_mesh_representation_ids
                ),
                "bounds": {
                    "minimum": analysis.bounds.minimum,
                    "maximum": analysis.bounds.maximum,
                },
            },
        ),
        (
            "COMPONENT_INDEX",
            "component-index.json",
            {
                "sourceSystem": "IFC_GLOBAL_ID",
                "components": [
                    {
                        "sourceStableId": component.source_stable_id,
                        "ifcClass": component.ifc_class,
                    }
                    for component in analysis.components
                ],
            },
        ),
        (
            "QUALITY_REPORT",
            "quality-report.json",
            {
                "status": (
                    "PASS" if not analysis.geometry_failure_ids else "WARN"
                ),
                "geometryNonEmpty": analysis.geometric_component_count > 0,
                "geometryComplete": not analysis.geometry_failure_ids,
                "stableIdsUnique": True,
                "geometryFailureCount": len(analysis.geometry_failure_ids),
                "geometryFailureIds": list(analysis.geometry_failure_ids),
                "meshRepresentationGeometryFailureIds": list(
                    analysis.geometry_failure_ids
                ),
                "geometryFailureClassification": (
                    "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1"
                ),
            },
        ),
    )


def _write_json_artifacts(
    directory: Path,
    payloads: tuple[tuple[str, str, dict[str, Any]], ...],
) -> list[dict[str, Any]]:
    artifacts: list[dict[str, Any]] = []
    for slot, relative_path, payload in payloads:
        content = _json_bytes(payload)
        (directory / relative_path).write_bytes(content)
        artifacts.append(
            {
                "slot": slot,
                "path": relative_path,
                "mimeType": "application/json",
                "checksum": hashlib.sha256(content).hexdigest(),
                "sizeBytes": len(content),
            }
        )
    return artifacts


def _json_bytes(value: object) -> bytes:
    return (
        json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    ).encode("utf-8")
