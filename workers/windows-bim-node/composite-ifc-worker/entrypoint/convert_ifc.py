#!/usr/bin/env python3
"""Fixed offline IFC composition entry point."""

from __future__ import annotations

import json
import hashlib
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from typing import Callable


_last_failure: str | None = None
_MODEL_ID = re.compile(r"^bimmodel_[0-9a-f]{64}$", re.ASCII)
_SAFE_VERSION = re.compile(r"^[A-Za-z0-9._+-]{1,128}$", re.ASCII)
_GIT_BUILD = re.compile(r"^git-[0-9a-f]{40}$", re.ASCII)
_IMAGE_DIGEST = re.compile(r"^sha256:[0-9a-f]{64}$", re.ASCII)
_ARTIFACTS = {
    "FRAGMENTS_MODEL": ("model.frag", "application/vnd.zhuoyu.bim.fragments"),
    "PROPERTIES": ("properties.json", "application/json"),
    "RELATIONS": ("relations.json", "application/json"),
    "COMPONENT_INDEX": ("component-index.json", "application/json"),
    "MODEL_METADATA": ("model-metadata.json", "application/json"),
    "QUALITY_REPORT": ("quality-report.json", "application/json"),
    "THUMBNAIL_IMAGE": ("thumbnail.png", "image/png"),
    "PREVIEW_IMAGE": ("preview.png", "image/png"),
}


def _exact_object(value: object, keys: set[str]) -> dict[str, object] | None:
    return value if isinstance(value, dict) and set(value) == keys else None


def _supported_config(config: dict[str, object]) -> bool:
    if set(config) != {
        "fragments",
        "ifcAnalysis",
        "preview",
        "thumbnail",
    }:
        return False
    fragments = _exact_object(
        config.get("fragments"),
        {
            "compressed",
            "coordinateToOrigin",
            "includeRelationNames",
            "includeUniqueAttributes",
            "packageVersion",
            "webIfcVersion",
        },
    )
    analysis = _exact_object(
        config.get("ifcAnalysis"),
        {"converter", "manifestSchemaVersion", "profile"},
    )
    preview = _exact_object(
        config.get("preview"), {"height", "renderer", "width"}
    )
    thumbnail = _exact_object(
        config.get("thumbnail"), {"height", "renderer", "width"}
    )
    if any(value is None for value in (fragments, analysis, preview, thumbnail)):
        return False
    assert fragments is not None
    assert analysis is not None
    assert preview is not None
    assert thumbnail is not None
    converter = _exact_object(
        analysis.get("converter"),
        {"imageDigest", "name", "version", "workerBuildId"},
    )
    return bool(
        converter is not None
        and all(
            fragments[field] is True
            for field in (
                "compressed",
                "coordinateToOrigin",
                "includeRelationNames",
                "includeUniqueAttributes",
            )
        )
        and fragments["packageVersion"] == "3.4.7"
        and fragments["webIfcVersion"] == "0.0.77"
        and analysis["manifestSchemaVersion"] == "bim-lw-ifc-analysis/1"
        and analysis["profile"] == "IFC_OPEN_SHELL_ANALYSIS_V1"
        and converter["name"] == "IFCOPENSHELL"
        and isinstance(converter["version"], str)
        and _SAFE_VERSION.fullmatch(converter["version"])
        and isinstance(converter["workerBuildId"], str)
        and _GIT_BUILD.fullmatch(converter["workerBuildId"])
        and isinstance(converter["imageDigest"], str)
        and _IMAGE_DIGEST.fullmatch(converter["imageDigest"])
        and preview == {
            "height": 900,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 1600,
        }
        and thumbnail == {
            "height": 512,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 512,
        }
    )


def stage_commands(
    config: dict[str, object],
    *,
    source: Path,
    model_id: str,
    work_directory: Path,
) -> tuple[list[str], list[str]]:
    analysis = config["ifcAnalysis"]
    assert isinstance(analysis, dict)
    converter = analysis["converter"]
    assert isinstance(converter, dict)
    evidence = work_directory / "evidence"
    candidate = work_directory / "candidate"
    evidence_relative = evidence.relative_to(Path("/")).as_posix()
    return (
        [
            "/usr/local/bin/zhuoyu-ifc-evidence",
            "--attempt-root",
            "/",
            "--source",
            source.relative_to(Path("/")).as_posix(),
            "--output",
            evidence_relative,
            "--worker-build-id",
            str(converter["workerBuildId"]),
        ],
        [
            "/nodejs/bin/node",
            "/opt/zhuoyu/fragments/dist/src/cli.js",
            "--input",
            str(source),
            "--evidence",
            str(evidence),
            "--output",
            str(candidate),
            "--worker-build-id",
            str(converter["imageDigest"]),
            "--ifc-image-digest",
            str(converter["imageDigest"]),
            "--model-id",
            model_id,
        ],
    )


def last_failure_code() -> str | None:
    return _last_failure


def _read_private_bytes(path: Path, max_bytes: int) -> bytes:
    details = path.lstat()
    if (
        not stat.S_ISREG(details.st_mode)
        or details.st_nlink != 1
        or details.st_size < 1
        or details.st_size > max_bytes
    ):
        raise ValueError("input is not one bounded private regular file")
    descriptor = os.open(
        path,
        os.O_RDONLY
        | getattr(os, "O_NOFOLLOW", 0)
        | getattr(os, "O_CLOEXEC", 0),
    )
    try:
        opened = os.fstat(descriptor)
        if (
            opened.st_dev != details.st_dev
            or opened.st_ino != details.st_ino
            or opened.st_size != details.st_size
        ):
            raise ValueError("input identity changed")
        content = bytearray()
        while len(content) <= max_bytes:
            block = os.read(descriptor, min(64 * 1024, max_bytes + 1 - len(content)))
            if not block:
                break
            content.extend(block)
        after = os.fstat(descriptor)
        if (
            len(content) != opened.st_size
            or after.st_dev != opened.st_dev
            or after.st_ino != opened.st_ino
            or after.st_size != opened.st_size
            or after.st_mtime_ns != opened.st_mtime_ns
            or after.st_ctime_ns != opened.st_ctime_ns
        ):
            raise ValueError("input changed while being read")
        return bytes(content)
    finally:
        os.close(descriptor)


def _read_bound_model_id(path: Path) -> str:
    try:
        content = _read_private_bytes(path, len("bimmodel_") + 64 + 1)
        if len(content) != len("bimmodel_") + 64 + 1:
            raise ValueError("model identity has an invalid length")
        value = content.decode("ascii", errors="strict")
    except UnicodeError as error:
        raise ValueError("model identity is not ASCII") from error
    if not value.endswith("\n") or not _MODEL_ID.fullmatch(
        value.removesuffix("\n")
    ):
        raise ValueError("model identity is invalid")
    return value.removesuffix("\n")


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            digest.update(block)
    return digest.hexdigest()


def _strict_json(path: Path) -> dict[str, object]:
    def object_pairs(pairs: list[tuple[str, object]]) -> dict[str, object]:
        value: dict[str, object] = {}
        for key, child in pairs:
            if key in value:
                raise ValueError("duplicate JSON key")
            value[key] = child
        return value

    value = json.loads(
        path.read_text(encoding="utf-8"),
        object_pairs_hook=object_pairs,
        parse_constant=lambda _: (_ for _ in ()).throw(ValueError("constant")),
    )
    if not isinstance(value, dict):
        raise ValueError("JSON root is not an object")
    return value


def _validate_candidate(
    candidate: Path,
    *,
    config: dict[str, object],
    source: Path,
) -> None:
    expected_names = {name for name, _ in _ARTIFACTS.values()} | {
        "manifest.json"
    }
    if {entry.name for entry in candidate.iterdir()} != expected_names:
        raise ValueError("candidate does not contain the fixed 8+1 package")
    for path in candidate.iterdir():
        details = path.lstat()
        if not stat.S_ISREG(details.st_mode) or details.st_nlink != 1:
            raise ValueError("candidate member is not one private regular file")
    manifest = _strict_json(candidate / "manifest.json")
    if (
        manifest.get("manifestSchemaVersion") != "bim-lw-artifact-set/1"
        or manifest.get("profile") != "BIM_VIEW"
        or manifest.get("publicationState") != "CANDIDATE_UNBOUND"
        or manifest.get("readyForBimView") is not False
    ):
        raise ValueError("candidate manifest state is invalid")
    bound_config = manifest.get("config")
    if not isinstance(bound_config, dict):
        raise ValueError("candidate config binding is absent")
    canonical = (
        json.dumps(config, ensure_ascii=False, sort_keys=True, indent=2) + "\n"
    ).encode("utf-8")
    if (
        bound_config.get("parameters") != config
        or bound_config.get("hash") != hashlib.sha256(canonical).hexdigest()
    ):
        raise ValueError("candidate config binding changed")
    converter = manifest.get("converter")
    analysis = config["ifcAnalysis"]
    assert isinstance(analysis, dict)
    analysis_converter = analysis["converter"]
    assert isinstance(analysis_converter, dict)
    if converter != {
        "name": "THAT_OPEN_FRAGMENTS",
        "version": "3.4.7",
        "webIfcVersion": "0.0.77",
        "workerBuildId": analysis_converter["imageDigest"],
    }:
        raise ValueError("candidate converter identity changed")
    source_binding = manifest.get("source")
    if not isinstance(source_binding, dict) or source_binding.get("format") != "IFC":
        raise ValueError("candidate source binding is absent")
    if (
        source_binding.get("sizeBytes") != source.stat().st_size
        or source_binding.get("checksum") != _sha256(source)
    ):
        raise ValueError("candidate source binding changed")
    artifacts = manifest.get("artifacts")
    if not isinstance(artifacts, list) or len(artifacts) != len(_ARTIFACTS):
        raise ValueError("candidate artifact inventory is invalid")
    observed: dict[str, object] = {}
    for value in artifacts:
        if not isinstance(value, dict) or not isinstance(value.get("slot"), str):
            raise ValueError("candidate artifact descriptor is invalid")
        slot = value["slot"]
        if slot in observed or slot not in _ARTIFACTS:
            raise ValueError("candidate artifact slot is invalid")
        observed[slot] = value
    for slot, (name, mime_type) in _ARTIFACTS.items():
        path = candidate / name
        if observed[slot] != {
            "checksum": _sha256(path),
            "mimeType": mime_type,
            "path": name,
            "sizeBytes": path.stat().st_size,
            "slot": slot,
        }:
            raise ValueError("candidate artifact binding changed")


def _publish_candidate(candidate: Path, output: Path) -> None:
    published: list[Path] = []
    try:
        for name in [
            *(artifact[0] for artifact in _ARTIFACTS.values()),
            "manifest.json",
        ]:
            target = output / name
            os.rename(candidate / name, target)
            published.append(target)
            with target.open("rb") as stream:
                os.fsync(stream.fileno())
        directory_fd = os.open(output, os.O_RDONLY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    except Exception:
        for path in published:
            path.unlink(missing_ok=True)
        raise


def run_conversion(
    source: Path,
    output: Path,
    *,
    config_path: Path = Path("/input/conversion-config.json"),
    model_id_path: Path = Path("/input/model-id"),
    command_runner: Callable[..., object] = subprocess.run,
) -> int:
    global _last_failure
    _last_failure = None
    try:
        raw_config = _read_private_bytes(config_path, 32 * 1024).decode(
            "utf-8", errors="strict"
        )
        config = json.loads(raw_config)
    except (OSError, UnicodeError, ValueError, json.JSONDecodeError):
        _last_failure = "CONFIG_INVALID"
        return 2
    try:
        model_id = _read_bound_model_id(model_id_path)
    except OSError:
        _last_failure = "MODEL_ID_REQUIRED"
        return 2
    except ValueError:
        _last_failure = "MODEL_ID_INVALID"
        return 2
    canonical = (
        json.dumps(
            config,
            ensure_ascii=False,
            allow_nan=False,
            sort_keys=True,
            indent=2,
            separators=(",", ": "),
        )
        + "\n"
    )
    if raw_config != canonical:
        _last_failure = "CONFIG_NOT_CANONICAL"
        return 2
    if not _supported_config(config):
        _last_failure = "CONFIG_SCHEMA_UNSUPPORTED"
        return 2
    if not output.is_dir() or any(output.iterdir()):
        _last_failure = "OUTPUT_NOT_EMPTY"
        return 2
    work = Path(tempfile.mkdtemp(prefix=".composite-work-", dir=output))
    os.chmod(work, 0o700)
    try:
        private_tmp = work / "tmp"
        private_tmp.mkdir(mode=0o700)
        commands = stage_commands(
            config,
            source=source,
            model_id=model_id,
            work_directory=work,
        )
        environment = {
            "BIM_LW_WORKER_BUILD_ID": str(
                config["ifcAnalysis"]["converter"]["workerBuildId"]  # type: ignore[index]
            ),
            "HOME": str(private_tmp),
            "NODE_ENV": "production",
            "NODE_OPTIONS": "--max-old-space-size=6144",
            "PATH": "/usr/local/bin:/usr/bin:/bin",
            "TMPDIR": str(private_tmp),
        }
        for index, command in enumerate(commands):
            try:
                completed = command_runner(
                    command,
                    capture_output=True,
                    text=True,
                    timeout=60 * 60,
                    env=environment,
                )
            except Exception:
                _last_failure = "WORKER_FAILED"
                return 1
            if getattr(completed, "returncode", 1) != 0:
                _last_failure = (
                    "IFCOPENSHELL_STAGE_FAILED"
                    if index == 0
                    else "FRAGMENTS_STAGE_FAILED"
                )
                return 1
        candidate = work / "candidate"
        _validate_candidate(candidate, config=config, source=source)
        _publish_candidate(candidate, output)
    except (OSError, ValueError, json.JSONDecodeError):
        _last_failure = "CANDIDATE_HANDOFF_REJECTED"
        return 2
    except Exception:
        _last_failure = "WORKER_FAILED"
        return 1
    finally:
        shutil.rmtree(work, ignore_errors=True)
    _last_failure = None
    return 0


def _emit(payload: dict[str, object]) -> None:
    print(json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":")))


def main(arguments: list[str] | None = None) -> int:
    argv = sys.argv[1:] if arguments is None else arguments
    if argv != ["/input/model.ifc", "/output"]:
        _emit({"status": "FAILED", "errorCode": "ENTRYPOINT_ARGUMENTS_INVALID"})
        return 64
    try:
        result = run_conversion(Path(argv[0]), Path(argv[1]))
        if result == 0:
            manifest = Path(argv[1]) / "manifest.json"
            _emit(
                {
                    "artifactCount": 8,
                    "manifestSha256": _sha256(manifest),
                    "status": "SUCCEEDED",
                }
            )
        else:
            _emit({"status": "FAILED", "errorCode": last_failure_code()})
        return result
    except Exception:
        _emit({"status": "FAILED", "errorCode": "WORKER_FAILED"})
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
