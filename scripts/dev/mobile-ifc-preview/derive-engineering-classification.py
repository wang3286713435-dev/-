#!/usr/bin/env python3
"""Derive source-only IFC type evidence for an existing immutable local preview.

Only explicit IfcRelDefinesByType references are used. Names never classify an
instance, its original IFC class is retained, and no geometry is converted.
"""
from __future__ import annotations

import argparse
import collections
import datetime as dt
import hashlib
import json
from pathlib import Path
import re
import uuid


TYPE_CLASSES = {name.upper(): name for name in (
    "IfcDuctSegmentType", "IfcDuctFittingType", "IfcCableCarrierSegmentType", "IfcCableCarrierFittingType",
    "IfcPipeSegmentType", "IfcPipeFittingType", "IfcValveType", "IfcFireSuppressionTerminalType",
    "IfcBuildingElementProxyType", "IfcAirTerminalType",
)}
ENTITY = re.compile(r"#(\d+)\s*=\s*(IFC[A-Z0-9_]+)\((.*)\);\s*$")


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def encoded(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, allow_nan=False, sort_keys=True, indent=2) + "\n").encode("utf-8")


def split_step(value: str) -> list[str]:
    fields, start, depth, quoted, index = [], 0, 0, False, 0
    while index < len(value):
        char = value[index]
        if char == "'":
            if quoted and index + 1 < len(value) and value[index + 1] == "'":
                index += 2
                continue
            quoted = not quoted
        elif not quoted:
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
            elif char == "," and depth == 0:
                fields.append(value[start:index].strip())
                start = index + 1
        index += 1
    if quoted or depth:
        raise ValueError("Unbalanced STEP entity declaration")
    return fields + [value[start:].strip()]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--output-root", type=Path, required=True)
    options = parser.parse_args()
    source, artifacts = options.source.resolve(strict=True), options.artifacts.resolve(strict=True)
    source_hash = digest(source)
    before = source.stat()
    if source_hash != options.expected_sha256:
        raise ValueError("Source checksum does not match the explicitly admitted IFC")
    base_manifest_path = artifacts / "manifest.json"
    base = json.loads(base_manifest_path.read_text())
    index_path = artifacts / "component-index.json"
    index = json.loads(index_path.read_text())["components"]
    if base["source"]["checksum"] != source_hash or base["source"]["sizeBytes"] != before.st_size:
        raise ValueError("Existing preview belongs to another source")
    index_descriptor = next(item for item in base["artifacts"] if item["slot"] == "COMPONENT_INDEX")
    if index_descriptor["checksum"] != digest(index_path) or index_descriptor["sizeBytes"] != index_path.stat().st_size:
        raise ValueError("Existing component index integrity mismatch")
    by_id = {component["localId"]: component for component in index}
    if len(by_id) != len(index):
        raise ValueError("Duplicate component identities")
    types, relations, products, renderings, styles, assignments, styled_items = {}, [], {}, {}, {}, {}, []
    declaration_count = 0
    with source.open("rt", encoding="utf-8", errors="strict") as stream:
        for line in stream:
            match = ENTITY.match(line)
            if not match:
                continue
            declaration_count += 1
            identity, kind, raw = int(match[1]), match[2], match[3]
            if identity in by_id or kind in TYPE_CLASSES or kind in {
                "IFCRELDEFINESBYTYPE", "IFCSURFACESTYLERENDERING", "IFCSURFACESTYLE",
                "IFCPRESENTATIONSTYLEASSIGNMENT", "IFCSTYLEDITEM",
            }:
                fields = split_step(raw)
            else:
                continue
            if identity in by_id:
                guid = fields[0][1:-1].replace("''", "'") if fields[0].startswith("'") and fields[0].endswith("'") else None
                if kind != by_id[identity]["ifcClass"].upper() or guid != by_id[identity]["sourceStableId"]:
                    raise ValueError("Preview localId does not match original STEP class and GlobalId")
                products[identity] = {"ifcClass": by_id[identity]["ifcClass"], "globalId": guid}
            if kind in TYPE_CLASSES:
                predefined = fields[-1][1:-1] if re.fullmatch(r"\.[A-Z0-9_]+\.", fields[-1]) else None
                types[identity] = {"class": TYPE_CLASSES[kind], "predefinedType": predefined}
            elif kind == "IFCRELDEFINESBYTYPE":
                if len(fields) != 6 or not re.fullmatch(r"#\d+", fields[5]):
                    raise ValueError("Unsupported explicit type relationship declaration")
                related = fields[4]
                if not re.fullmatch(r"\(\s*#\d+(?:\s*,\s*#\d+)*\s*\)", related):
                    raise ValueError("Unsupported explicit related-object reference list")
                relations.append((identity, [int(value) for value in re.findall(r"#(\d+)", related)], int(fields[5][1:])))
            elif kind == "IFCSURFACESTYLERENDERING":
                literal = fields[1]
                transparency = None if literal == "$" else float(literal)
                if transparency is not None and not 0 <= transparency <= 1:
                    raise ValueError("SurfaceStyleRendering Transparency is outside its IFC ratio range")
                renderings[identity] = {"transparencyLiteral": literal, "transparency": transparency}
            elif kind == "IFCSURFACESTYLE":
                styles[identity] = [int(value) for value in re.findall(r"#(\d+)", fields[2])]
            elif kind == "IFCPRESENTATIONSTYLEASSIGNMENT":
                assignments[identity] = [int(value) for value in re.findall(r"#(\d+)", fields[0])]
            elif kind == "IFCSTYLEDITEM":
                styled_items.append({"id": identity, "target": int(fields[0][1:]) if re.fullmatch(r"#\d+", fields[0]) else None,
                                     "styles": [int(value) for value in re.findall(r"#(\d+)", fields[1])]})
    if set(products) != set(by_id):
        raise ValueError("Not all preview identities were verified against original STEP declarations")
    resolved = {}
    for relation_id, related, type_id in relations:
        for local_id in related:
            if local_id not in by_id:
                continue
            if local_id in resolved:
                raise ValueError("Ambiguous multiple explicit type relationships for one geometry instance")
            if type_id not in types:
                raise ValueError("Explicit geometry type target is not an admitted concrete IFC type class")
            component, target = by_id[local_id], types[type_id]
            resolved[local_id] = {"localId": local_id, "sourceStableId": component["sourceStableId"], "sourceIfcClass": component["ifcClass"],
                                  "resolvedIfcTypeClass": target["class"], "typeId": type_id, "relId": relation_id,
                                  "predefinedType": target["predefinedType"]}
    unresolved = [{"localId": c["localId"], "sourceStableId": c["sourceStableId"], "sourceIfcClass": c["ifcClass"],
                   "reason": "NO_EXPLICIT_TYPE_RELATIONSHIP"} for c in index if c["localId"] not in resolved]
    now = dt.datetime.now(dt.timezone.utc)
    generator_hash = digest(Path(__file__))
    result = {
        "schemaVersion": "bim-lw-engineering-classification-evidence/1", "sourceSha256": source_hash,
        "sourceSizeBytes": before.st_size, "sourceIfcSchema": base["source"]["ifcSchema"],
        "baseArtifactManifestSha256": digest(base_manifest_path), "componentIndexSha256": digest(index_path),
        "deriveEvidence": {"method": "IFC_REL_DEFINES_BY_TYPE_V1", "relationshipClass": "IfcRelDefinesByType",
                           "noNameInference": True, "originalIfcClassPreserved": True, "generatorSha256": generator_hash},
        "instances": [resolved[key] for key in sorted(resolved)], "unresolved": unresolved,
        "summary": {"geometryInstanceCount": len(index), "resolvedInstanceCount": len(resolved), "unresolvedInstanceCount": len(unresolved),
                    "explicitRelationshipCount": len(relations), "resolvedIfcTypeClassCounts": dict(collections.Counter(item["resolvedIfcTypeClass"] for item in resolved.values()))},
    }
    def rendering_refs(reference: int, active: set[int]) -> set[int]:
        if reference in active:
            raise ValueError("Cyclic style assignment")
        if reference in renderings:
            return {reference}
        next_refs = styles.get(reference, assignments.get(reference, []))
        found = set()
        for child in next_refs:
            found.update(rendering_refs(child, active | {reference}))
        return found
    application_counts = collections.Counter()
    for item in styled_items:
        for reference in item["styles"]:
            for rendering in rendering_refs(reference, set()):
                if item["target"] is not None:
                    application_counts[rendering] += 1
    material = {
        "schemaVersion": "bim-lw-source-material-measurements/1", "sourceSha256": source_hash,
        "method": "IFC_SURFACE_STYLE_RENDERING_TRANSPARENCY_FIELD_V1",
        "surfaceStyleRenderingCount": len(renderings), "surfaceStyleCount": len(styles),
        "presentationStyleAssignmentCount": len(assignments), "styledItemCount": len(styled_items),
        "styledItemsWithTargetCount": sum(item["target"] is not None for item in styled_items),
        "transparencyLiteralCounts": dict(collections.Counter(item["transparencyLiteral"] for item in renderings.values())),
        "renderingStyleAppliedReferenceCount": sum(application_counts.values()),
        "unprovidedTransparencyIsNotAssumed": True,
        "renderingStyles": [{"styleId": key, **value, "appliedStyledItemReferenceCount": application_counts[key]} for key, value in sorted(renderings.items())],
        "boundary": "Style applications target IFC representation items, not a fabricated per-component material allocation",
    }
    after = source.stat()
    if digest(source) != source_hash or (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
        raise ValueError("Source changed during derivation")
    options.output_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    output = options.output_root / ("engineering-classification-" + now.strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex[:8])
    output.mkdir(mode=0o700)
    (output / "engineering-classification.json").write_bytes(encoded(result))
    (output / "source-material-measurements.json").write_bytes(encoded(material))
    files = [output / "engineering-classification.json", output / "source-material-measurements.json"]
    bundle = {"schemaVersion": "bim-lw-local-source-sidecar-bundle/1", "publicationState": "LOCAL_SOURCE_EVIDENCE",
              "sourceSha256": source_hash, "baseArtifactManifestSha256": digest(base_manifest_path),
              "files": [{"path": p.name, "checksum": digest(p), "sizeBytes": p.stat().st_size} for p in files]}
    (output / "bundle-manifest.json").write_bytes(encoded(bundle))
    (output / "SHA256SUMS").write_text("".join(digest(p) + "  " + p.name + "\n" for p in sorted(files + [output / "bundle-manifest.json"])), encoding="ascii")
    (output / "private-derivation-receipt.json").write_bytes(encoded({"source": str(source), "baseArtifacts": str(artifacts), "sourceUnchanged": True,
        "allGeometryGlobalIdsAndClassesMatched": True, "geometryConversionExecuted": False, "stepDeclarationCount": declaration_count,
        "generator": str(Path(__file__).resolve()), "generatorSha256": generator_hash, "generatedAtUtc": now.isoformat()}))
    print(json.dumps({"output": str(output), "classificationSha256": digest(output / "engineering-classification.json"),
                      "summary": result["summary"], "materialSummary": {key: value for key, value in material.items() if key != "renderingStyles"}}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
