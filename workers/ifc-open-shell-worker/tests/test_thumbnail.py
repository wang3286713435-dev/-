import hashlib
import json
from pathlib import Path
import struct

import pytest

import zhuoyu_ifc_worker.thumbnail as thumbnail_module
from zhuoyu_ifc_worker.thumbnail import (
    ThumbnailGenerationError,
    ThumbnailLimits,
    render_glb_thumbnail,
)


def _glb(
    *,
    cycle: bool = False,
    external_buffer: bool = False,
    primitive_count: int = 1,
) -> bytes:
    nodes = [
        {
            "mesh": 0,
            "name": "component-a",
            "translation": [-2.0, 0.0, 0.0],
            **({"children": [1]} if cycle else {}),
        },
        {
            "mesh": 1,
            "name": "component-b",
            "translation": [2.0, 0.0, 1.0],
            **({"children": [0]} if cycle else {}),
        },
    ]
    document = {
        "asset": {"version": "2.0"},
        "scene": 0,
        "scenes": [{"nodes": [0, 1]}],
        "nodes": nodes,
        "meshes": [
            {
                "primitives": [
                    {"attributes": {"POSITION": 0}}
                    for _ in range(primitive_count)
                ]
            },
            {"primitives": [{"attributes": {"POSITION": 1}}]},
        ],
        "accessors": [
            {
                "componentType": 5126,
                "count": 8,
                "type": "VEC3",
                "min": [-1.0, -1.0, -0.5],
                "max": [1.0, 1.0, 0.5],
            },
            {
                "componentType": 5126,
                "count": 8,
                "type": "VEC3",
                "min": [-0.5, -1.5, -1.0],
                "max": [0.5, 1.5, 1.0],
            },
        ],
        "buffers": [
            {
                "byteLength": 0,
                **({"uri": "https://example.invalid/model.bin"} if external_buffer else {}),
            }
        ],
    }
    payload = json.dumps(
        document,
        ensure_ascii=False,
        separators=(",", ":"),
    ).encode("utf-8")
    payload += b" " * ((4 - len(payload) % 4) % 4)
    total_length = 12 + 8 + len(payload)
    return (
        b"glTF"
        + struct.pack("<II", 2, total_length)
        + struct.pack("<II", len(payload), 0x4E4F534A)
        + payload
    )


def _deep_glb(node_count: int) -> bytes:
    nodes = [
        {
            **({"children": [index + 1]} if index + 1 < node_count else {}),
            **({"mesh": 0} if index + 1 == node_count else {}),
        }
        for index in range(node_count)
    ]
    document = {
        "asset": {"version": "2.0"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": nodes,
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0}}]}],
        "accessors": [
            {
                "componentType": 5126,
                "count": 8,
                "type": "VEC3",
                "min": [-1.0, -1.0, -1.0],
                "max": [1.0, 1.0, 1.0],
            }
        ],
        "buffers": [{"byteLength": 0}],
    }
    payload = json.dumps(
        document,
        ensure_ascii=False,
        separators=(",", ":"),
    ).encode("utf-8")
    payload += b" " * ((4 - len(payload) % 4) % 4)
    total_length = 12 + 8 + len(payload)
    return (
        b"glTF"
        + struct.pack("<II", 2, total_length)
        + struct.pack("<II", len(payload), 0x4E4F534A)
        + payload
    )


def test_render_glb_thumbnail_is_deterministic_and_self_contained(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(_glb())
    checksum = hashlib.sha256(glb.read_bytes()).hexdigest()

    first = render_glb_thumbnail(
        tmp_path,
        glb_relative_path=glb.name,
        expected_glb_checksum=checksum,
        output_relative_path="thumbnail-a.png",
    )
    second = render_glb_thumbnail(
        tmp_path,
        glb_relative_path=glb.name,
        expected_glb_checksum=checksum,
        output_relative_path="thumbnail-b.png",
    )

    first_content = (tmp_path / "thumbnail-a.png").read_bytes()
    second_content = (tmp_path / "thumbnail-b.png").read_bytes()
    assert first.profile == "SOFTWARE_GLTF_BOUNDS_THUMBNAIL_V1"
    assert first.width == 512
    assert first.height == 512
    assert first.size_bytes == len(first_content)
    assert first.checksum == hashlib.sha256(first_content).hexdigest()
    assert first == second
    assert first_content == second_content
    assert first_content[:8] == b"\x89PNG\r\n\x1a\n"


def test_render_glb_thumbnail_rejects_node_budget_before_render(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(_glb())

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(glb.read_bytes()).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_nodes=1),
        )

    assert raised.value.code == "THUMBNAIL_COMPLEXITY_LIMIT"
    assert not (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_rejects_primitive_budget_before_render(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(_glb(primitive_count=2))

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(glb.read_bytes()).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_primitives=2),
        )

    assert raised.value.code == "THUMBNAIL_COMPLEXITY_LIMIT"
    assert not (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_rejects_box_budget_before_projection(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(_glb())

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(glb.read_bytes()).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_boxes=1),
        )

    assert raised.value.code == "THUMBNAIL_COMPLEXITY_LIMIT"
    assert not (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_handles_deep_scene_without_recursion(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(_deep_glb(1_500))

    result = render_glb_thumbnail(
        tmp_path,
        glb_relative_path=glb.name,
        expected_glb_checksum=hashlib.sha256(glb.read_bytes()).hexdigest(),
        output_relative_path="thumbnail.png",
    )

    assert result.size_bytes > 0
    assert (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_pins_one_nofollow_input_descriptor(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    content = _glb()
    glb.write_bytes(content)
    original_os_open = thumbnail_module.os.open
    opened_glb = 0

    def tracking_os_open(path, flags, *args, **kwargs):
        nonlocal opened_glb
        if Path(path) == glb:
            opened_glb += 1
            assert flags & getattr(thumbnail_module.os, "O_NOFOLLOW", 0)
        return original_os_open(path, flags, *args, **kwargs)

    original_path_open = Path.open

    def reject_path_reopen(path: Path, *args, **kwargs):
        if path == glb:
            raise AssertionError("GLB must stay pinned to one descriptor")
        return original_path_open(path, *args, **kwargs)

    monkeypatch.setattr(thumbnail_module.os, "open", tracking_os_open)
    monkeypatch.setattr(Path, "open", reject_path_reopen)

    render_glb_thumbnail(
        tmp_path,
        glb_relative_path=glb.name,
        expected_glb_checksum=hashlib.sha256(content).hexdigest(),
        output_relative_path="thumbnail.png",
    )

    assert opened_glb == 1


def test_render_glb_thumbnail_rejects_glb_size_from_pinned_fstat(
    tmp_path: Path,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    content = _glb()
    glb.write_bytes(content)

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(content).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_glb_bytes=len(content) - 1),
        )

    assert raised.value.code == "THUMBNAIL_INPUT_LIMIT"


def test_render_glb_thumbnail_enforces_wall_clock_budget(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    content = _glb()
    glb.write_bytes(content)
    clock = iter((10.0, 12.0))
    monkeypatch.setattr(
        thumbnail_module,
        "_monotonic",
        lambda: next(clock, 12.0),
        raising=False,
    )

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(content).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_wall_clock_seconds=1.0),
        )

    assert raised.value.code == "THUMBNAIL_TIMEOUT"
    assert not (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_rejects_oversized_png_before_write(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    content = _glb()
    glb.write_bytes(content)
    monkeypatch.setattr(
        thumbnail_module,
        "_render_boxes_png",
        lambda _boxes, *, deadline: b"x" * 11,
    )

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(content).hexdigest(),
            output_relative_path="thumbnail.png",
            limits=ThumbnailLimits(max_output_bytes=10),
        )

    assert raised.value.code == "THUMBNAIL_OUTPUT_LIMIT"
    assert not (tmp_path / "thumbnail.png").exists()


def test_render_glb_thumbnail_rejects_source_checksum_mismatch(
    tmp_path: Path,
) -> None:
    (tmp_path / "quick-3d.glb").write_bytes(_glb())

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path="quick-3d.glb",
            expected_glb_checksum="0" * 64,
            output_relative_path="thumbnail.png",
        )

    assert raised.value.code == "THUMBNAIL_INPUT_MISMATCH"
    assert not (tmp_path / "thumbnail.png").exists()


@pytest.mark.parametrize(
    ("content", "error_code"),
    (
        (_glb(cycle=True), "THUMBNAIL_GLTF_INVALID"),
        (_glb(external_buffer=True), "THUMBNAIL_EXTERNAL_RESOURCE"),
    ),
)
def test_render_glb_thumbnail_fails_closed_for_unsafe_glb(
    tmp_path: Path,
    content: bytes,
    error_code: str,
) -> None:
    glb = tmp_path / "quick-3d.glb"
    glb.write_bytes(content)

    with pytest.raises(ThumbnailGenerationError) as raised:
        render_glb_thumbnail(
            tmp_path,
            glb_relative_path=glb.name,
            expected_glb_checksum=hashlib.sha256(content).hexdigest(),
            output_relative_path="thumbnail.png",
        )

    assert raised.value.code == error_code
    assert not (tmp_path / "thumbnail.png").exists()
