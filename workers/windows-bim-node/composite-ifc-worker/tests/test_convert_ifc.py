from __future__ import annotations

import importlib.util
import hashlib
import json
from pathlib import Path
import subprocess


MODULE_PATH = (
    Path(__file__).resolve().parents[1] / "entrypoint" / "convert_ifc.py"
)


def valid_config() -> dict[str, object]:
    return {
        "fragments": {
            "compressed": True,
            "coordinateToOrigin": True,
            "includeRelationNames": True,
            "includeUniqueAttributes": True,
            "packageVersion": "3.4.7",
            "webIfcVersion": "0.0.77",
        },
        "ifcAnalysis": {
            "converter": {
                "imageDigest": "sha256:" + ("a" * 64),
                "name": "IFCOPENSHELL",
                "version": "0.8.5",
                "workerBuildId": "git-" + ("b" * 40),
            },
            "manifestSchemaVersion": "bim-lw-ifc-analysis/1",
            "profile": "IFC_OPEN_SHELL_ANALYSIS_V1",
        },
        "preview": {
            "height": 900,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 1600,
        },
        "thumbnail": {
            "height": 512,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 512,
        },
    }


def load_module():
    spec = importlib.util.spec_from_file_location("convert_ifc", MODULE_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


ARTIFACTS = {
    "FRAGMENTS_MODEL": ("model.frag", "application/vnd.zhuoyu.bim.fragments"),
    "PROPERTIES": ("properties.json", "application/json"),
    "RELATIONS": ("relations.json", "application/json"),
    "COMPONENT_INDEX": ("component-index.json", "application/json"),
    "MODEL_METADATA": ("model-metadata.json", "application/json"),
    "QUALITY_REPORT": ("quality-report.json", "application/json"),
    "THUMBNAIL_IMAGE": ("thumbnail.png", "image/png"),
    "PREVIEW_IMAGE": ("preview.png", "image/png"),
}


def write_candidate(directory: Path, config: dict[str, object], source: bytes) -> None:
    directory.mkdir()
    files = {
        "model.frag": b"FRAGMENTS",
        "properties.json": b'{"records":[]}\n',
        "relations.json": b'{"relations":[],"spatialTree":[]}\n',
        "component-index.json": b'{"components":[{"localId":1}]}\n',
        "model-metadata.json": b'{"componentCount":1,"ifcSchema":"IFC4"}\n',
        "quality-report.json": b'{"status":"PASS"}\n',
        "thumbnail.png": b"\x89PNG\r\n\x1a\nthumbnail",
        "preview.png": b"\x89PNG\r\n\x1a\npreview",
    }
    for name, content in files.items():
        (directory / name).write_bytes(content)
    artifacts = []
    for slot, (name, mime_type) in ARTIFACTS.items():
        content = files[name]
        artifacts.append(
            {
                "checksum": hashlib.sha256(content).hexdigest(),
                "mimeType": mime_type,
                "path": name,
                "sizeBytes": len(content),
                "slot": slot,
            }
        )
    config_bytes = json.dumps(config, indent=2, sort_keys=True).encode() + b"\n"
    manifest = {
        "artifacts": artifacts,
        "binding": {
            "artifactSetId": None,
            "revisionId": None,
            "state": "UNBOUND_CANDIDATE",
        },
        "config": {
            "hash": hashlib.sha256(config_bytes).hexdigest(),
            "parameters": config,
        },
        "converter": {
            "name": "THAT_OPEN_FRAGMENTS",
            "version": "3.4.7",
            "webIfcVersion": "0.0.77",
            "workerBuildId": config["ifcAnalysis"]["converter"]["imageDigest"],
        },
        "manifestSchemaVersion": "bim-lw-artifact-set/1",
        "profile": "BIM_VIEW",
        "publicationState": "CANDIDATE_UNBOUND",
        "readyForBimView": False,
        "source": {
            "checksum": hashlib.sha256(source).hexdigest(),
            "format": "IFC",
            "sizeBytes": len(source),
        },
    }
    (directory / "manifest.json").write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )


def test_missing_model_id_file_is_rejected_before_any_converter_runs(
    tmp_path: Path,
) -> None:
    module = load_module()
    config = {
        "fragments": {},
        "ifcAnalysis": {},
        "preview": {},
        "thumbnail": {},
    }
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(config, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=tmp_path / "missing-model-id",
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "MODEL_ID_REQUIRED"


def test_noncanonical_config_is_rejected_before_any_converter_runs(
    tmp_path: Path,
) -> None:
    module = load_module()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(valid_config(), separators=(",", ":")),
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "CONFIG_NOT_CANONICAL"


def test_config_symlink_is_rejected_before_any_converter_runs(tmp_path: Path) -> None:
    module = load_module()
    target = tmp_path / "real-config.json"
    target.write_text(
        json.dumps(valid_config(), indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    config_path = tmp_path / "conversion-config.json"
    config_path.symlink_to(target)
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "CONFIG_INVALID"


def test_model_id_file_must_contain_one_immutable_opaque_handle(
    tmp_path: Path,
) -> None:
    module = load_module()
    config = valid_config()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(config, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("../../database/model/42\n", encoding="ascii")
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "MODEL_ID_INVALID"


def test_model_id_symlink_is_rejected_before_conversion(tmp_path: Path) -> None:
    module = load_module()
    config = valid_config()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(config, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    target = tmp_path / "real-model-id"
    target.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")
    model_id_path = tmp_path / "model-id"
    model_id_path.symlink_to(target)
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "MODEL_ID_INVALID"


def test_unknown_config_fields_are_rejected_before_conversion(tmp_path: Path) -> None:
    module = load_module()
    config = valid_config()
    config["downloadUrl"] = "https://example.invalid/forbidden"
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(config, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")
    calls: list[list[str]] = []

    result = module.run_conversion(
        tmp_path / "model.ifc",
        tmp_path / "output",
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: calls.append(command),
    )

    assert result == 2
    assert calls == []
    assert module.last_failure_code() == "CONFIG_SCHEMA_UNSUPPORTED"


def test_stage_commands_chain_real_ifcopenshell_evidence_into_fragments(
    tmp_path: Path,
) -> None:
    module = load_module()

    commands = module.stage_commands(
        valid_config(),
        source=Path("/input/model.ifc"),
        model_id="bimmodel_" + ("c" * 64),
        work_directory=tmp_path / "private-work",
    )

    assert commands[0] == [
        "/usr/local/bin/zhuoyu-ifc-evidence",
        "--attempt-root",
        "/",
        "--source",
        "input/model.ifc",
        "--output",
        str((tmp_path / "private-work" / "evidence").relative_to("/")),
        "--worker-build-id",
        "git-" + ("b" * 40),
    ]
    assert commands[1] == [
        "/nodejs/bin/node",
        "/opt/zhuoyu/fragments/dist/src/cli.js",
        "--input",
        "/input/model.ifc",
        "--evidence",
        str(tmp_path / "private-work" / "evidence"),
        "--output",
        str(tmp_path / "private-work" / "candidate"),
        "--worker-build-id",
        "sha256:" + ("a" * 64),
        "--ifc-image-digest",
        "sha256:" + ("a" * 64),
        "--model-id",
        "bimmodel_" + ("c" * 64),
    ]


def test_successful_composition_hands_off_only_the_verified_eight_plus_manifest(
    tmp_path: Path,
) -> None:
    module = load_module()
    source_bytes = b"ISO-10303-21;\nEND-ISO-10303-21;\n"
    source = tmp_path / "model.ifc"
    source.write_bytes(source_bytes)
    output = tmp_path / "output"
    output.mkdir()
    config = valid_config()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(config, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")
    calls: list[list[str]] = []

    def run(command: list[str], **_: object) -> subprocess.CompletedProcess[str]:
        calls.append(command)
        if command[0] == "/nodejs/bin/node":
            candidate = Path(command[command.index("--output") + 1])
            write_candidate(candidate, config, source_bytes)
        return subprocess.CompletedProcess(command, 0, "", "")

    result = module.run_conversion(
        source,
        output,
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=run,
    )

    assert result == 0
    assert len(calls) == 2
    assert {path.name for path in output.iterdir()} == {
        *(name for name, _ in ARTIFACTS.values()),
        "manifest.json",
    }
    assert not any(path.name.startswith(".composite-") for path in output.iterdir())


def test_failed_ifcopenshell_stage_leaves_no_candidate_output(tmp_path: Path) -> None:
    module = load_module()
    source = tmp_path / "model.ifc"
    source.write_bytes(b"ISO-10303-21;\nEND-ISO-10303-21;\n")
    output = tmp_path / "output"
    output.mkdir()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(valid_config(), indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")

    result = module.run_conversion(
        source,
        output,
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=lambda command, **_: subprocess.CompletedProcess(
            command, 2, "", "private converter diagnostic"
        ),
    )

    assert result == 1
    assert module.last_failure_code() == "IFCOPENSHELL_STAGE_FAILED"
    assert list(output.iterdir()) == []


def test_unexpected_converter_exception_is_sanitized_and_cleans_output(
    tmp_path: Path,
    capsys,
) -> None:
    module = load_module()
    source = tmp_path / "model.ifc"
    source.write_bytes(b"ISO-10303-21;\nEND-ISO-10303-21;\n")
    output = tmp_path / "output"
    output.mkdir()
    config_path = tmp_path / "conversion-config.json"
    config_path.write_text(
        json.dumps(valid_config(), indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    model_id_path = tmp_path / "model-id"
    model_id_path.write_text("bimmodel_" + ("c" * 64) + "\n", encoding="ascii")

    def fail_with_sensitive_detail(*_: object, **__: object) -> object:
        raise RuntimeError("must-not-leak-secret")

    result = module.run_conversion(
        source,
        output,
        config_path=config_path,
        model_id_path=model_id_path,
        command_runner=fail_with_sensitive_detail,
    )

    captured = capsys.readouterr()
    assert result == 1
    assert module.last_failure_code() == "WORKER_FAILED"
    assert list(output.iterdir()) == []
    assert "must-not-leak-secret" not in captured.out
    assert "must-not-leak-secret" not in captured.err


def test_entrypoint_accepts_only_the_fixed_two_path_arguments(capsys) -> None:
    module = load_module()

    exit_code = module.main(["/input/model.ifc", "/output", "--shell"])

    assert exit_code == 64
    assert json.loads(capsys.readouterr().out) == {
        "errorCode": "ENTRYPOINT_ARGUMENTS_INVALID",
        "status": "FAILED",
    }


def test_entrypoint_sanitizes_an_unexpected_worker_exception(
    monkeypatch,
    capsys,
) -> None:
    module = load_module()

    def fail_with_sensitive_detail(*_: object, **__: object) -> int:
        raise RuntimeError("must-not-leak-secret")

    monkeypatch.setattr(module, "run_conversion", fail_with_sensitive_detail)

    exit_code = module.main(["/input/model.ifc", "/output"])

    captured = capsys.readouterr()
    assert exit_code == 1
    assert json.loads(captured.out) == {
        "errorCode": "WORKER_FAILED",
        "status": "FAILED",
    }
    assert "must-not-leak-secret" not in captured.out
    assert "must-not-leak-secret" not in captured.err
