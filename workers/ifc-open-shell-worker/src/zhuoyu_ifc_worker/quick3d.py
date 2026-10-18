from dataclasses import dataclass
from enum import Enum
import hashlib
import json
import os
from pathlib import Path
import struct
import tempfile
from typing import Any

import ifcopenshell
import ifcopenshell.geom
import ifcopenshell.ifcopenshell_wrapper

from zhuoyu_ifc_worker.analysis import IfcAnalysis


class Quick3dPreset(Enum):
    FAST = ("IFC_QUICK_3D_FAST_V1", 0.02, 0.7)
    BALANCED = ("IFC_QUICK_3D_BALANCED_V1", 0.005, 0.5)

    @property
    def profile_name(self) -> str:
        return self.value[0]

    @property
    def linear_deflection(self) -> float:
        return self.value[1]

    @property
    def angular_deflection(self) -> float:
        return self.value[2]


@dataclass(frozen=True)
class Quick3dResult:
    preset: str
    checksum: str
    size_bytes: int
    node_count: int
    unique_component_count: int


class Quick3dGenerationError(RuntimeError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


def write_quick_3d(
    source: Path,
    *,
    analysis: IfcAnalysis,
    output_path: Path,
    preset: Quick3dPreset = Quick3dPreset.BALANCED,
    thread_count: int = 1,
) -> Quick3dResult:
    if thread_count < 1 or thread_count > 8:
        raise ValueError("thread_count must be between 1 and 8")
    if analysis.geometry_failure_ids:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_SOURCE_INCOMPLETE",
            "IFC 几何分析不完整，不能发布快速三维产物",
        )
    _verify_source_fingerprint(source, analysis)

    output_path = output_path.resolve()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    lock_directory = output_path.parent / f".{output_path.name}.lock"
    try:
        lock_directory.mkdir()
    except FileExistsError as error:
        raise FileExistsError(
            f"quick 3D artifact is already being generated: {output_path}"
        ) from error

    temporary_path: Path | None = None
    try:
        if output_path.exists():
            raise FileExistsError(
                f"quick 3D artifact already exists: {output_path}"
            )
        descriptor, raw_temporary_path = tempfile.mkstemp(
            prefix=f".{output_path.stem}.",
            suffix=".glb",
            dir=output_path.parent,
        )
        os.close(descriptor)
        temporary_path = Path(raw_temporary_path)
        _serialize_glb(
            source,
            output_path=temporary_path,
            preset=preset,
            thread_count=thread_count,
        )
        document, node_count, component_count = _validate_glb(
            temporary_path,
            expected_component_ids=set(analysis.geometric_component_ids),
        )
        del document
        size_bytes = temporary_path.stat().st_size
        with temporary_path.open("rb") as stream:
            checksum = hashlib.file_digest(stream, "sha256").hexdigest()
        os.rename(temporary_path, output_path)
        temporary_path = None
        return Quick3dResult(
            preset=preset.profile_name,
            checksum=checksum,
            size_bytes=size_bytes,
            node_count=node_count,
            unique_component_count=component_count,
        )
    finally:
        if temporary_path is not None:
            temporary_path.unlink(missing_ok=True)
        lock_directory.rmdir()


def _serialize_glb(
    source: Path,
    *,
    output_path: Path,
    preset: Quick3dPreset,
    thread_count: int,
) -> None:
    try:
        model = ifcopenshell.open(source)
        geometry_settings = ifcopenshell.geom.settings()
        geometry_settings.set(
            "dimensionality",
            ifcopenshell.ifcopenshell_wrapper.SURFACES_AND_SOLIDS,
        )
        geometry_settings.set("apply-default-materials", True)
        geometry_settings.set(
            "mesher-linear-deflection",
            preset.linear_deflection,
        )
        geometry_settings.set(
            "mesher-angular-deflection",
            preset.angular_deflection,
        )
        serializer_settings = ifcopenshell.geom.serializer_settings()
        serializer_settings.set("use-element-guids", True)
        serializer = ifcopenshell.geom.serializers.gltf(
            str(output_path),
            geometry_settings,
            serializer_settings,
        )
        serializer.setFile(model)
        serializer.setUnitNameAndMagnitude("METER", 1.0)
        serializer.writeHeader()
        iterator = ifcopenshell.geom.iterator(
            geometry_settings,
            model,
            thread_count,
        )
        written_count = 0
        if iterator.initialize():
            while True:
                serializer.write(iterator.get())
                written_count += 1
                if not iterator.next():
                    break
        serializer.finalize()
    except Exception as error:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_SERIALIZE_FAILED",
            "IFC 快速三维产物生成失败",
        ) from error
    if written_count == 0:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_EMPTY",
            "IFC 快速三维产物不包含几何",
        )


def _validate_glb(
    path: Path,
    *,
    expected_component_ids: set[str],
) -> tuple[dict[str, Any], int, int]:
    try:
        with path.open("rb") as stream:
            header = stream.read(20)
            if len(header) != 20:
                raise ValueError("truncated GLB header")
            magic, version, total_length = struct.unpack_from("<4sII", header, 0)
            json_length, json_chunk_type = struct.unpack_from("<II", header, 12)
            if magic != b"glTF" or version != 2:
                raise ValueError("unsupported GLB header")
            if total_length != path.stat().st_size:
                raise ValueError("GLB size mismatch")
            if json_chunk_type != 0x4E4F534A or json_length <= 0:
                raise ValueError("missing GLB JSON chunk")
            document = json.loads(
                stream.read(json_length).decode("utf-8").rstrip("\x00 ")
            )
    except Exception as error:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_INVALID",
            "IFC 快速三维产物校验失败",
        ) from error

    nodes = document.get("nodes")
    meshes = document.get("meshes")
    if not isinstance(nodes, list) or not nodes:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_EMPTY",
            "IFC 快速三维产物没有节点",
        )
    if not isinstance(meshes, list) or not meshes:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_EMPTY",
            "IFC 快速三维产物没有网格",
        )
    node_names = {
        node.get("name")
        for node in nodes
        if isinstance(node, dict) and isinstance(node.get("name"), str)
    }
    if not node_names or node_names != expected_component_ids:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_COMPONENT_ID_MISMATCH",
            "快速三维节点未完整映射 IFC 几何构件身份",
        )
    if any(
        isinstance(resource, dict) and resource.get("uri")
        for key in ("buffers", "images")
        for resource in document.get(key, [])
        if isinstance(document.get(key), list)
    ):
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_EXTERNAL_RESOURCE",
            "快速三维产物必须是自包含 GLB",
        )
    return document, len(nodes), len(node_names)


def _verify_source_fingerprint(source: Path, analysis: IfcAnalysis) -> None:
    try:
        source_lstat = source.lstat()
    except OSError as error:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_SOURCE_CHANGED",
            "IFC 源文件不可安全读取",
        ) from error
    if source.is_symlink() or source_lstat.st_size != analysis.source_size_bytes:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_SOURCE_CHANGED",
            "IFC 源文件与分析阶段不一致",
        )
    with source.open("rb") as stream:
        checksum = hashlib.file_digest(stream, "sha256").hexdigest()
    if checksum != analysis.source_checksum:
        raise Quick3dGenerationError(
            "IFC_QUICK_3D_SOURCE_CHANGED",
            "IFC 源文件与分析阶段不一致",
        )
