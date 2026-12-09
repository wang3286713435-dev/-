#!/usr/bin/env python3
"""Fresh offline Mac native previews; never standard candidates, formal READY or DB writes.

Pinned IfcOpenShell reads semantics only. Pinned webIfc/Fragments produces geometry.
Independent source geometry validation remains NOT_COMPLETED even after local QA.
"""
from __future__ import annotations
import argparse
import datetime as dt
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import stat
import struct
import time
import uuid

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("mac_preview_base", HERE / "convert-sample.py")
assert spec and spec.loader
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
IFC_IMAGE = "sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2"
FRAGMENTS_IMAGE = "sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a"
PROFILE = "MAC_NATIVE_PREVIEW"
HELPERS = ["mac-native-semantic-inventory.py", "mac-native-preview.mjs", "mac-native-preview-core.mjs", "mac-native-unit-probe.mjs", "convert-mac-native-preview.py", "convert-sample.py"]
SLOTS = {**base.SLOTS}
SLOTS.pop("PROPERTIES")
SLOTS["LOCAL_PROPERTIES_SUMMARY"] = "properties.json"


def require(value, message):
    if not value:
        raise ValueError(message)


def file_check(path, descriptor=None):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "Unsafe preview file: " + str(path))
    if descriptor:
        require(info.st_size == descriptor["sizeBytes"] and base.sha256(path) == descriptor["checksum"], "Preview checksum/size mismatch: " + str(path))


def verify_artifacts(attempt, output, request):
    """Host-side readback binds every byte, property shard and source identity."""
    manifest_path = output / "manifest.json"
    file_check(manifest_path)
    manifest = json.loads(manifest_path.read_text())
    require(manifest.get("manifestSchemaVersion") == "bim-lw-local-preview-artifact-set/1" and manifest.get("profile") == PROFILE
            and manifest.get("publicationState") == "LOCAL_PREVIEW_ONLY" and manifest.get("readyForBimView") is False
            and manifest.get("standardCandidateCompliant") is False, "Local publication boundary mismatch")
    source = Path(request["source"])
    require(base.sha256(source) == manifest["source"]["checksum"] == manifest["source"]["checksumAfter"] == request["sourceSha256"]
            and source.stat().st_size == request["sourceSizeBytes"] == manifest["source"]["sizeBytes"], "Source changed")
    require(manifest["modelId"] == request["modelId"] == "bimmodel_" + request["sourceSha256"], "Model ID mismatch")
    require(manifest["converter"]["workerBuildId"] == request["fragmentsImage"] == FRAGMENTS_IMAGE
            and manifest["config"]["parameters"]["ifcAnalysis"]["imageDigest"] == IFC_IMAGE == request["ifcImage"], "Pinned image mismatch")
    require(hashlib.sha256(base.json_bytes(manifest["config"]["parameters"])).hexdigest() == manifest["config"]["hash"], "Canonical config hash mismatch")
    for helper in manifest["localPackager"]["helpers"]:
        require(helper["name"] in request["frozenHelpers"] and helper["checksum"] == request["frozenHelpers"][helper["name"]], "Helper binding mismatch")
        require(base.sha256(attempt / "helpers" / helper["name"]) == helper["checksum"], "Frozen helper changed")
    require(manifest["localPackager"]["standardCandidatePipelineModified"] is False, "Standard pipeline was changed")
    descriptors = manifest["artifacts"]
    require(len(descriptors) == len(SLOTS) and {x["slot"]: x["path"] for x in descriptors} == SLOTS, "Unexpected local artifact slots")
    for descriptor in descriptors:
        file_check(output / descriptor["path"], descriptor)
    require({p.name for p in output.iterdir()} == set(SLOTS.values()) | {"manifest.json", "properties"}, "Unexpected root artifact inventory")
    semantic = json.loads((attempt / "semantic" / "semantic-inventory.json").read_text())
    require(semantic["source"]["checksum"] == request["sourceSha256"] and semantic["source"]["sizeBytes"] == request["sourceSizeBytes"]
            and semantic["provenance"]["geometryCreateShapeCalled"] is False, "Semantic evidence/source mismatch")
    products = {p["expressId"]: p for p in semantic["products"]}
    components = json.loads((output / "component-index.json").read_text())["components"]
    by_id = {c["localId"]: c for c in components}
    require(len(by_id) == len(components) > 0 and len({c["sourceStableId"] for c in components}) == len(components), "Empty/duplicate component index")
    for component in components:
        product = products.get(component["localId"])
        require(product and product["globalId"] == component["sourceStableId"] and product["ifcClass"].upper() == component["ifcClass"].upper(), "Source product identity join mismatch")
    local = manifest["localPreview"]
    require(local["independentGeometryValidation"] == "NOT_COMPLETED" and local["validationProfile"] == "SEMANTIC_REPRESENTATION_COVERAGE", "Independent validation must remain incomplete")
    layout = local["properties"]
    summary = json.loads((output / "properties.json").read_text())
    require(summary["profile"] == PROFILE and summary["contentScope"] == "SUMMARY_ONLY" and summary["complete"] is False
            and layout["layout"] == "PER_COMPONENT" and layout["shardSchemaVersion"] == "bim-lw-local-component-properties/1", "Property layout mismatch")
    require(len(layout["shards"]) == layout["recordCount"] == len(components) == len(summary["records"]), "Property coverage mismatch")
    require([x["localId"] for x in layout["shards"]] == [x["localId"] for x in components], "Property shard order mismatch")
    file_check(output / layout["summary"]["path"], layout["summary"])
    summaries = {x["localId"]: x for x in summary["records"]}
    require(len(summaries) == len(components), "Duplicate summary ID")
    original = hashlib.sha256()
    prefix = b'{\n  "records": [\n'
    original.update(prefix)
    size, total_shards, max_shard, property_values = len(prefix), 0, 0, 0
    for index, descriptor in enumerate(layout["shards"]):
        require(descriptor["path"] == f'properties/component-{descriptor["localId"]}.json', "Unsafe shard path")
        file_check(output / descriptor["path"], descriptor)
        content = (output / descriptor["path"]).read_bytes()
        payload = json.loads(content)
        record = payload["record"]
        require(payload["schemaVersion"] == layout["shardSchemaVersion"] and record["localId"] == descriptor["localId"]
                and record["sourceStableId"] == descriptor["sourceStableId"] == by_id[record["localId"]]["sourceStableId"], "Shard identity mismatch")
        attributes = {k: v for k, v in record["attributes"].items() if v is None or isinstance(v, (str, int, float, bool))}
        brief = summaries[record["localId"]]
        require(brief["attributes"] == attributes and brief["propertySets"] == [] and brief["sourceStableId"] == record["sourceStableId"]
                and brief["ifcType"] == by_id[record["localId"]]["ifcClass"], "Scalar summary mismatch")
        property_values += sum(len(p["properties"]) for p in record["propertySets"])
        left, right = b'{\n  "record": ', b',\n  "schemaVersion": "bim-lw-local-component-properties/1"\n}\n'
        require(content.startswith(left) and content.endswith(right), "Noncanonical shard serialization")
        lines = content[len(left):-len(right)].split(b"\n")
        require(all(line.startswith(b"  ") for line in lines[1:]), "Invalid record indentation")
        canonical = b"\n".join([b"    " + lines[0]] + [b"    " + line[2:] for line in lines[1:]])
        canonical += b",\n" if index + 1 < len(layout["shards"]) else b"\n"
        original.update(canonical)
        size += len(canonical)
        total_shards += len(content)
        max_shard = max(max_shard, len(content))
    suffix = b'  ],\n  "schemaVersion": "bim-lw-properties/1"\n}\n'
    original.update(suffix)
    size += len(suffix)
    require(size == layout["originalPropertiesJsonBytes"] and original.hexdigest() == layout["originalPropertiesJsonSha256"]
            and total_shards == layout["totalShardBytes"] and max_shard == layout["maxShardSizeBytes"], "Full original property reconstruction mismatch")
    geometry = next(d for d in descriptors if d["slot"] == "FRAGMENTS_MODEL")
    unit = manifest["geometryUnit"]
    require(unit == {"evidence": "CONVERTER_GEOMETRY_FRAME", "symbol": "m", "metersPerUnit": 1, "fragmentSha256": geometry["checksum"]}, "Geometry frame binding mismatch")
    frame = manifest["geometryFrameEvidence"]
    require(frame["converterImageDigest"] == FRAGMENTS_IMAGE and frame["fragmentSha256"] == geometry["checksum"]
            and len(frame["actualGeometryProbes"]) == 2 and {p["sourceLengthUnit"] for p in frame["actualGeometryProbes"]} == {"METRE", "MILLI_METRE"}
            and all(p["passed"] and all(abs(v - [2, 3, 4][i]) < 0.00001 for i, v in enumerate(p["observedSortedExtents"])) for p in frame["actualGeometryProbes"]), "Actual geometry unit probes failed")
    quality = json.loads((output / "quality-report.json").read_text())
    metadata = json.loads((output / "model-metadata.json").read_text())
    require(quality["status"] == "LOCAL_PREVIEW_VERIFIED" and quality["independentGeometryValidation"] == "NOT_COMPLETED"
            and quality["standardCandidateCompliant"] is False and quality["standardCandidate"]["accepted"] is False
            and metadata["triangleCount"] == quality["geometry"]["triangleCount"] > 0
            and quality["sourceRepresentationCoverage"] == manifest["sourceRepresentationCoverage"], "Quality boundary mismatch")
    coverage = quality["sourceRepresentationCoverage"]
    expected_missing = [p["expressId"] for p in semantic["products"] if p["pickableCandidate"] and p["expressId"] not in by_id]
    expected_extra = [c["localId"] for c in components if not products[c["localId"]]["pickableCandidate"]]
    require([p["expressId"] for p in coverage["missingCandidates"]] == expected_missing and [p["expressId"] for p in coverage["extraGeometry"]] == expected_extra
            and coverage["independentTessellationVerified"] is False and coverage["sourceRepresentationCoverage"] == "NOT_VERIFIED_BY_INDEPENDENT_TESSELLATION", "Semantic discrepancy inventory mismatch")
    for name, expected in [("thumbnail.png", (512, 512)), ("preview.png", (1600, 900))]:
        image = (output / name).read_bytes()
        require(image[:8] == b"\x89PNG\r\n\x1a\n" and struct.unpack(">II", image[16:24]) == expected, "Invalid preview PNG")
    files = sorted(p for p in output.rglob("*") if p.is_file())
    require(len(files) == len(components) + 9, "Recursive output inventory mismatch")
    for path in files:
        file_check(path)
    return {"profile": PROFILE, "publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": False, "standardCandidateCompliant": False,
            "independentGeometryValidation": "NOT_COMPLETED", "sourceUnchanged": True, "allArtifactHashesAndSizesVerified": True,
            "completeOriginalPropertiesReconstructed": True, "originalPropertiesJsonSha256": original.hexdigest(), "originalPropertiesJsonBytes": size,
            "manifestSha256": base.sha256(manifest_path), "fragmentSha256": geometry["checksum"], "geometryUnit": unit,
            "componentCount": len(components), "triangleCount": metadata["triangleCount"], "verifiedFileCount": len(files),
            "completePropertyValueCount": property_values, "semanticMissingCount": len(expected_missing), "semanticExtraCount": len(expected_extra)}


def run_stage(attempt, stage, image, mounts, command, timeout, entrypoint=None):
    name = "mac-native-preview-" + stage.lower() + "-" + uuid.uuid4().hex[:10]
    args = ["run", "--detach", "--name", name, *base.limits("linux/arm64")]
    if entrypoint:
        args += ["--entrypoint", entrypoint]
    args += [*mounts, image, *command]
    (attempt / (stage + "-command.json")).write_bytes(base.json_bytes(["docker", *args]))
    container = base.docker(*args).stdout.strip()
    (attempt / (stage + "-container-id")).write_text(container + "\n")
    started = time.monotonic()
    timed_out, last_emit = False, -20
    while True:
        state = json.loads(base.docker("inspect", "--format", "{{json .State}}", container).stdout)
        if not state["Running"]:
            break
        elapsed = time.monotonic() - started
        if elapsed - last_emit >= 20:
            base.emit({"profile": PROFILE, "phase": stage, "elapsedSeconds": round(elapsed), "containerId": container, "attempt": str(attempt)})
            last_emit = elapsed
        if elapsed > timeout:
            # Stop only this newly created local preview stage, never another batch.
            base.docker("stop", "--timeout", "10", container)
            timed_out = True
            state = json.loads(base.docker("inspect", "--format", "{{json .State}}", container).stdout)
            break
        time.sleep(3)
    logs = base.docker("logs", container, check=False)
    (attempt / (stage + ".stdout.log")).write_text(logs.stdout)
    (attempt / (stage + ".stderr.log")).write_text(logs.stderr)
    (attempt / (stage + "-inspection.json")).write_text(base.docker("inspect", container).stdout)
    result = {"stage": stage, "containerId": container, "exitCode": state["ExitCode"], "oomKilled": state["OOMKilled"], "timedOut": timed_out, "elapsedSeconds": round(time.monotonic() - started, 3)}
    (attempt / (stage + "-result.json")).write_bytes(base.json_bytes(result))
    require(result["exitCode"] == 0 and not timed_out, stage + " stage failed; see frozen logs")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--output-root", type=Path, required=True)
    parser.add_argument("--stage-timeout-seconds", type=int, default=1200)
    options = parser.parse_args()
    require(options.stage_timeout_seconds > 0, "Positive stage timeout required")
    require(not options.source.is_symlink(), "Source must not be a symlink")
    source = options.source.resolve(strict=True)
    file_check(source)
    before = source.stat()
    checksum = base.sha256(source)
    require(checksum == options.expected_sha256, "Source SHA differs from authorized inventory")
    images = json.loads(base.docker("image", "inspect", IFC_IMAGE, FRAGMENTS_IMAGE).stdout)
    require([x["Id"] for x in images] == [IFC_IMAGE, FRAGMENTS_IMAGE] and all(x["Architecture"] == "arm64" for x in images), "Pinned native image identity mismatch")
    options.output_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    attempt = options.output_root / ("fresh-attempt-" + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex[:8])
    attempt.mkdir(mode=0o700)
    helpers = attempt / "helpers"
    helpers.mkdir(mode=0o700)
    for name in HELPERS:
        shutil.copyfile(HERE / name, helpers / name)
        (helpers / name).chmod(0o444)
    semantic, work = attempt / "semantic", attempt / "candidate-work"
    for directory in (semantic, work):
        directory.mkdir(mode=0o777)
        directory.chmod(0o777)
    request = {"profile": PROFILE, "publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": False, "standardCandidateCompliant": False,
               "independentGeometryValidation": "NOT_COMPLETED", "validationProfile": "SEMANTIC_REPRESENTATION_COVERAGE",
               "startedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "source": str(source), "sourceSha256": checksum,
               "sourceSizeBytes": before.st_size, "sourceMtimeNs": before.st_mtime_ns, "modelId": "bimmodel_" + checksum,
               "ifcImage": IFC_IMAGE, "fragmentsImage": FRAGMENTS_IMAGE, "pinnedImageInspections": images,
               "frozenHelpers": {name: base.sha256(helpers / name) for name in HELPERS}, "attempt": str(attempt)}
    (attempt / "request.json").write_bytes(base.json_bytes(request))
    result = {"profile": PROFILE, "publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": False, "standardCandidateCompliant": False,
              "independentGeometryValidation": "NOT_COMPLETED", "attempt": str(attempt), "stages": []}
    mount = ["--mount", f"type=bind,src={source},dst=/input/model.ifc,readonly", "--mount", f"type=bind,src={helpers},dst=/runner,readonly"]
    started = time.monotonic()
    try:
        result["stages"].append(run_stage(attempt, "SEMANTIC", IFC_IMAGE, [*mount, "--mount", f"type=bind,src={semantic},dst=/output"],
            ["/runner/mac-native-semantic-inventory.py", "--input", "/input/model.ifc", "--output", "/output/semantic-inventory.json"], options.stage_timeout_seconds, "/usr/local/bin/python"))
        result["stages"].append(run_stage(attempt, "FRAGMENTS", FRAGMENTS_IMAGE, [*mount, "--mount", f"type=bind,src={semantic},dst=/semantic,readonly", "--mount", f"type=bind,src={work},dst=/output"],
            ["--max-old-space-size=3072", "/runner/mac-native-preview.mjs", "--input", "/input/model.ifc", "--semantic-inventory", "/semantic/semantic-inventory.json",
             "--output", "/output/artifacts", "--model-id", request["modelId"], "--ifc-image-digest", IFC_IMAGE, "--fragments-image-digest", FRAGMENTS_IMAGE], options.stage_timeout_seconds))
        after = source.stat()
        require((before.st_size, before.st_mtime_ns, checksum) == (after.st_size, after.st_mtime_ns, base.sha256(source)), "Source changed during preview")
        verification = verify_artifacts(attempt, work / "artifacts", request)
        # One atomic rename publishes the whole verified artifact set, never partial files.
        (work / "artifacts").rename(attempt / "artifacts")
        output = attempt / "artifacts"
        result.update({**verification, "status": "LOCAL_PREVIEW_VERIFIED", "artifactsDirectory": str(output)})
        (attempt / "verification.json").write_bytes(base.json_bytes(verification))
        (attempt / "SHA256SUMS").write_text("".join(base.sha256(p) + "  artifacts/" + p.relative_to(output).as_posix() + "\n" for p in sorted(output.rglob("*")) if p.is_file()))
    except Exception as error:
        result.update({"status": "LOCAL_PREVIEW_FAILED", "error": str(error), "sourceUnchanged": base.sha256(source) == checksum})
    result.update({"finishedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "elapsedSeconds": round(time.monotonic() - started, 3)})
    (attempt / "result.json").write_bytes(base.json_bytes(result))
    base.emit(result)
    return 0 if result["status"] == "LOCAL_PREVIEW_VERIFIED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
