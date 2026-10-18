import hashlib
import ifcopenshell
import os
from pathlib import Path
import shutil
import tempfile
from typing import Any

from zhuoyu_ifc_worker.analysis import (
    IfcAnalysisLimits,
    analyze_ifc,
)
from zhuoyu_ifc_worker.artifacts import (
    _analysis_payloads,
    _json_bytes,
    _write_json_artifacts,
)
from zhuoyu_ifc_worker.quick3d import (
    Quick3dPreset,
    write_quick_3d,
)
from zhuoyu_ifc_worker.sandbox import (
    resolve_attempt_root,
    resolve_input_file,
    resolve_output_path,
)
from zhuoyu_ifc_worker.runtime import require_immutable_worker_build_id
from zhuoyu_ifc_worker.snapshot import (
    SourceSnapshotError,
    create_private_source_snapshot,
    verify_private_source_snapshot,
)
from zhuoyu_ifc_worker.thumbnail import render_glb_thumbnail

def build_quick_3d_artifact_set(
    attempt_root: Path,
    *,
    source_relative_path: str | Path,
    output_relative_directory: str | Path,
    preset: Quick3dPreset = Quick3dPreset.BALANCED,
    thread_count: int = 1,
    limits: IfcAnalysisLimits | None = None,
    worker_build_id: str | None = None,
) -> Path:
    worker_build_id = require_immutable_worker_build_id(worker_build_id)
    attempt_root = resolve_attempt_root(attempt_root)
    source = resolve_input_file(attempt_root, source_relative_path)
    output_directory = resolve_output_path(
        attempt_root,
        output_relative_directory,
    )
    lock_directory = output_directory.parent / f".{output_directory.name}.lock"
    try:
        lock_directory.mkdir()
    except FileExistsError as error:
        raise FileExistsError(
            f"artifact set is already being generated: {output_directory}"
        ) from error

    staging_directory: Path | None = None
    snapshot_directory: Path | None = None
    try:
        if output_directory.exists():
            raise FileExistsError(
                f"artifact set already exists: {output_directory}"
            )
        staging_directory = Path(
            tempfile.mkdtemp(
                prefix=f".{output_directory.name}.",
                dir=output_directory.parent,
            )
        )
        snapshot_directory = Path(
            tempfile.mkdtemp(
                prefix=".bim-lw-input.",
                dir=output_directory.parent,
            )
        )
        effective_limits = limits or IfcAnalysisLimits()
        snapshot = create_private_source_snapshot(
            source,
            snapshot_directory,
            max_size_bytes=effective_limits.max_source_size_bytes,
        )
        analysis = analyze_ifc(snapshot.path, limits=effective_limits)
        if (
            analysis.source_checksum != snapshot.checksum
            or analysis.source_size_bytes != snapshot.size_bytes
        ):
            raise SourceSnapshotError(
                "IFC_SNAPSHOT_ANALYSIS_MISMATCH",
                "IFC 分析结果与私有快照不一致",
            )
        verify_private_source_snapshot(snapshot)
        quick3d_path = staging_directory / "quick-3d.glb"
        quick3d = write_quick_3d(
            snapshot.path,
            analysis=analysis,
            output_path=quick3d_path,
            preset=preset,
            thread_count=thread_count,
        )
        verify_private_source_snapshot(snapshot)
        artifacts = [
            {
                "slot": "QUICK_3D_MODEL",
                "path": quick3d_path.name,
                "mimeType": "model/gltf-binary",
                "checksum": quick3d.checksum,
                "sizeBytes": quick3d.size_bytes,
            },
            *_write_json_artifacts(
                staging_directory,
                _analysis_payloads(analysis),
            ),
        ]
        thumbnail_path = staging_directory / "thumbnail.png"
        thumbnail = render_glb_thumbnail(
            staging_directory,
            glb_relative_path=quick3d_path.name,
            expected_glb_checksum=quick3d.checksum,
            output_relative_path=thumbnail_path.name,
        )
        artifacts.append(
            {
                "slot": "THUMBNAIL_IMAGE",
                "path": thumbnail_path.name,
                "mimeType": "image/png",
                "checksum": thumbnail.checksum,
                "sizeBytes": thumbnail.size_bytes,
                "profile": thumbnail.profile,
                "width": thumbnail.width,
                "height": thumbnail.height,
            }
        )
        config = {
            "preset": preset.profile_name,
            "linearDeflection": preset.linear_deflection,
            "angularDeflection": preset.angular_deflection,
            "dimensionality": "SURFACES_AND_SOLIDS",
            "threadCount": thread_count,
        }
        config["thumbnail"] = {
            "profile": thumbnail.profile,
            "width": thumbnail.width,
            "height": thumbnail.height,
        }
        manifest = _quick_3d_manifest(
            analysis=analysis,
            artifacts=artifacts,
            config=config,
            mapped_geometry_components=quick3d.unique_component_count,
            ready_for_thumbnail=True,
            worker_build_id=worker_build_id,
        )
        (staging_directory / "manifest.json").write_bytes(
            _json_bytes(manifest)
        )
        os.rename(staging_directory, output_directory)
        staging_directory = None
        return output_directory / "manifest.json"
    finally:
        if snapshot_directory is not None:
            shutil.rmtree(snapshot_directory, ignore_errors=True)
        if staging_directory is not None:
            shutil.rmtree(staging_directory, ignore_errors=True)
        lock_directory.rmdir()


def _quick_3d_manifest(
    *,
    analysis,
    artifacts: list[dict[str, Any]],
    config: dict[str, Any],
    mapped_geometry_components: int,
    ready_for_thumbnail: bool,
    worker_build_id: str,
) -> dict[str, Any]:
    config_hash = hashlib.sha256(_json_bytes(config)).hexdigest()
    return {
        "manifestSchemaVersion": "bim-lw-artifact-set/1",
        "checksumAlgorithm": "SHA-256",
        "profile": "QUICK_3D",
        "publicationState": "CANDIDATE_UNBOUND",
        "readyForThumbnail": ready_for_thumbnail,
        "readyForQuick3d": True,
        "readyForBimView": False,
        "binding": {
            "state": "UNBOUND_CANDIDATE",
            "revisionId": None,
            "artifactSetId": None,
        },
        "converter": {
            "name": "IFCOPENSHELL",
            "version": ifcopenshell.version,
            "workerBuildId": worker_build_id,
        },
        "config": {
            "hash": config_hash,
            "parameters": config,
        },
        "source": {
            "format": "IFC",
            "ifcSchema": analysis.schema,
            "checksum": analysis.source_checksum,
            "sizeBytes": analysis.source_size_bytes,
        },
        "componentCoverage": {
            "expectedGeometryComponents": analysis.geometric_component_count,
            "mappedGeometryComponents": mapped_geometry_components,
            "complete": (
                mapped_geometry_components
                == analysis.geometric_component_count
                and not analysis.geometry_failure_ids
            ),
        },
        "artifacts": artifacts,
    }
