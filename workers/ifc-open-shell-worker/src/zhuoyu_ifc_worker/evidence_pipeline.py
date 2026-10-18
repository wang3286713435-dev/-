from pathlib import Path
import shutil
import tempfile

from zhuoyu_ifc_worker.analysis import IfcAnalysisLimits, analyze_ifc
from zhuoyu_ifc_worker.artifacts import write_analysis_artifacts
from zhuoyu_ifc_worker.runtime import require_immutable_worker_build_id
from zhuoyu_ifc_worker.sandbox import (
    resolve_attempt_root,
    resolve_input_file,
    resolve_output_path,
)
from zhuoyu_ifc_worker.snapshot import (
    SourceSnapshotError,
    create_private_source_snapshot,
    verify_private_source_snapshot,
)


def build_analysis_evidence_set(
    attempt_root: Path,
    *,
    source_relative_path: str | Path,
    output_relative_directory: str | Path,
    limits: IfcAnalysisLimits | None = None,
    worker_build_id: str | None = None,
) -> Path:
    immutable_worker_build_id = require_immutable_worker_build_id(
        worker_build_id
    )
    root = resolve_attempt_root(attempt_root)
    source = resolve_input_file(root, source_relative_path)
    output_directory = resolve_output_path(
        root,
        output_relative_directory,
    )
    snapshot_directory = Path(
        tempfile.mkdtemp(
            prefix=".bim-lw-input.",
        )
    )
    try:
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
        manifest_path = write_analysis_artifacts(
            analysis,
            output_directory=output_directory,
            worker_build_id=immutable_worker_build_id,
        )
        return manifest_path
    finally:
        shutil.rmtree(snapshot_directory, ignore_errors=True)
