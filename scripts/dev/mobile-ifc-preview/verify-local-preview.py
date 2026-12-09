#!/usr/bin/env python3
"""Independently verify a MAC_PREVIEW_SHARDED attempt without converting a model.

The default is read-only. --receipt-dir writes verification.json and SHA256SUMS
into a new directory, leaving the artifact package and prior receipts unchanged.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import stat
import struct


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def check_file(path: Path, descriptor: dict | None = None) -> int:
    details = path.lstat()
    require(stat.S_ISREG(details.st_mode) and details.st_nlink == 1,
            "Expected one regular, non-symlink, single-link file: " + str(path))
    if descriptor:
        require(details.st_size == descriptor["sizeBytes"] and digest(path) == descriptor["checksum"],
                "File checksum/size mismatch: " + str(path))
    return details.st_size


def read_json(path: Path) -> dict:
    check_file(path)
    return json.loads(path.read_text(encoding="utf-8"))


def verify_preview(attempt: Path, artifacts: Path | None = None) -> dict:
    attempt = attempt.resolve(strict=True)
    request = read_json(attempt / "request.json")
    if artifacts is None:
        result_path = attempt / "result.json"
        result = read_json(result_path) if result_path.exists() else {}
        artifacts = Path(result.get("artifactsDirectory", str(attempt / "artifacts")))
    output = artifacts.resolve(strict=True)
    require(output.is_relative_to(attempt), "Artifacts must be inside the recorded attempt")
    manifest = read_json(output / "manifest.json")
    require(manifest.get("manifestSchemaVersion") == "bim-lw-local-preview-artifact-set/1"
            and manifest.get("profile") == "MAC_PREVIEW_SHARDED"
            and manifest.get("publicationState") == "LOCAL_PREVIEW_ONLY"
            and manifest.get("readyForBimView") is False
            and manifest.get("standardCandidateCompliant") is False,
            "This verifier accepts only explicitly nonstandard local previews")
    source = Path(request["source"])
    require(digest(source) == manifest["source"]["checksum"] == request["sourceSha256"]
            and source.stat().st_size == manifest["source"]["sizeBytes"] == request["sourceSizeBytes"],
            "Source no longer matches the admitted IFC")
    require(manifest["modelId"] == request["modelId"] == "bimmodel_" + request["sourceSha256"],
            "Model/source identity mismatch")
    require(digest(Path(request["packagerPath"])) == manifest["localPackager"]["checksum"] == request["packagerSha256"]
            and manifest["localPackager"]["standardCandidatePipelineModified"] is False,
            "Packager identity changed")
    config_bytes = (json.dumps(manifest["config"]["parameters"], ensure_ascii=False, allow_nan=False,
                              sort_keys=True, indent=2) + "\n").encode("utf-8")
    require(hashlib.sha256(config_bytes).hexdigest() == manifest["config"]["hash"], "Canonical config hash mismatch")
    require(manifest["converter"]["workerBuildId"] == request["fragmentsImage"]
            and manifest["config"]["parameters"]["ifcAnalysis"]["imageDigest"] == request["ifcImage"],
            "Recorded converter image binding mismatch")
    expected_names = {"model.frag", "component-index.json", "relations.json", "properties.json", "model-metadata.json",
                      "quality-report.json", "thumbnail.png", "preview.png", "manifest.json", "properties"}
    require({p.name for p in output.iterdir()} == expected_names, "Unexpected root artifact inventory")
    expected_slots = {"FRAGMENTS_MODEL": "model.frag", "COMPONENT_INDEX": "component-index.json", "RELATIONS": "relations.json",
                      "MODEL_METADATA": "model-metadata.json", "LOCAL_PROPERTIES_SUMMARY": "properties.json", "QUALITY_REPORT": "quality-report.json",
                      "THUMBNAIL_IMAGE": "thumbnail.png", "PREVIEW_IMAGE": "preview.png"}
    require(len(manifest["artifacts"]) == len(expected_slots)
            and {d["slot"]: d["path"] for d in manifest["artifacts"]} == expected_slots,
            "Local artifact slots do not match the frozen local profile")
    for descriptor in manifest["artifacts"]:
        check_file(output / descriptor["path"], descriptor)
    components = read_json(output / "component-index.json")["components"]
    by_id = {c["localId"]: c for c in components}
    by_stable = {c["sourceStableId"]: c for c in components}
    require(len(by_id) == len(by_stable) == len(components) > 0, "Duplicate or empty component identities")
    evidence = Path(request["reuseEvidence"])
    evidence_manifest = read_json(evidence / "manifest.json")
    require(evidence_manifest["source"]["checksum"] == request["sourceSha256"], "Independent evidence source mismatch")
    for descriptor in evidence_manifest["artifacts"]:
        require(descriptor["path"] in {"model-metadata.json", "component-index.json", "quality-report.json"}, "Unknown evidence artifact")
        check_file(evidence / descriptor["path"], descriptor)
    expected_metadata = read_json(evidence / "model-metadata.json")
    expected = {c["sourceStableId"]: c for c in read_json(evidence / "component-index.json")["components"]}
    evidence_quality = read_json(evidence / "quality-report.json")
    failure_ids = evidence_quality.get("geometryFailureIds", [])
    require(failure_ids == evidence_quality.get("meshRepresentationGeometryFailureIds", [])
            and evidence_quality.get("geometryFailureClassification") == "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1",
            "Independent evidence has unconfirmed geometry failure identities")
    expected_ids = set(expected_metadata["geometricComponentIds"]) | set(failure_ids)
    excluded = {identity for identity in expected_ids if expected[identity]["ifcClass"].upper() == "IFCOPENINGELEMENT"}
    require(set(by_stable) == expected_ids - excluded, "Geometry coverage differs from independent IFC evidence")
    require(all(c["ifcClass"].upper() == expected[identity]["ifcClass"].upper() for identity, c in by_stable.items()),
            "IFC type differs from independent IFC evidence")
    coverage = manifest["componentCoverage"]
    require(coverage["complete"] is True and coverage["expectedGeometryComponents"] == len(components)
            and coverage["mappedGeometryComponents"] == len(components)
            and coverage["sourceGeometryComponents"] == len(expected_ids)
            and coverage["excludedNonPickableComponents"] == len(excluded), "Recorded coverage counts disagree with independent coverage")
    layout = manifest["localPreview"]["properties"]
    summary = read_json(output / "properties.json")
    require(layout["layout"] == "PER_COMPONENT" and summary["contentScope"] == "SUMMARY_ONLY"
            and summary["complete"] is False, "Summary is being represented as full properties")
    summaries = {record["localId"]: record for record in summary["records"]}
    require(len(summaries) == len(components) == layout["recordCount"] == len(layout["shards"])
            and len(summary["records"]) == len(summaries), "Property record count mismatch")
    require([d["localId"] for d in layout["shards"]] == [c["localId"] for c in components], "Shard identities/order differ from component index")
    check_file(output / layout["summary"]["path"], layout["summary"])
    require({p.name for p in (output / "properties").iterdir()} == {Path(d["path"]).name for d in layout["shards"]}, "Shard inventory mismatch")
    full_hash = hashlib.sha256()
    prefix = b'{\n  "records": [\n'
    full_hash.update(prefix)
    full_size, max_shard, total_shards, property_sets, property_values = len(prefix), 0, 0, 0, 0
    for ordinal, descriptor in enumerate(layout["shards"]):
        require(isinstance(descriptor["localId"], int) and descriptor["localId"] > 0
                and descriptor["path"] == f'properties/component-{descriptor["localId"]}.json', "Invalid shard path")
        size = check_file(output / descriptor["path"], descriptor)
        max_shard, total_shards = max(max_shard, size), total_shards + size
        content = (output / descriptor["path"]).read_bytes()
        payload = json.loads(content)
        require(payload["schemaVersion"] == "bim-lw-local-component-properties/1" and set(payload) == {"schemaVersion", "record"}, "Invalid shard wrapper")
        record = payload["record"]
        require(set(record) == {"localId", "sourceStableId", "attributes", "propertySets"}
                and record["localId"] == descriptor["localId"]
                and record["sourceStableId"] == descriptor["sourceStableId"] == by_id[descriptor["localId"]]["sourceStableId"], "Shard identity mismatch")
        scalar_attributes = {key: value for key, value in record["attributes"].items() if value is None or isinstance(value, (str, int, float, bool))}
        brief = summaries[record["localId"]]
        require(brief["sourceStableId"] == record["sourceStableId"] and brief["ifcType"] == by_id[record["localId"]]["ifcClass"]
                and brief["propertySets"] == [] and brief["attributes"] == scalar_attributes, "Summary differs from original scalar attributes")
        property_sets += len(record["propertySets"])
        for group in record["propertySets"]:
            require(set(group) == {"localId", "name", "attributes", "properties"}, "Incomplete property set record")
            require(all(set(value) == {"localId", "name", "value", "attributes"} for value in group["properties"]), "Incomplete property value record")
            property_values += len(group["properties"])
        # Reverse only the wrapper indentation; preserve string/number tokens and key order.
        left, right = b'{\n  "record": ', b',\n  "schemaVersion": "bim-lw-local-component-properties/1"\n}\n'
        require(content.startswith(left) and content.endswith(right), "Unexpected canonical shard serialization")
        lines = content[len(left):-len(right)].split(b"\n")
        require(all(line.startswith(b"  ") for line in lines[1:]), "Invalid record indentation")
        canonical = b"\n".join([b"    " + lines[0]] + [b"    " + line[2:] for line in lines[1:]])
        canonical += b",\n" if ordinal + 1 < len(layout["shards"]) else b"\n"
        full_hash.update(canonical)
        full_size += len(canonical)
    ending = b'  ],\n  "schemaVersion": "bim-lw-properties/1"\n}\n'
    full_hash.update(ending)
    full_size += len(ending)
    require(full_size == layout["originalPropertiesJsonBytes"] and max_shard == layout["maxShardSizeBytes"]
            and total_shards == layout["totalShardBytes"], "Reconstructed original properties/size metadata mismatch")
    relations = read_json(output / "relations.json")
    pending = [(node, 1) for node in relations["spatialTree"]]
    require(bool(pending), "Spatial tree is empty")
    seen, max_depth = set(), 0
    while pending:
        node, depth = pending.pop()
        require(node["localId"] not in seen and depth <= 256, "Cyclic, duplicate or over-deep spatial node")
        seen.add(node["localId"])
        max_depth = max(max_depth, depth)
        pending.extend((child, depth + 1) for child in node["children"])
    quality, metadata = read_json(output / "quality-report.json"), read_json(output / "model-metadata.json")
    expected_warning = "STANDARD_PROPERTIES_BUDGET_EXCEEDED" if full_size > layout["standardPropertiesBudgetBytes"] else "NONSTANDARD_LOCAL_PROPERTIES_LAYOUT"
    require(quality["status"] == "LOCAL_PREVIEW_VERIFIED" and quality["standardCandidateCompliant"] is False
            and quality["standardCandidate"]["accepted"] is False and expected_warning in quality["warnings"], "Invalid local quality/publication boundary")
    require(quality["componentCoverage"]["complete"] is True and quality["properties"]["completeOriginalRecordsPreserved"] is True
            and quality["componentCoverage"] == coverage
            and quality["geometry"]["triangleCount"] == metadata["triangleCount"] > 0, "Local geometry/property quality mismatch")
    for name, dimensions, key in [("thumbnail.png", (512, 512), "thumbnail"), ("preview.png", (1600, 900), "preview")]:
        content = (output / name).read_bytes()
        require(content[:8] == b"\x89PNG\r\n\x1a\n" and struct.unpack(">II", content[16:24]) == dimensions
                and quality["images"][key]["visiblePixelCount"] > 0, "Invalid or empty preview image")
    files = sorted(path for path in output.rglob("*") if path.is_file())
    for path in files:
        check_file(path)
    require(len(files) == len(layout["shards"]) + 9, "Unexpected recursive file inventory")
    return {
        "status": "VERIFIED_LOCAL_PREVIEW_ONLY", "verifiedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "profile": manifest["profile"], "publicationState": manifest["publicationState"], "standardCandidateCompliant": False,
        "readyForBimView": False, "sourceUnchanged": True, "sourceSha256": request["sourceSha256"], "sourceSizeBytes": source.stat().st_size,
        "artifactsDirectory": str(output), "manifestSha256": digest(output / "manifest.json"),
        "verifiedFileCount": len(files), "verifiedShardCount": len(layout["shards"]), "allFileHashesAndSizesMatch": True,
        "configCanonicalHashVerified": True, "coverageMatchesIndependentIfcEvidence": True,
        "componentCount": len(components), "sourceProductCount": expected_metadata["componentCount"], "triangleCount": metadata["triangleCount"],
        "geometryBytes": (output / "model.frag").stat().st_size, "summaryBytes": (output / "properties.json").stat().st_size,
        "originalPropertiesJsonBytes": full_size, "reconstructedOriginalPropertiesJsonSha256": full_hash.hexdigest(),
        "completePropertySetRecordCount": property_sets, "completePropertyValueRecordCount": property_values,
        "maxShardSizeBytes": max_shard, "totalShardBytes": total_shards, "totalPackageBytes": sum(path.stat().st_size for path in files),
        "spatialNodeCount": len(seen), "spatialMaxDepth": max_depth, "warnings": quality["warnings"],
        "fileSizesBytes": {path.name: path.stat().st_size for path in output.iterdir() if path.is_file()},
    }


def write_receipts(result: dict, directory: Path, *, create: bool = True) -> None:
    if create:
        directory.mkdir(parents=True, exist_ok=False, mode=0o700)
    output = Path(result["artifactsDirectory"])
    (directory / "verification.json").write_text(json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    (directory / "SHA256SUMS").write_text("".join(digest(path) + "  " + path.relative_to(output).as_posix() + "\n"
                                                    for path in sorted(output.rglob("*")) if path.is_file()), encoding="ascii")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--attempt", required=True, type=Path)
    parser.add_argument("--artifacts", type=Path, help="Default: result.json artifactsDirectory, then ATTEMPT/artifacts")
    parser.add_argument("--receipt-dir", type=Path, help="New directory for receipts; default verification is read-only")
    options = parser.parse_args()
    result = verify_preview(options.attempt, options.artifacts)
    if options.receipt_dir:
        write_receipts(result, options.receipt_dir)
    print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
