#!/usr/bin/env python3
"""Run the pinned, offline IFC composite worker in a fresh private attempt.

This creates preview candidates only. It never talks to platform storage/DB or
changes a model's formal READY pointer. Docker is required; output is never reused.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import subprocess
import time
import uuid


IMAGE = "sha256:237fe474a43ba98be8a4ec7937f12514d82f4fae2ac4eaaf11eb57ab7fa5761c"
DEFAULT_ROOT = Path.home() / ".zhuoyu-delivery/isolated-previews/mobile-ifc-tairun-20261104"
SLOTS = {
    "FRAGMENTS_MODEL": "model.frag", "PROPERTIES": "properties.json",
    "RELATIONS": "relations.json", "COMPONENT_INDEX": "component-index.json",
    "MODEL_METADATA": "model-metadata.json", "QUALITY_REPORT": "quality-report.json",
    "THUMBNAIL_IMAGE": "thumbnail.png", "PREVIEW_IMAGE": "preview.png",
}


def sha256(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def json_bytes(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, allow_nan=False, sort_keys=True, indent=2) + "\n").encode()


def docker(*args: str, check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(["docker", *args], text=True, capture_output=True, check=check)


def limits(platform: str = "linux/amd64") -> list[str]:
    return ["--platform", platform, "--network", "none", "--read-only",
            "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
            "--user", "65532:65532", "--pids-limit", "256", "--cpus", "2",
            "--memory", "4g", "--memory-swap", "4g", "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=256m"]


def emit(value: object) -> None:
    print(json.dumps(value, ensure_ascii=False, sort_keys=True), flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--output-root", type=Path, default=DEFAULT_ROOT)
    options = parser.parse_args()
    source = options.source.resolve(strict=True)
    identity = source.stat()
    checksum = sha256(source)
    if checksum != options.expected_sha256:
        raise ValueError("Source checksum does not match the authorized sample")

    image = json.loads(docker("image", "inspect", IMAGE).stdout)[0]
    if image["Id"] != IMAGE:
        raise ValueError("Image ID mismatch")
    source_commit = image["Config"]["Labels"]["com.zhuoyu.bim-lw.source-commit"]
    if len(source_commit) != 40 or any(c not in "0123456789abcdef" for c in source_commit):
        raise ValueError("Image source commit is not an immutable SHA")
    probe = json.loads(docker("run", "--rm", *limits(), "--entrypoint", "/usr/local/bin/python", IMAGE,
        "-c", "import ifcopenshell,json;print(json.dumps({'ifcopenshell':ifcopenshell.version}))").stdout)
    if probe["ifcopenshell"] != "0.8.5":
        raise ValueError("Unexpected IfcOpenShell version")

    options.output_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    attempt = options.output_root / ("attempt-" + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex[:8])
    attempt.mkdir(mode=0o700)
    output = attempt / "artifacts"
    output.mkdir(mode=0o777)
    output.chmod(0o777)  # Required for the container's unprivileged UID on Docker Desktop.
    config = {
        "fragments": {"compressed": True, "coordinateToOrigin": True,
            "includeRelationNames": True, "includeUniqueAttributes": True,
            "packageVersion": "3.4.7", "webIfcVersion": "0.0.77"},
        "ifcAnalysis": {"converter": {"imageDigest": IMAGE, "name": "IFCOPENSHELL",
            "version": probe["ifcopenshell"], "workerBuildId": "git-" + source_commit},
            "manifestSchemaVersion": "bim-lw-ifc-analysis/1", "profile": "IFC_OPEN_SHELL_ANALYSIS_V1"},
        "preview": {"height": 900, "renderer": "SOFTWARE_SURFACE_V1", "width": 1600},
        "thumbnail": {"height": 512, "renderer": "SOFTWARE_SURFACE_V1", "width": 512},
    }
    config_path = attempt / "conversion-config.json"
    config_path.write_bytes(json_bytes(config))
    model_id = "bimmodel_" + checksum
    model_id_path = attempt / "model-id"
    model_id_path.write_text(model_id + "\n", encoding="ascii")
    config_path.chmod(0o444)
    model_id_path.chmod(0o444)
    mounts = ["--mount", f"type=bind,src={source},dst=/input/model.ifc,readonly",
              "--mount", f"type=bind,src={config_path},dst=/input/conversion-config.json,readonly",
              "--mount", f"type=bind,src={model_id_path},dst=/input/model-id,readonly",
              "--mount", f"type=bind,src={output},dst=/output"]
    name = "tairun-ifc-" + uuid.uuid4().hex[:12]
    args = ["run", "--detach", "--name", name, *limits(), *mounts, IMAGE, "/input/model.ifc", "/output"]
    request = {"startedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "source": str(source),
        "sourceSizeBytes": identity.st_size, "sourceSha256": checksum, "modelId": model_id,
        "imageId": IMAGE, "repoDigests": image.get("RepoDigests", []),
        "imageLabels": image["Config"].get("Labels"), "versionProbe": probe,
        "containerCommand": ["docker", *args], "attempt": str(attempt), "formalState": "CANDIDATE_UNBOUND"}
    (attempt / "request.json").write_bytes(json_bytes(request))
    container_id = docker(*args).stdout.strip()
    (attempt / "container-id").write_text(container_id + "\n", encoding="ascii")
    emit({"phase": "CONVERSION_STARTED", "attempt": str(attempt), "containerId": container_id})
    started = time.monotonic()
    while True:
        state = json.loads(docker("inspect", "--format", "{{json .State}}", container_id).stdout)
        if not state["Running"]:
            break
        count = sum(1 for p in output.rglob("*") if p.is_file())
        emit({"phase": "CONVERSION_RUNNING", "elapsedSeconds": round(time.monotonic() - started), "stagingFileCount": count})
        time.sleep(30)
    logs = docker("logs", container_id, check=False)
    (attempt / "worker.stdout.log").write_text(logs.stdout, encoding="utf-8")
    (attempt / "worker.stderr.log").write_text(logs.stderr, encoding="utf-8")
    inspected = json.loads(docker("inspect", container_id).stdout)[0]
    (attempt / "container-inspection.json").write_bytes(json_bytes(inspected))
    final_source = source.stat()
    unchanged = (identity.st_size, identity.st_mtime_ns, checksum) == (final_source.st_size, final_source.st_mtime_ns, sha256(source))
    result = {"finishedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "elapsedSeconds": round(time.monotonic() - started, 3),
        "exitCode": state.get("ExitCode"), "oomKilled": state.get("OOMKilled"), "sourceUnchanged": unchanged,
        "attempt": str(attempt), "artifactsDirectory": str(output), "formalState": "CANDIDATE_UNBOUND"}
    if state.get("ExitCode") == 0 and unchanged:
        if {p.name for p in output.iterdir()} != set(SLOTS.values()) | {"manifest.json"}:
            raise ValueError("Output is not the required 8+1 artifact set")
        manifest = json.loads((output / "manifest.json").read_text())
        if (manifest.get("manifestSchemaVersion") != "bim-lw-artifact-set/1"
            or manifest.get("publicationState") != "CANDIDATE_UNBOUND"
            or manifest.get("readyForBimView") is not False
            or manifest.get("source", {}).get("checksum") != checksum
            or manifest.get("source", {}).get("sizeBytes") != identity.st_size
            or manifest.get("config", {}).get("parameters") != config
            or manifest.get("config", {}).get("hash") != sha256(config_path)
            or len(manifest.get("artifacts", [])) != len(SLOTS)):
            raise ValueError("Manifest source/config/candidate binding mismatch")
        for slot, filename in SLOTS.items():
            descriptor = next(item for item in manifest["artifacts"] if item["slot"] == slot)
            artifact = output / filename
            if descriptor["checksum"] != sha256(artifact) or descriptor["sizeBytes"] != artifact.stat().st_size:
                raise ValueError("Artifact integrity mismatch: " + filename)
        metadata = json.loads((output / "model-metadata.json").read_text())
        quality = json.loads((output / "quality-report.json").read_text())
        if quality.get("status") != "PASS":
            raise ValueError("Worker quality report did not pass")
        result.update({"manifestSha256": sha256(output / "manifest.json"), "metadata": metadata,
            "quality": quality, "artifactSizesBytes": {p.name: p.stat().st_size for p in output.iterdir()}})
        (attempt / "SHA256SUMS").write_text("".join(sha256(p) + "  artifacts/" + p.name + "\n" for p in sorted(output.iterdir())), encoding="ascii")
    (attempt / "result.json").write_bytes(json_bytes(result))
    emit({key: value for key, value in result.items() if key not in {"metadata", "quality"}})
    return int(state.get("ExitCode") or (0 if unchanged else 1))


if __name__ == "__main__":
    raise SystemExit(main())
