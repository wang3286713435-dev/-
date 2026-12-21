from dataclasses import dataclass
import hashlib
import math
import os
from pathlib import Path
from pathlib import PurePosixPath
import re
import stat
from urllib.parse import urlsplit

import ifcopenshell
import ifcopenshell.geom
from ifcopenshell.util.unit import calculate_unit_scale


_COMPRESSED_IFC_GUID = re.compile(r"[0-3][0-9A-Za-z_$]{21}")


@dataclass(frozen=True)
class IfcComponent:
    source_stable_id: str
    ifc_class: str


@dataclass(frozen=True)
class ModelBounds:
    minimum: tuple[float, float, float]
    maximum: tuple[float, float, float]


@dataclass(frozen=True)
class IfcAnalysisLimits:
    max_source_size_bytes: int = 1024 * 1024 * 1024
    max_product_count: int = 1_000_000
    max_total_vertex_count: int = 100_000_000

    def __post_init__(self) -> None:
        if self.max_source_size_bytes < 1:
            raise ValueError("max_source_size_bytes must be positive")
        if self.max_product_count < 1:
            raise ValueError("max_product_count must be positive")
        if self.max_total_vertex_count < 1:
            raise ValueError("max_total_vertex_count must be positive")


@dataclass(frozen=True)
class IfcAnalysis:
    source_checksum: str
    source_size_bytes: int
    schema: str
    project_global_id: str
    components: tuple[IfcComponent, ...]
    unit_scale: float
    geometric_component_count: int
    geometric_component_ids: tuple[str, ...]
    non_mesh_representation_ids: tuple[str, ...]
    geometry_failure_ids: tuple[str, ...]
    bounds: ModelBounds

    @property
    def component_count(self) -> int:
        return len(self.components)


class IfcValidationError(ValueError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


def analyze_ifc(
    source: Path,
    *,
    limits: IfcAnalysisLimits | None = None,
) -> IfcAnalysis:
    limits = limits or IfcAnalysisLimits()
    try:
        source_lstat = source.lstat()
    except OSError as error:
        raise IfcValidationError(
            "IFC_SOURCE_UNSAFE",
            "IFC 源文件不可安全读取",
        ) from error
    if source.is_symlink() or not stat.S_ISREG(source_lstat.st_mode):
        raise IfcValidationError(
            "IFC_SOURCE_UNSAFE",
            "IFC 源文件必须是普通文件且不能是符号链接",
        )
    if source_lstat.st_size > limits.max_source_size_bytes:
        raise IfcValidationError(
            "IFC_SOURCE_TOO_LARGE",
            "IFC 源文件超过当前 Worker 安全上限",
        )
    with source.open("rb") as stream:
        header = stream.read(96)
    if b"ISO-10303-21" not in header:
        raise IfcValidationError("IFC_HEADER_INVALID", "文件不是有效的 IFC STEP 数据")

    try:
        model = ifcopenshell.open(source)
    except Exception as error:
        raise IfcValidationError("IFC_PARSE_FAILED", "IFC 内容无法解析") from error

    projects = model.by_type("IfcProject")
    if len(projects) != 1:
        raise IfcValidationError("IFC_PROJECT_INVALID", "IFC 必须包含唯一项目")
    _validate_global_ids(model)
    unit_assignment = getattr(projects[0], "UnitsInContext", None)
    if not unit_assignment or not getattr(unit_assignment, "Units", None):
        raise IfcValidationError(
            "IFC_UNITS_INVALID",
            "IFC 必须声明项目单位",
        )
    length_units = [
        unit
        for unit in unit_assignment.Units
        if getattr(unit, "UnitType", None) == "LENGTHUNIT"
    ]
    if len(length_units) != 1:
        raise IfcValidationError(
            "IFC_UNITS_INVALID",
            "IFC 必须声明唯一长度单位",
        )
    unit_scale = calculate_unit_scale(model)
    if not math.isfinite(unit_scale) or unit_scale <= 0:
        raise IfcValidationError(
            "IFC_UNITS_INVALID",
            "IFC 项目单位无法换算",
        )
    _reject_forbidden_external_references(model)

    products = tuple(model.by_type("IfcProduct"))
    if len(products) > limits.max_product_count:
        raise IfcValidationError(
            "IFC_PRODUCT_LIMIT_EXCEEDED",
            "IFC 构件数量超过当前 Worker 安全上限",
        )
    components = tuple(
        IfcComponent(product.GlobalId, product.is_a())
        for product in products
        if getattr(product, "GlobalId", None)
    )
    products_with_rep: list[tuple[ifcopenshell.entity_instance, str]] = []
    products_by_express_id: dict[int, tuple[ifcopenshell.entity_instance, str]] = {}
    for product in products:
        if not getattr(product, "Representation", None):
            continue
        stable_id = getattr(product, "GlobalId", None) or f"#{product.id()}"
        entry = (product, stable_id)
        products_with_rep.append(entry)
        products_by_express_id[product.id()] = entry

    settings = ifcopenshell.geom.settings()
    settings.set(settings.USE_WORLD_COORDS, True)
    minimum = [math.inf, math.inf, math.inf]
    maximum = [-math.inf, -math.inf, -math.inf]
    geometric_component_count = 0
    geometric_component_ids: list[str] = []
    non_mesh_representation_ids: list[str] = []
    geometry_failure_ids: list[str] = []
    total_vertex_count = 0
    succeeded_ids: set[str] = set()

    if products_with_rep:
        env_threads = os.environ.get("BIM_LW_GEOM_THREADS")
        try:
            raw_threads = int(env_threads) if env_threads else (os.cpu_count() or 1)
        except ValueError:
            raw_threads = os.cpu_count() or 1
        thread_count = max(1, min(8, raw_threads))
        iterator = ifcopenshell.geom.iterator(settings, model, thread_count)
        if iterator.initialize():
            while True:
                shape = iterator.get()
                matched = products_by_express_id.get(shape.id)
                if matched is not None:
                    _, stable_id = matched
                    if stable_id not in succeeded_ids:
                        shape_vertices = shape.geometry.verts
                        if len(shape_vertices) >= 3 and len(shape_vertices) % 3 == 0:
                            if not all(math.isfinite(value) for value in shape_vertices):
                                raise IfcValidationError(
                                    "IFC_GEOMETRY_INVALID",
                                    "IFC 几何坐标包含无效数值",
                                )
                            vertex_count = len(shape_vertices) // 3
                            total_vertex_count += vertex_count
                            if total_vertex_count > limits.max_total_vertex_count:
                                raise IfcValidationError(
                                    "IFC_GEOMETRY_LIMIT_EXCEEDED",
                                    "IFC 几何顶点数量超过当前 Worker 安全上限",
                                )
                            for axis in range(3):
                                coordinates = shape_vertices[axis::3]
                                minimum[axis] = min(minimum[axis], min(coordinates))
                                maximum[axis] = max(maximum[axis], max(coordinates))
                            succeeded_ids.add(stable_id)
                if not iterator.next():
                    break

    for product, stable_id in products_with_rep:
        if stable_id in succeeded_ids:
            geometric_component_count += 1
            geometric_component_ids.append(stable_id)
        elif _has_mesh_representation(product):
            geometry_failure_ids.append(stable_id)
        else:
            non_mesh_representation_ids.append(stable_id)

    if geometric_component_count == 0:
        raise IfcValidationError("IFC_GEOMETRY_EMPTY", "IFC 不包含可预览几何")

    with source.open("rb") as stream:
        source_checksum = hashlib.file_digest(stream, "sha256").hexdigest()
    current_stat = source.stat()
    if (
        current_stat.st_size != source_lstat.st_size
        or current_stat.st_mtime_ns != source_lstat.st_mtime_ns
    ):
        raise IfcValidationError(
            "IFC_SOURCE_CHANGED",
            "IFC 源文件在分析过程中发生变化",
        )

    return IfcAnalysis(
        source_checksum=source_checksum,
        source_size_bytes=source_lstat.st_size,
        schema=model.schema,
        project_global_id=projects[0].GlobalId,
        components=components,
        unit_scale=unit_scale,
        geometric_component_count=geometric_component_count,
        geometric_component_ids=tuple(geometric_component_ids),
        non_mesh_representation_ids=tuple(non_mesh_representation_ids),
        geometry_failure_ids=tuple(geometry_failure_ids),
        bounds=ModelBounds(
            minimum=tuple(minimum),
            maximum=tuple(maximum),
        ),
    )


def _reject_forbidden_external_references(model: ifcopenshell.file) -> None:
    for reference in _safe_by_type(model, "IfcExternalReference"):
        location = getattr(reference, "Location", None)
        if not location:
            continue
        if reference.is_a("IfcClassificationReference"):
            if _is_safe_classification_location(str(location)):
                continue
        else:
            # The isolated Worker receives one immutable IFC object, not an
            # arbitrary sidecar bundle. Any document/library location would be
            # unresolved at best and a path/network escape at worst.
            raise IfcValidationError(
                "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
                "IFC 包含不允许访问的外部文件或网络引用",
            )
        raise IfcValidationError(
            "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
            "IFC 分类引用不是允许的元数据地址",
        )
    for information in _safe_by_type(model, "IfcExternalInformation"):
        location = getattr(information, "Location", None)
        if not location:
            continue
        if (
            information.is_a("IfcClassification")
            and _is_safe_classification_location(str(location))
        ):
            continue
        raise IfcValidationError(
            "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
            "IFC 包含不允许访问的外部文档或资料库位置",
        )
    for texture in _safe_by_type(model, "IfcImageTexture"):
        if (
            getattr(texture, "URLReference", None)
            or getattr(texture, "UrlReference", None)
        ):
            raise IfcValidationError(
                "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
                "IFC 包含未随模型归档的外部纹理",
            )


def _validate_global_ids(model: ifcopenshell.file) -> None:
    global_ids: list[str] = []
    for root in model.by_type("IfcRoot"):
        global_id = getattr(root, "GlobalId", None)
        if (
            not isinstance(global_id, str)
            or not _COMPRESSED_IFC_GUID.fullmatch(global_id)
        ):
            raise IfcValidationError(
                "IFC_GLOBAL_ID_INVALID",
                "IFC 根对象必须包含合法的压缩 GlobalId",
            )
        global_ids.append(global_id)
    if len(set(global_ids)) != len(global_ids):
        raise IfcValidationError(
            "IFC_GLOBAL_ID_DUPLICATE",
            "IFC 全模型 GlobalId 必须唯一",
        )


def _safe_by_type(
    model: ifcopenshell.file,
    ifc_class: str,
) -> tuple[ifcopenshell.entity_instance, ...]:
    try:
        return tuple(model.by_type(ifc_class))
    except RuntimeError as error:
        # IFC2X3 and IFC4/4X3 expose different external-information entities.
        message = str(error)
        if (
            "Entity with name" in message
            and "not found in schema" in message
        ):
            return ()
        raise IfcValidationError(
            "IFC_EXTERNAL_SCAN_FAILED",
            "IFC 外部引用安全扫描失败",
        ) from error


def _is_forbidden_external_location(value: str) -> bool:
    normalized = value.strip().replace("\\", "/")
    if not normalized:
        return False
    if normalized.startswith(("/", "//")):
        return True
    if re.match(r"^[A-Za-z]:/", normalized):
        return True
    if ".." in PurePosixPath(normalized).parts:
        return True
    return urlsplit(normalized).scheme.lower() in {
        "file",
        "ftp",
        "http",
        "https",
        "smb",
    }


def _is_safe_classification_location(value: str) -> bool:
    normalized = value.strip().replace("\\", "/")
    if not normalized:
        return True
    if _is_forbidden_external_location(normalized):
        return urlsplit(normalized).scheme.lower() in {"http", "https"}
    return urlsplit(normalized).scheme.lower() == "urn"


def _has_mesh_representation(product: ifcopenshell.entity_instance) -> bool:
    representation = getattr(product, "Representation", None)
    if not representation:
        return False
    return any(
        _representation_contains_mesh(candidate, seen=set())
        for candidate in representation.Representations
    )


def _representation_contains_mesh(
    representation: ifcopenshell.entity_instance,
    *,
    seen: set[int],
) -> bool:
    if representation.id() in seen:
        return False
    seen.add(representation.id())
    identifier = str(
        getattr(representation, "RepresentationIdentifier", "") or ""
    ).lower()
    representation_type = str(
        getattr(representation, "RepresentationType", "") or ""
    ).lower()
    if identifier == "body":
        return True
    if any(
        token in representation_type
        for token in (
            "brep",
            "csg",
            "clipping",
            "mesh",
            "solid",
            "surface",
            "swept",
            "tessellation",
        )
    ):
        return True
    for item in getattr(representation, "Items", ()):
        if not item.is_a("IfcMappedItem"):
            continue
        mapped = getattr(
            getattr(item, "MappingSource", None),
            "MappedRepresentation",
            None,
        )
        if mapped and _representation_contains_mesh(mapped, seen=seen):
            return True
    return False
