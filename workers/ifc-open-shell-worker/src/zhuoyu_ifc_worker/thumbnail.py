from dataclasses import dataclass
import binascii
import hashlib
import json
import math
import os
from pathlib import Path
import stat
import struct
import tempfile
import time
from typing import Any
import zlib

from zhuoyu_ifc_worker.sandbox import (
    resolve_attempt_root,
    resolve_input_file,
    resolve_output_path,
)


_GLB_MAGIC = b"glTF"
_GLB_VERSION = 2
_JSON_CHUNK = 0x4E4F534A
_MAX_JSON_BYTES = 64 * 1024 * 1024
_RENDER_SIZE = 1024
_OUTPUT_SIZE = 512
_BOX_EDGES = (
    (0, 1),
    (0, 2),
    (0, 4),
    (1, 3),
    (1, 5),
    (2, 3),
    (2, 6),
    (3, 7),
    (4, 5),
    (4, 6),
    (5, 7),
    (6, 7),
)


@dataclass(frozen=True)
class ThumbnailResult:
    profile: str
    checksum: str
    size_bytes: int
    width: int
    height: int


@dataclass(frozen=True)
class ThumbnailLimits:
    max_glb_bytes: int = 512 * 1024 * 1024
    max_nodes: int = 20_000
    max_primitives: int = 10_000
    max_boxes: int = 10_000
    max_wall_clock_seconds: float = 30.0
    max_output_bytes: int = 4 * 1024 * 1024

    def __post_init__(self) -> None:
        if self.max_glb_bytes < 20:
            raise ValueError("max_glb_bytes must be at least 20")
        if self.max_nodes < 1:
            raise ValueError("max_nodes must be positive")
        if self.max_primitives < 1:
            raise ValueError("max_primitives must be positive")
        if self.max_boxes < 1:
            raise ValueError("max_boxes must be positive")
        if self.max_wall_clock_seconds <= 0:
            raise ValueError("max_wall_clock_seconds must be positive")
        if self.max_output_bytes < 1:
            raise ValueError("max_output_bytes must be positive")


_monotonic = time.monotonic


@dataclass(frozen=True)
class _Deadline:
    expires_at: float

    @classmethod
    def start(cls, seconds: float) -> "_Deadline":
        return cls(_monotonic() + seconds)

    def check(self) -> None:
        if _monotonic() > self.expires_at:
            raise ThumbnailGenerationError(
                "THUMBNAIL_TIMEOUT",
                "缩略图生成超过允许时长",
            )


class ThumbnailGenerationError(RuntimeError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


def render_glb_thumbnail(
    attempt_root: Path,
    *,
    glb_relative_path: str | Path,
    expected_glb_checksum: str,
    output_relative_path: str | Path,
    limits: ThumbnailLimits | None = None,
) -> ThumbnailResult:
    _require_sha256(expected_glb_checksum)
    limits = limits or ThumbnailLimits()
    deadline = _Deadline.start(limits.max_wall_clock_seconds)
    attempt_root = resolve_attempt_root(attempt_root)
    glb = resolve_input_file(attempt_root, glb_relative_path)
    output = resolve_output_path(attempt_root, output_relative_path)

    lock_directory = output.parent / f".{output.name}.lock"
    try:
        lock_directory.mkdir()
    except FileExistsError as error:
        raise FileExistsError(
            f"thumbnail is already being generated: {output}"
        ) from error

    temporary_path: Path | None = None
    input_descriptor: int | None = None
    try:
        if output.exists():
            raise FileExistsError(f"thumbnail already exists: {output}")
        input_descriptor, opened_stat = _open_pinned_glb(
            glb,
            maximum_size=limits.max_glb_bytes,
        )
        document, checksum = _read_glb_json(
            input_descriptor,
            total_length=opened_stat.st_size,
            deadline=deadline,
        )
        deadline.check()
        if checksum != expected_glb_checksum.lower():
            raise ThumbnailGenerationError(
                "THUMBNAIL_INPUT_MISMATCH",
                "缩略图输入与 QUICK_3D 产物不一致",
            )
        boxes = _read_component_boxes(
            document,
            limits=limits,
            deadline=deadline,
        )
        deadline.check()
        png = _render_boxes_png(boxes, deadline=deadline)
        deadline.check()
        if len(png) > limits.max_output_bytes:
            raise ThumbnailGenerationError(
                "THUMBNAIL_OUTPUT_LIMIT",
                "缩略图输出大小超过限制",
            )
        if not _same_file_identity(
            opened_stat,
            os.fstat(input_descriptor),
        ):
            raise ThumbnailGenerationError(
                "THUMBNAIL_INPUT_CHANGED",
                "缩略图渲染期间 QUICK_3D 产物发生变化",
            )
        output_descriptor, raw_temporary_path = tempfile.mkstemp(
            prefix=f".{output.stem}.",
            suffix=".png",
            dir=output.parent,
        )
        temporary_path = Path(raw_temporary_path)
        with os.fdopen(output_descriptor, "wb", closefd=True) as stream:
            stream.write(png)
            stream.flush()
            os.fsync(stream.fileno())
        checksum = hashlib.sha256(png).hexdigest()
        os.rename(temporary_path, output)
        temporary_path = None
        return ThumbnailResult(
            profile="SOFTWARE_GLTF_BOUNDS_THUMBNAIL_V1",
            checksum=checksum,
            size_bytes=len(png),
            width=_OUTPUT_SIZE,
            height=_OUTPUT_SIZE,
        )
    finally:
        if input_descriptor is not None:
            os.close(input_descriptor)
        if temporary_path is not None:
            temporary_path.unlink(missing_ok=True)
        lock_directory.rmdir()


def _read_component_boxes(
    document: dict[str, Any],
    *,
    limits: ThumbnailLimits,
    deadline: _Deadline,
) -> list[tuple[tuple[float, float, float], ...]]:
    buffers = _list(document, "buffers")
    images = document.get("images", [])
    if not isinstance(images, list):
        _invalid_glb()
    if any(
        isinstance(item, dict) and item.get("uri") is not None
        for item in (*buffers, *images)
    ):
        raise ThumbnailGenerationError(
            "THUMBNAIL_EXTERNAL_RESOURCE",
            "缩略图输入不得引用外部资源",
        )
    nodes = _list(document, "nodes")
    meshes = _list(document, "meshes")
    accessors = _list(document, "accessors")
    if len(nodes) > limits.max_nodes:
        raise ThumbnailGenerationError(
            "THUMBNAIL_COMPLEXITY_LIMIT",
            "缩略图节点数量超过限制",
        )
    _validate_primitive_budget(
        meshes,
        limits.max_primitives,
        deadline=deadline,
    )
    roots = _scene_roots(document, len(nodes))
    parent_counts = [0] * len(nodes)
    for node_offset, node in enumerate(nodes):
        if node_offset % 256 == 0:
            deadline.check()
        if not isinstance(node, dict):
            _invalid_glb()
        for child in _indices(node.get("children", []), len(nodes)):
            parent_counts[child] += 1
            if parent_counts[child] > 1:
                _invalid_glb()
    if any(parent_counts[root] for root in roots):
        _invalid_glb()

    states = [0] * len(nodes)
    boxes: list[tuple[tuple[float, float, float], ...]] = []

    identity = (
        1.0,
        0.0,
        0.0,
        0.0,
        0.0,
        1.0,
        0.0,
        0.0,
        0.0,
        0.0,
        1.0,
        0.0,
        0.0,
        0.0,
        0.0,
        1.0,
    )
    visited_count = 0
    for root in roots:
        stack: list[tuple[int, tuple[float, ...], bool]] = [
            (root, identity, False)
        ]
        while stack:
            visited_count += 1
            if visited_count % 256 == 0:
                deadline.check()
            node_index, parent_matrix, exiting = stack.pop()
            if exiting:
                states[node_index] = 2
                continue
            if states[node_index] == 1:
                _invalid_glb()
            if states[node_index] == 2:
                continue
            states[node_index] = 1
            node = nodes[node_index]
            local_matrix = _node_matrix(node)
            world_matrix = _matrix_multiply(parent_matrix, local_matrix)
            mesh_index = node.get("mesh")
            if mesh_index is not None:
                if (
                    not isinstance(mesh_index, int)
                    or not 0 <= mesh_index < len(meshes)
                ):
                    _invalid_glb()
                for bounds in _mesh_bounds(
                    meshes[mesh_index],
                    accessors,
                ):
                    if len(boxes) >= limits.max_boxes:
                        raise ThumbnailGenerationError(
                            "THUMBNAIL_COMPLEXITY_LIMIT",
                            "缩略图构件数量超过限制",
                        )
                    boxes.append(
                        tuple(
                            _transform_point(world_matrix, corner)
                            for corner in _bounds_corners(bounds)
                        )
                    )
            children = _indices(node.get("children", []), len(nodes))
            stack.append((node_index, world_matrix, True))
            stack.extend(
                (child, world_matrix, False)
                for child in reversed(children)
            )
    if any(state == 1 for state in states):
        _invalid_glb()
    if not boxes:
        raise ThumbnailGenerationError(
            "THUMBNAIL_NO_GEOMETRY",
            "QUICK_3D 产物没有可绘制构件",
        )
    return boxes


def _validate_primitive_budget(
    meshes: list[Any],
    maximum: int,
    *,
    deadline: _Deadline,
) -> None:
    count = 0
    for mesh_index, mesh in enumerate(meshes):
        if mesh_index % 256 == 0:
            deadline.check()
        if not isinstance(mesh, dict):
            _invalid_glb()
        primitives = mesh.get("primitives")
        if not isinstance(primitives, list) or not primitives:
            _invalid_glb()
        count += len(primitives)
        if count > maximum:
            raise ThumbnailGenerationError(
                "THUMBNAIL_COMPLEXITY_LIMIT",
                "缩略图网格片段数量超过限制",
            )


def _open_pinned_glb(
    path: Path,
    *,
    maximum_size: int,
) -> tuple[int, os.stat_result]:
    source_stat = path.lstat()
    if not stat.S_ISREG(source_stat.st_mode):
        _invalid_glb()
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    descriptor = os.open(path, flags)
    try:
        opened_stat = os.fstat(descriptor)
        if (
            not stat.S_ISREG(opened_stat.st_mode)
            or opened_stat.st_dev != source_stat.st_dev
            or opened_stat.st_ino != source_stat.st_ino
        ):
            _invalid_glb()
        if opened_stat.st_size < 20 or opened_stat.st_size > maximum_size:
            raise ThumbnailGenerationError(
                "THUMBNAIL_INPUT_LIMIT",
                "QUICK_3D 产物大小超过缩略图处理限制",
            )
        return descriptor, opened_stat
    except BaseException:
        os.close(descriptor)
        raise


def _read_glb_json(
    descriptor: int,
    *,
    total_length: int,
    deadline: _Deadline,
) -> tuple[dict[str, Any], str]:
    digest = hashlib.sha256()
    os.lseek(descriptor, 0, os.SEEK_SET)
    with os.fdopen(descriptor, "rb", closefd=False) as stream:
        header = _read_and_hash(stream, 12, digest)
        if len(header) != 12 or header[:4] != _GLB_MAGIC:
            _invalid_glb()
        version, declared_total_length = struct.unpack("<II", header[4:12])
        if (
            version != _GLB_VERSION
            or declared_total_length != total_length
        ):
            _invalid_glb()
        json_payload: bytes | None = None
        position = 12
        while position < total_length:
            deadline.check()
            chunk_header = _read_and_hash(stream, 8, digest)
            if len(chunk_header) != 8:
                _invalid_glb()
            chunk_length, chunk_type = struct.unpack(
                "<II",
                chunk_header,
            )
            position += 8
            if (
                chunk_length % 4 != 0
                or chunk_length > total_length - position
            ):
                _invalid_glb()
            if chunk_type == _JSON_CHUNK:
                if json_payload is not None or chunk_length > _MAX_JSON_BYTES:
                    _invalid_glb()
                json_payload = _read_and_hash(stream, chunk_length, digest)
                if len(json_payload) != chunk_length:
                    _invalid_glb()
            else:
                remaining = chunk_length
                while remaining:
                    deadline.check()
                    block = _read_and_hash(
                        stream,
                        min(remaining, 1024 * 1024),
                        digest,
                    )
                    if not block:
                        _invalid_glb()
                    remaining -= len(block)
            position += chunk_length
        if position != total_length or json_payload is None:
            _invalid_glb()
        if stream.read(1):
            _invalid_glb()
    try:
        document = json.loads(
            json_payload.rstrip(b"\x00 ").decode("utf-8")
        )
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise ThumbnailGenerationError(
            "THUMBNAIL_GLTF_INVALID",
            "QUICK_3D 产物格式无效",
        ) from error
    if not isinstance(document, dict):
        _invalid_glb()
    asset = document.get("asset")
    if not isinstance(asset, dict) or asset.get("version") != "2.0":
        _invalid_glb()
    return document, digest.hexdigest()


def _read_and_hash(stream, length: int, digest) -> bytes:
    content = stream.read(length)
    digest.update(content)
    return content


def _same_file_identity(
    before: os.stat_result,
    after: os.stat_result,
) -> bool:
    return (
        stat.S_ISREG(after.st_mode)
        and before.st_dev == after.st_dev
        and before.st_ino == after.st_ino
        and before.st_size == after.st_size
        and before.st_mtime_ns == after.st_mtime_ns
        and before.st_ctime_ns == after.st_ctime_ns
    )


def _scene_roots(document: dict[str, Any], node_count: int) -> list[int]:
    scenes = _list(document, "scenes")
    scene_index = document.get("scene", 0)
    if (
        not isinstance(scene_index, int)
        or not 0 <= scene_index < len(scenes)
        or not isinstance(scenes[scene_index], dict)
    ):
        _invalid_glb()
    roots = _indices(scenes[scene_index].get("nodes", []), node_count)
    if not roots or len(set(roots)) != len(roots):
        _invalid_glb()
    return roots


def _mesh_bounds(
    mesh: Any,
    accessors: list[Any],
) -> list[tuple[tuple[float, float, float], tuple[float, float, float]]]:
    if not isinstance(mesh, dict):
        _invalid_glb()
    primitives = mesh.get("primitives")
    if not isinstance(primitives, list) or not primitives:
        _invalid_glb()
    result = []
    for primitive in primitives:
        if not isinstance(primitive, dict):
            _invalid_glb()
        attributes = primitive.get("attributes")
        if not isinstance(attributes, dict):
            _invalid_glb()
        accessor_index = attributes.get("POSITION")
        if (
            not isinstance(accessor_index, int)
            or not 0 <= accessor_index < len(accessors)
        ):
            _invalid_glb()
        accessor = accessors[accessor_index]
        if (
            not isinstance(accessor, dict)
            or accessor.get("type") != "VEC3"
            or accessor.get("componentType") != 5126
        ):
            _invalid_glb()
        minimum = _vector(accessor.get("min"), 3)
        maximum = _vector(accessor.get("max"), 3)
        if any(low > high for low, high in zip(minimum, maximum)):
            _invalid_glb()
        result.append((minimum, maximum))
    return result


def _bounds_corners(
    bounds: tuple[tuple[float, float, float], tuple[float, float, float]],
) -> tuple[tuple[float, float, float], ...]:
    minimum, maximum = bounds
    return tuple(
        (
            maximum[0] if index & 1 else minimum[0],
            maximum[1] if index & 2 else minimum[1],
            maximum[2] if index & 4 else minimum[2],
        )
        for index in range(8)
    )


def _node_matrix(node: dict[str, Any]) -> tuple[float, ...]:
    raw_matrix = node.get("matrix")
    has_trs = any(key in node for key in ("translation", "rotation", "scale"))
    if raw_matrix is not None:
        if has_trs:
            _invalid_glb()
        values = _vector(raw_matrix, 16)
        return tuple(
            values[column * 4 + row]
            for row in range(4)
            for column in range(4)
        )
    translation = _vector(node.get("translation", [0.0, 0.0, 0.0]), 3)
    rotation = _vector(node.get("rotation", [0.0, 0.0, 0.0, 1.0]), 4)
    scale = _vector(node.get("scale", [1.0, 1.0, 1.0]), 3)
    quaternion_length = math.sqrt(sum(value * value for value in rotation))
    if quaternion_length <= 1e-12:
        _invalid_glb()
    x, y, z, w = (value / quaternion_length for value in rotation)
    rotation_matrix = (
        1 - 2 * (y * y + z * z),
        2 * (x * y - z * w),
        2 * (x * z + y * w),
        0.0,
        2 * (x * y + z * w),
        1 - 2 * (x * x + z * z),
        2 * (y * z - x * w),
        0.0,
        2 * (x * z - y * w),
        2 * (y * z + x * w),
        1 - 2 * (x * x + y * y),
        0.0,
        0.0,
        0.0,
        0.0,
        1.0,
    )
    scale_matrix = (
        scale[0],
        0.0,
        0.0,
        0.0,
        0.0,
        scale[1],
        0.0,
        0.0,
        0.0,
        0.0,
        scale[2],
        0.0,
        0.0,
        0.0,
        0.0,
        1.0,
    )
    translation_matrix = (
        1.0,
        0.0,
        0.0,
        translation[0],
        0.0,
        1.0,
        0.0,
        translation[1],
        0.0,
        0.0,
        1.0,
        translation[2],
        0.0,
        0.0,
        0.0,
        1.0,
    )
    return _matrix_multiply(
        translation_matrix,
        _matrix_multiply(rotation_matrix, scale_matrix),
    )


def _matrix_multiply(left: tuple[float, ...], right: tuple[float, ...]) -> tuple[float, ...]:
    return tuple(
        sum(
            left[row * 4 + inner] * right[inner * 4 + column]
            for inner in range(4)
        )
        for row in range(4)
        for column in range(4)
    )


def _transform_point(
    matrix: tuple[float, ...],
    point: tuple[float, float, float],
) -> tuple[float, float, float]:
    x, y, z = point
    transformed = tuple(
        matrix[row * 4] * x
        + matrix[row * 4 + 1] * y
        + matrix[row * 4 + 2] * z
        + matrix[row * 4 + 3]
        for row in range(3)
    )
    if not all(math.isfinite(value) for value in transformed):
        _invalid_glb()
    return transformed


def _render_boxes_png(
    boxes: list[tuple[tuple[float, float, float], ...]],
    *,
    deadline: _Deadline,
) -> bytes:
    view = _normalize((1.35, -1.55, 1.1))
    right = _normalize((-view[1], view[0], 0.0))
    up = _normalize(
        (
            view[1] * right[2] - view[2] * right[1],
            view[2] * right[0] - view[0] * right[2],
            view[0] * right[1] - view[1] * right[0],
        )
    )
    projected_boxes = []
    xs: list[float] = []
    ys: list[float] = []
    zs: list[float] = []
    for box_index, box in enumerate(boxes):
        if box_index % 256 == 0:
            deadline.check()
        projected = tuple(
            (
                _dot(point, right),
                _dot(point, up),
                _dot(point, view),
            )
            for point in box
        )
        projected_boxes.append(projected)
        xs.extend(point[0] for point in projected)
        ys.extend(point[1] for point in projected)
        zs.extend(point[2] for point in projected)
    span_x = max(xs) - min(xs)
    span_y = max(ys) - min(ys)
    if max(span_x, span_y) <= 1e-12:
        raise ThumbnailGenerationError(
            "THUMBNAIL_NO_GEOMETRY",
            "QUICK_3D 产物范围无效",
        )
    margin = 92
    scale = min(
        (_RENDER_SIZE - 2 * margin) / max(span_x, 1e-12),
        (_RENDER_SIZE - 2 * margin) / max(span_y, 1e-12),
    )
    center_x = (min(xs) + max(xs)) * 0.5
    center_y = (min(ys) + max(ys)) * 0.5
    min_z = min(zs)
    span_z = max(max(zs) - min_z, 1e-12)
    image = _background(deadline)
    segments = []
    for box_index, box in enumerate(projected_boxes):
        if box_index % 256 == 0:
            deadline.check()
        screen = tuple(
            (
                round((point[0] - center_x) * scale + _RENDER_SIZE / 2),
                round(_RENDER_SIZE / 2 - (point[1] - center_y) * scale),
                point[2],
            )
            for point in box
        )
        for start, end in _BOX_EDGES:
            depth = (screen[start][2] + screen[end][2]) * 0.5
            segments.append((depth, screen[start], screen[end]))
    for segment_index, (depth, start, end) in enumerate(
        sorted(segments, key=lambda item: item[0])
    ):
        if segment_index % 256 == 0:
            deadline.check()
        near = max(0.0, min(1.0, (depth - min_z) / span_z))
        color = (
            round(72 + 64 * near),
            round(128 + 66 * near),
            round(164 + 70 * near),
        )
        _draw_line(
            image,
            start[0],
            start[1],
            end[0],
            end[1],
            color,
        )
    downsampled = _downsample(image, deadline)
    return _encode_png(_OUTPUT_SIZE, _OUTPUT_SIZE, downsampled)


def _background(deadline: _Deadline) -> bytearray:
    image = bytearray(_RENDER_SIZE * _RENDER_SIZE * 3)
    for y in range(_RENDER_SIZE):
        if y % 64 == 0:
            deadline.check()
        ratio = y / max(_RENDER_SIZE - 1, 1)
        color = (
            round(43 - 17 * ratio),
            round(61 - 22 * ratio),
            round(78 - 25 * ratio),
        )
        row = bytes(color) * _RENDER_SIZE
        offset = y * _RENDER_SIZE * 3
        image[offset : offset + len(row)] = row
    return image


def _draw_line(
    image: bytearray,
    x0: int,
    y0: int,
    x1: int,
    y1: int,
    color: tuple[int, int, int],
) -> None:
    dx = abs(x1 - x0)
    sx = 1 if x0 < x1 else -1
    dy = -abs(y1 - y0)
    sy = 1 if y0 < y1 else -1
    error = dx + dy
    while True:
        _blend_pixel(image, x0, y0, color, 0.78)
        _blend_pixel(image, x0 + 1, y0, color, 0.34)
        _blend_pixel(image, x0, y0 + 1, color, 0.34)
        if x0 == x1 and y0 == y1:
            break
        doubled = 2 * error
        if doubled >= dy:
            error += dy
            x0 += sx
        if doubled <= dx:
            error += dx
            y0 += sy


def _blend_pixel(
    image: bytearray,
    x: int,
    y: int,
    color: tuple[int, int, int],
    alpha: float,
) -> None:
    if not (0 <= x < _RENDER_SIZE and 0 <= y < _RENDER_SIZE):
        return
    offset = (y * _RENDER_SIZE + x) * 3
    for channel in range(3):
        image[offset + channel] = round(
            image[offset + channel] * (1 - alpha)
            + color[channel] * alpha
        )


def _downsample(image: bytearray, deadline: _Deadline) -> bytes:
    output = bytearray(_OUTPUT_SIZE * _OUTPUT_SIZE * 3)
    for y in range(_OUTPUT_SIZE):
        if y % 32 == 0:
            deadline.check()
        for x in range(_OUTPUT_SIZE):
            for channel in range(3):
                total = 0
                for offset_y in (0, 1):
                    for offset_x in (0, 1):
                        source = (
                            ((y * 2 + offset_y) * _RENDER_SIZE + x * 2 + offset_x)
                            * 3
                            + channel
                        )
                        total += image[source]
                output[(y * _OUTPUT_SIZE + x) * 3 + channel] = total // 4
    return bytes(output)


def _encode_png(width: int, height: int, pixels: bytes) -> bytes:
    stride = width * 3
    scanlines = b"".join(
        b"\x00" + pixels[row * stride : (row + 1) * stride]
        for row in range(height)
    )
    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(
            b"IHDR",
            struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0),
        )
        + _png_chunk(b"IDAT", zlib.compress(scanlines, level=9))
        + _png_chunk(b"IEND", b"")
    )


def _png_chunk(kind: bytes, payload: bytes) -> bytes:
    return (
        struct.pack(">I", len(payload))
        + kind
        + payload
        + struct.pack(">I", binascii.crc32(kind + payload) & 0xFFFFFFFF)
    )


def _normalize(vector: tuple[float, float, float]) -> tuple[float, float, float]:
    length = math.sqrt(sum(value * value for value in vector))
    if length <= 1e-12:
        raise ValueError("vector cannot be normalized")
    return tuple(value / length for value in vector)


def _dot(
    left: tuple[float, float, float],
    right: tuple[float, float, float],
) -> float:
    return sum(a * b for a, b in zip(left, right))


def _list(document: dict[str, Any], key: str) -> list[Any]:
    value = document.get(key)
    if not isinstance(value, list):
        _invalid_glb()
    return value


def _indices(value: Any, upper_bound: int) -> list[int]:
    if not isinstance(value, list):
        _invalid_glb()
    if any(
        not isinstance(index, int) or not 0 <= index < upper_bound
        for index in value
    ):
        _invalid_glb()
    return value


def _vector(value: Any, length: int) -> tuple[float, ...]:
    if not isinstance(value, list) or len(value) != length:
        _invalid_glb()
    result = []
    for item in value:
        if isinstance(item, bool) or not isinstance(item, (int, float)):
            _invalid_glb()
        number = float(item)
        if not math.isfinite(number):
            _invalid_glb()
        result.append(number)
    return tuple(result)


def _require_sha256(value: str) -> None:
    if (
        len(value) != 64
        or any(character not in "0123456789abcdefABCDEF" for character in value)
    ):
        raise ValueError("GLB checksum must be SHA-256")


def _invalid_glb() -> None:
    raise ThumbnailGenerationError(
        "THUMBNAIL_GLTF_INVALID",
        "QUICK_3D 产物格式无效",
    )
