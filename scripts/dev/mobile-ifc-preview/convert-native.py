#!/usr/bin/env python3
"""Convert one explicitly admitted IFC with two existing pinned arm64 workers.

The default runs the unchanged standard candidate pipeline. Use the explicit
--local-sharded-preview option for the temporary MAC_PREVIEW_SHARDED profile;
that profile is LOCAL_PREVIEW_ONLY and never a standard candidate or READY.
Each invocation creates a fresh attempt. Neither path accesses platform DB/storage.
"""
from __future__ import annotations

import argparse
import datetime as dt
import importlib.util
import json
from pathlib import Path
import shutil
import time
import uuid

_spec = importlib.util.spec_from_file_location("convert_sample", Path(__file__).with_name("convert-sample.py"))
assert _spec and _spec.loader
base = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(base)

IFC_IMAGE = "sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2"
FRAGMENTS_IMAGE = "sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a"


def validate_evidence(directory: Path, checksum: str, size: int, worker_build: str) -> dict:
    directory = directory.resolve(strict=True)
    manifest = json.loads((directory / "manifest.json").read_text())
    expected_files = {"manifest.json", "model-metadata.json", "component-index.json", "quality-report.json"}
    if ({path.name for path in directory.iterdir()} != expected_files
        or manifest.get("manifestSchemaVersion") != "bim-lw-ifc-analysis/1"
        or manifest.get("profile") != "IFC_OPEN_SHELL_ANALYSIS_V1"
        or manifest.get("source", {}).get("checksum") != checksum
        or manifest.get("source", {}).get("sizeBytes") != size
        or manifest.get("converter") != {"name": "IFCOPENSHELL", "version": "0.8.5", "workerBuildId": worker_build}
        or len(manifest.get("artifacts", [])) != 3):
        raise ValueError("Existing IFC evidence does not match this exact source and pinned converter")
    if {a["path"] for a in manifest["artifacts"]} != expected_files - {"manifest.json"}:
        raise ValueError("IFC evidence artifact inventory mismatch")
    for name in expected_files:
        path = directory / name
        if path.is_symlink() or not path.is_file() or path.stat().st_nlink != 1:
            raise ValueError("IFC evidence contains an unsafe member")
    for artifact in manifest["artifacts"]:
        path = directory / artifact["path"]
        if base.sha256(path) != artifact["checksum"] or path.stat().st_size != artifact["sizeBytes"]:
            raise ValueError("IFC evidence checksum/size mismatch")
    return {"directory": str(directory), "manifestSha256": base.sha256(directory / "manifest.json"),
            "sourceSha256": checksum, "converter": manifest["converter"]}


def run_stage(attempt: Path, stage: str, image: str, mounts: list[str], command: list[str], entrypoint: str | None = None) -> dict:
    name = "tairun-native-" + stage.lower() + "-" + uuid.uuid4().hex[:10]
    args = ["run", "--detach", "--name", name, *base.limits("linux/arm64")]
    if entrypoint:
        args += ["--entrypoint", entrypoint]
    args += [*mounts, image, *command]
    (attempt / (stage + "-command.json")).write_bytes(base.json_bytes(["docker", *args]))
    container_id = base.docker(*args).stdout.strip()
    (attempt / (stage + "-container-id")).write_text(container_id + "\n")
    started = time.monotonic()
    timed_out = False
    while True:
        state = json.loads(base.docker("inspect", "--format", "{{json .State}}", container_id).stdout)
        if not state["Running"]:
            break
        elapsed = round(time.monotonic() - started)
        base.emit({"phase": stage, "elapsedSeconds": elapsed, "containerId": container_id, "attempt": str(attempt)})
        if elapsed > 3600:
            base.docker("stop", "--timeout", "10", container_id)
            timed_out = True
            state = json.loads(base.docker("inspect", "--format", "{{json .State}}", container_id).stdout)
            break
        time.sleep(30)
    logs = base.docker("logs", container_id, check=False)
    (attempt / (stage + ".stdout.log")).write_text(logs.stdout)
    (attempt / (stage + ".stderr.log")).write_text(logs.stderr)
    inspection = json.loads(base.docker("inspect", container_id).stdout)[0]
    (attempt / (stage + "-inspection.json")).write_bytes(base.json_bytes(inspection))
    result = {"stage": stage, "containerId": container_id, "exitCode": state["ExitCode"],
              "oomKilled": state["OOMKilled"], "timedOut": timed_out,
              "elapsedSeconds": round(time.monotonic() - started, 3)}
    (attempt / (stage + "-result.json")).write_bytes(base.json_bytes(result))
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--output-root", type=Path, default=base.DEFAULT_ROOT)
    parser.add_argument("--local-sharded-preview", action="store_true",
                        help="Explicit nonstandard LOCAL_PREVIEW_ONLY package with complete per-component properties")
    parser.add_argument("--existing-evidence", type=Path,
                        help="Reuse exact-source IfcOpenShell evidence after source/build/all-file integrity checks")
    options = parser.parse_args()
    source = options.source.resolve(strict=True)
    source_stat = source.stat()
    checksum = base.sha256(source)
    if checksum != options.expected_sha256:
        raise ValueError("Source hash does not match the admitted model")
    images = json.loads(base.docker("image", "inspect", IFC_IMAGE, FRAGMENTS_IMAGE).stdout)
    if [x["Id"] for x in images] != [IFC_IMAGE, FRAGMENTS_IMAGE] or any(x["Architecture"] != "arm64" for x in images):
        raise ValueError("Pinned native image identity mismatch")
    worker_build = images[0]["Config"]["Labels"]["com.zhuoyu.bim-lw.worker-build-id"]
    version = json.loads(base.docker("run", "--rm", *base.limits("linux/arm64"), "--entrypoint", "/usr/local/bin/python", IFC_IMAGE,
        "-c", "import ifcopenshell,json;print(json.dumps({'ifcopenshell':ifcopenshell.version}))").stdout)
    if version != {"ifcopenshell": "0.8.5"}:
        raise ValueError("Unexpected IfcOpenShell version")
    fragment_probe = json.loads(base.docker("run", "--rm", *base.limits("linux/arm64"), FRAGMENTS_IMAGE,
        "--input-type=module", "-e", "import fs from 'node:fs';console.log(JSON.stringify({fragments:JSON.parse(fs.readFileSync('/app/node_modules/@thatopen/fragments/package.json')).version,webIfc:JSON.parse(fs.readFileSync('/app/node_modules/web-ifc/package.json')).version,candidateCli:fs.existsSync('/app/dist/src/candidate-bootstrap.js')}))").stdout)
    if fragment_probe != {"fragments": "3.4.7", "webIfc": "0.0.77", "candidateCli": True}:
        raise ValueError("Native Fragments candidate contract mismatch")
    options.output_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    attempt = options.output_root / ("native-attempt-" + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex[:8])
    attempt.mkdir(mode=0o700)
    model_id = "bimmodel_" + checksum
    request = {"startedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "source": str(source),
               "sourceSizeBytes": source_stat.st_size, "sourceSha256": checksum, "modelId": model_id,
               "ifcImage": IFC_IMAGE, "fragmentsImage": FRAGMENTS_IMAGE, "ifcWorkerBuildId": worker_build,
               "versionProbe": version, "fragmentsProbe": fragment_probe,
               "imageProvenance": [{"Id": x["Id"], "RepoDigests": x.get("RepoDigests"), "Labels": x["Config"].get("Labels")} for x in images],
               "profile": "MAC_PREVIEW_SHARDED" if options.local_sharded_preview else "BIM_VIEW",
               "formalState": "LOCAL_PREVIEW_ONLY" if options.local_sharded_preview else "CANDIDATE_UNBOUND",
               "attempt": str(attempt)}
    evidence_work = attempt / "evidence-work"
    candidate_work = attempt / "candidate-work"
    for work in (evidence_work, candidate_work):
        work.mkdir(mode=0o777)
        work.chmod(0o777)
    evidence = options.existing_evidence.resolve(strict=True) if options.existing_evidence else evidence_work / "evidence"
    request["reuseEvidence"] = str(evidence)
    if options.existing_evidence:
        request["existingEvidenceVerification"] = validate_evidence(evidence, checksum, source_stat.st_size, worker_build)
    helper = None
    if options.local_sharded_preview:
        # Freeze exactly the helper bytes that this attempt runs, preserving old receipts after future repo edits.
        helper = attempt / "local-sharded-preview.mjs"
        shutil.copyfile(Path(__file__).with_name("local-sharded-preview.mjs"), helper)
        helper.chmod(0o444)
        request.update({"publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": False,
                        "standardCandidateCompliant": False, "packagerPath": str(helper),
                        "packagerSha256": base.sha256(helper)})
    (attempt / "request.json").write_bytes(base.json_bytes(request))
    source_mount = ["--mount", f"type=bind,src={source},dst=/input/model.ifc,readonly"]
    started = time.monotonic()
    stages = []
    if options.existing_evidence:
        first = {"stage": "IFCOPENSHELL", "status": "REUSED_VERIFIED_EVIDENCE", "exitCode": 0,
                 "timedOut": False, "conversionExecuted": False, "verification": request["existingEvidenceVerification"]}
    else:
        first = run_stage(attempt, "IFCOPENSHELL", IFC_IMAGE,
            [*source_mount, "--mount", f"type=bind,src={evidence_work},dst=/output"],
            ["--attempt-root", "/", "--source", "input/model.ifc", "--output", "output/evidence", "--worker-build-id", worker_build],
            entrypoint="/usr/local/bin/zhuoyu-ifc-evidence")
    stages.append(first)
    if first["exitCode"] == 0 and not first["timedOut"]:
        request["evidenceVerification"] = validate_evidence(evidence, checksum, source_stat.st_size, worker_build)
        (attempt / "request.json").write_bytes(base.json_bytes(request))
        mounts = [*source_mount, "--mount", f"type=bind,src={evidence},dst=/input/evidence,readonly",
                  "--mount", f"type=bind,src={candidate_work},dst=/output"]
        if options.local_sharded_preview:
            mounts += ["--mount", f"type=bind,src={helper},dst=/runner/local-sharded-preview.mjs,readonly"]
            command = ["/runner/local-sharded-preview.mjs", "--input", "/input/model.ifc", "--evidence", "/input/evidence", "--output", "/output/artifacts",
                       "--fragments-image-digest", FRAGMENTS_IMAGE, "--ifc-image-digest", IFC_IMAGE, "--model-id", model_id]
        else:
            command = ["/app/dist/src/candidate-bootstrap.js", "--input", "/input/model.ifc", "--evidence", "/input/evidence", "--output", "/output/artifacts",
                       "--worker-build-id", FRAGMENTS_IMAGE, "--ifc-image-digest", IFC_IMAGE, "--model-id", model_id]
        second = run_stage(attempt, "MAC_PREVIEW_SHARDED" if options.local_sharded_preview else "FRAGMENTS", FRAGMENTS_IMAGE, mounts, command)
        stages.append(second)
    final_source = source.stat()
    unchanged = (source_stat.st_size, source_stat.st_mtime_ns, checksum) == (final_source.st_size, final_source.st_mtime_ns, base.sha256(source))
    succeeded = len(stages) == 2 and all(s["exitCode"] == 0 and not s["timedOut"] for s in stages) and unchanged
    result = {"finishedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "elapsedSeconds": round(time.monotonic() - started, 3),
              "stages": stages, "sourceUnchanged": unchanged, "status": "SUCCEEDED" if succeeded else "FAILED",
              "attempt": str(attempt), "profile": request["profile"], "formalState": request["formalState"]}
    if options.local_sharded_preview:
        result.update({"publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": False, "standardCandidateCompliant": False})
    if succeeded and options.local_sharded_preview:
        try:
            verifier_spec = importlib.util.spec_from_file_location("verify_local_preview", Path(__file__).with_name("verify-local-preview.py"))
            assert verifier_spec and verifier_spec.loader
            verifier = importlib.util.module_from_spec(verifier_spec)
            verifier_spec.loader.exec_module(verifier)
            verification = verifier.verify_preview(attempt, candidate_work / "artifacts")
            (candidate_work / "artifacts").rename(attempt / "artifacts")
            verification["artifactsDirectory"] = str(attempt / "artifacts")
            verifier.write_receipts(verification, attempt, create=False)
            result.update({"status": "LOCAL_PREVIEW_VERIFIED", "artifactsDirectory": verification["artifactsDirectory"],
                           "manifestSha256": verification["manifestSha256"], "verifiedFileCount": verification["verifiedFileCount"],
                           "verification": str(attempt / "verification.json")})
        except (ValueError, OSError, KeyError) as error:
            succeeded = False
            result.update({"status": "LOCAL_PREVIEW_VALIDATION_FAILED", "validationError": str(error)})
    elif succeeded:
        result["status"] = "SUCCEEDED_CANDIDATE_UNBOUND"
        output = candidate_work / "artifacts"
        manifest = json.loads((output / "manifest.json").read_text())
        expected_config = {
            "fragments": {"compressed": True, "coordinateToOrigin": True, "includeRelationNames": True,
                          "includeUniqueAttributes": True, "packageVersion": "3.4.7", "webIfcVersion": "0.0.77"},
            "ifcAnalysis": {"converter": {"imageDigest": IFC_IMAGE, "name": "IFCOPENSHELL", "version": "0.8.5", "workerBuildId": worker_build},
                            "manifestSchemaVersion": "bim-lw-ifc-analysis/1", "profile": "IFC_OPEN_SHELL_ANALYSIS_V1"},
            "preview": {"height": 900, "renderer": "SOFTWARE_SURFACE_V1", "width": 1600},
            "thumbnail": {"height": 512, "renderer": "SOFTWARE_SURFACE_V1", "width": 512},
        }
        (attempt / "expected-conversion-config.json").write_bytes(base.json_bytes(expected_config))
        if ({p.name for p in output.iterdir()} != set(base.SLOTS.values()) | {"manifest.json"}
            or manifest.get("publicationState") != "CANDIDATE_UNBOUND"
            or manifest.get("readyForBimView") is not False
            or manifest["source"]["checksum"] != checksum
            or manifest["source"]["sizeBytes"] != source_stat.st_size
            or manifest["converter"]["workerBuildId"] != FRAGMENTS_IMAGE
            or manifest.get("config", {}).get("parameters") != expected_config
            or manifest.get("config", {}).get("hash") != base.sha256(attempt / "expected-conversion-config.json")
            or len(manifest["artifacts"]) != len(base.SLOTS)):
            raise ValueError("Native candidate manifest integrity mismatch")
        for slot, filename in base.SLOTS.items():
            descriptor = next(item for item in manifest["artifacts"] if item["slot"] == slot)
            if descriptor["path"] != filename or descriptor["checksum"] != base.sha256(output / filename) or descriptor["sizeBytes"] != (output / filename).stat().st_size:
                raise ValueError("Native artifact integrity mismatch: " + filename)
        quality = json.loads((output / "quality-report.json").read_text())
        if quality.get("status") != "PASS":
            raise ValueError("Native worker quality report did not pass")
        output.rename(attempt / "artifacts")
        output = attempt / "artifacts"
        result.update({"artifactsDirectory": str(output), "manifestSha256": base.sha256(output / "manifest.json"),
                       "artifactSizesBytes": {p.name: p.stat().st_size for p in output.iterdir()}})
        (attempt / "SHA256SUMS").write_text("".join(base.sha256(p) + "  artifacts/" + p.name + "\n" for p in sorted(output.iterdir())))
    (attempt / "result.json").write_bytes(base.json_bytes(result))
    base.emit(result)
    return 0 if succeeded else 1


if __name__ == "__main__":
    raise SystemExit(main())
