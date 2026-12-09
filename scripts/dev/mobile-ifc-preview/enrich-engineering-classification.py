#!/usr/bin/env python3
"""Add only explicit IFC type labels, type properties and system memberships.

Creates a new source-bound sidecar. Never changes the old sidecar or geometry.
"""
from __future__ import annotations

import argparse
import collections
import datetime as dt
import importlib.util
import json
from pathlib import Path
import re
import uuid

LEGACY_PATH = Path(__file__).with_name("derive-engineering-classification.py")
SPEC = importlib.util.spec_from_file_location("source_classification_v1", LEGACY_PATH)
LEGACY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(LEGACY)
MAX_TYPE_PROPERTY_SETS = 5_000
MAX_TYPE_PROPERTIES = 20_000
FAMILY_PROPERTIES = {"族名称", "FamilyName", "Family Name"}
SPEC_PROPERTIES = {"DN", "公称直径", "NominalDiameter", "Nominal Diameter", "直径", "Diameter",
                   "宽度", "Width", "高度", "Height", "尺寸", "规格", "型号", "型号：",
                   "Model", "ModelReference", "Model Reference", "ModelNumber", "Model Number"}


def step_string(literal: str) -> str | None:
    if literal == "$":
        return None
    if len(literal) > 65_536 or len(literal) < 2 or literal[0] != "'" or literal[-1] != "'":
        raise ValueError("Expected a bounded STEP string literal")
    value, result, index = literal[1:-1], [], 0
    while index < len(value):
        if value.startswith("''", index):
            result.append("'")
            index += 2
        elif value[index] == "'":
            raise ValueError("Unescaped STEP quote")
        elif value.startswith("\\\\", index):
            result.append("\\")
            index += 2
        elif value.startswith("\\X2\\", index) or value.startswith("\\X4\\", index):
            width = 4 if value.startswith("\\X2\\", index) else 8
            end = value.find("\\X0\\", index + 4)
            raw = value[index + 4:end] if end >= 0 else ""
            if not raw or len(raw) % width or not re.fullmatch(r"[0-9A-Fa-f]+", raw):
                raise ValueError("Invalid STEP Unicode escape")
            result.append(bytes.fromhex(raw).decode("utf-16-be" if width == 4 else "utf-32-be", errors="strict"))
            index = end + 4
        elif value.startswith("\\X\\", index):
            raw = value[index + 3:index + 5]
            if not re.fullmatch(r"[0-9A-Fa-f]{2}", raw):
                raise ValueError("Invalid STEP byte escape")
            result.append(bytes.fromhex(raw).decode("latin1"))
            index += 5
        elif value[index] == "\\":
            raise ValueError("Unsupported STEP alphabet escape; refusing lossy type names")
        else:
            result.append(value[index])
            index += 1
    return "".join(result)


def refs(literal: str) -> list[int]:
    if literal == "$":
        return []
    if not re.fullmatch(r"\(\s*#\d+(?:\s*,\s*#\d+)*\s*\)", literal):
        raise ValueError("Expected an explicit STEP reference set")
    result = [int(value) for value in re.findall(r"#(\d+)", literal)]
    if len(result) != len(set(result)):
        raise ValueError("Duplicate STEP set member")
    return result


def guid(literal: str) -> str:
    value = step_string(literal)
    if not value or not re.fullmatch(r"[0-3][0-9A-Za-z_$]{21}", value):
        raise ValueError("Invalid IFC compressed GlobalId")
    return value


def entities(source: Path):
    with source.open(encoding="utf-8", errors="strict") as stream:
        for line in stream:
            match = LEGACY.ENTITY.match(line)
            if match:
                yield int(match[1]), match[2], match[3]


def typed_value(literal: str):
    if literal == "$":
        return None, None
    match = re.fullmatch(r"(IFC[A-Z0-9_]+)\((.*)\)", literal)
    if not match:
        raise ValueError("Unsupported IFC property value wrapper")
    kind, raw = match[1], match[2]
    if raw.startswith("'"):
        return kind, step_string(raw)
    if raw in {".T.", ".F.", ".U."}:
        return kind, {".T.": True, ".F.": False, ".U.": None}[raw]
    if not re.fullmatch(r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[Ee][+-]?\d+)?", raw):
        raise ValueError("Unsupported IFC scalar property value")
    return kind, float(raw) if any(char in raw.upper() for char in ".E") else int(raw)


def validate_base_classification(base, index, *, source_sha256, source_size, manifest_sha256, index_sha256):
    if (base.get("schemaVersion") != "bim-lw-engineering-classification-evidence/1"
            or base.get("sourceIfcSchema") != "IFC2X3" or base.get("sourceSha256") != source_sha256
            or base.get("sourceSizeBytes") != source_size or base.get("baseArtifactManifestSha256") != manifest_sha256
            or base.get("componentIndexSha256") != index_sha256):
        raise ValueError("Admitted base classification source/hash binding mismatch")
    derive = base.get("deriveEvidence", {})
    if (derive.get("method") != "IFC_REL_DEFINES_BY_TYPE_V1" or derive.get("noNameInference") is not True
            or derive.get("originalIfcClassPreserved") is not True):
        raise ValueError("Base classification is not explicit source type evidence")
    by_id = {row["localId"]: row for row in index}
    if len(by_id) != len(index):
        raise ValueError("Duplicate component identities")
    seen = set()
    for row in base["instances"] + base["unresolved"]:
        local_id = row["localId"]
        expected = by_id.get(local_id)
        if (local_id in seen or not expected or row["sourceStableId"] != expected["sourceStableId"]
                or row["sourceIfcClass"] != expected["ifcClass"]):
            raise ValueError("Base classification geometry identity mismatch")
        seen.add(local_id)
    if seen != set(by_id):
        raise ValueError("Base classification geometry identity coverage mismatch")
    for row in base["instances"]:
        if any(type(row.get(key)) is not int or row[key] <= 0 for key in ("typeId", "relId")):
            raise ValueError("Base classification has invalid explicit relationship identity")
    counts = base["summary"]
    if (counts["geometryInstanceCount"], counts["resolvedInstanceCount"], counts["unresolvedInstanceCount"]) != (
            len(index), len(base["instances"]), len(base["unresolved"])):
        raise ValueError("Base classification count mismatch")


def enrich_source(source: Path, base: dict, index: list[dict]) -> tuple[dict, dict]:
    by_id = {item["localId"]: item for item in index}
    expected = {row["localId"]: row for row in base["instances"]}
    type_ids = {row["typeId"] for row in expected.values()}
    products, types, systems, type_relations, group_relations = {}, {}, {}, [], []
    for identity, kind, raw in entities(source):
        if identity not in by_id and kind not in LEGACY.TYPE_CLASSES and kind not in {
            "IFCSYSTEM", "IFCRELDEFINESBYTYPE", "IFCRELASSIGNSTOGROUP",
        }:
            continue
        fields = LEGACY.split_step(raw)
        if identity in by_id:
            component = by_id[identity]
            if kind != component["ifcClass"].upper() or guid(fields[0]) != component["sourceStableId"] or identity in products:
                raise ValueError("Source geometry GlobalId/class identity mismatch")
            products[identity] = True
        if kind in LEGACY.TYPE_CLASSES and identity in type_ids:
            if len(fields) != 10 or identity in types:
                raise ValueError("Unsupported or duplicate concrete IFC element type")
            types[identity] = {"typeId": identity, "typeGlobalId": guid(fields[0]), "typeName": step_string(fields[2]),
                               "ifcTypeClass": LEGACY.TYPE_CLASSES[kind], "typeDescription": step_string(fields[3]),
                               "applicableOccurrence": step_string(fields[4]), "typeTag": step_string(fields[7]),
                               "typeElementType": step_string(fields[8]), "propertySetIds": refs(fields[5]),
                               "predefinedType": fields[9][1:-1] if re.fullmatch(r"\.[A-Z0-9_]+\.", fields[9]) else None}
        elif kind == "IFCSYSTEM":
            if len(fields) != 5 or identity in systems:
                raise ValueError("Unsupported or duplicate source IfcSystem")
            systems[identity] = {"systemId": identity, "systemGlobalId": guid(fields[0]), "systemName": step_string(fields[2]),
                                 "ifcTypeClass": "IfcSystem"}
        elif kind == "IFCRELDEFINESBYTYPE":
            if len(fields) != 6 or not re.fullmatch(r"#\d+", fields[5]):
                raise ValueError("Invalid source type relationship")
            type_relations.append((identity, refs(fields[4]), int(fields[5][1:])))
        elif kind == "IFCRELASSIGNSTOGROUP":
            if len(fields) != 7 or not re.fullmatch(r"#\d+", fields[6]):
                raise ValueError("Invalid source group relationship")
            group_relations.append((identity, refs(fields[4]), int(fields[6][1:])))
    if set(products) != set(by_id) or set(types) != type_ids:
        raise ValueError("Source identity/type coverage is incomplete")
    if len({row["typeGlobalId"] for row in types.values()}) != len(types):
        raise ValueError("Duplicate type GlobalIds cannot be safely merged")
    if len({row["systemGlobalId"] for row in systems.values()}) != len(systems):
        raise ValueError("Duplicate system GlobalIds cannot be safely merged")
    confirmed = set()
    for rel_id, related, type_id in type_relations:
        for local_id in related:
            if local_id not in by_id:
                continue
            row, target = expected.get(local_id), types.get(type_id)
            if local_id in confirmed or not row or not target or (row["typeId"], row["relId"], row["resolvedIfcTypeClass"], row["predefinedType"]) != (
                type_id, rel_id, target["ifcTypeClass"], target["predefinedType"]):
                raise ValueError("Source explicit type relationship differs from admitted classification")
            confirmed.add(local_id)
    if confirmed != set(expected):
        raise ValueError("Source explicit type relationship coverage is incomplete")

    pset_ids = {identity for row in types.values() for identity in row["propertySetIds"]}
    if len(pset_ids) > MAX_TYPE_PROPERTY_SETS:
        raise ValueError("Type property-set extraction budget exceeded")
    psets = {}
    for identity, kind, raw in entities(source):
        if identity not in pset_ids:
            continue
        fields = LEGACY.split_step(raw)
        if kind != "IFCPROPERTYSET" or len(fields) != 5 or identity in psets:
            raise ValueError("Unsupported or duplicate type property-set declaration")
        psets[identity] = {"name": step_string(fields[2]), "propertyIds": refs(fields[4])}
    if set(psets) != pset_ids:
        raise ValueError("Missing directly referenced type property set")
    property_ids = {identity for row in psets.values() for identity in row["propertyIds"]}
    if len(property_ids) > MAX_TYPE_PROPERTIES:
        raise ValueError("Type property extraction budget exceeded")
    properties, observed_properties = {}, set()
    for identity, kind, raw in entities(source):
        if identity not in property_ids:
            continue
        fields = LEGACY.split_step(raw)
        if kind != "IFCPROPERTYSINGLEVALUE" or len(fields) != 4 or identity in observed_properties:
            raise ValueError("Unsupported or duplicate directly referenced type property")
        observed_properties.add(identity)
        name = step_string(fields[0])
        if name not in FAMILY_PROPERTIES | SPEC_PROPERTIES:
            continue
        value_type, value = typed_value(fields[2])
        unit = fields[3]
        if unit != "$" and not re.fullmatch(r"#\d+", unit):
            raise ValueError("Unsupported explicit type property unit")
        properties[identity] = {"propertyId": identity, "name": name, "value": value,
                                "valueType": value_type, "unitId": None if unit == "$" else int(unit[1:])}
    if observed_properties != property_ids:
        raise ValueError("Missing directly referenced type property")

    type_counts = collections.Counter(row["typeId"] for row in expected.values())
    for identity, row in types.items():
        family, specifications, family_evidence = set(), [], []
        for pset_id in row["propertySetIds"]:
            for prop_id in psets[pset_id]["propertyIds"]:
                prop = properties.get(prop_id)
                if not prop:
                    continue
                fact = {**prop, "propertySetId": pset_id, "propertySetName": psets[pset_id]["name"]}
                if prop["name"] in FAMILY_PROPERTIES and isinstance(prop["value"], str) and prop["value"]:
                    family.add(prop["value"])
                    family_evidence.append(fact)
                elif prop["name"] in SPEC_PROPERTIES:
                    specifications.append(fact)
        if len(family) > 1:
            raise ValueError("Ambiguous explicit family names on one IFC type")
        row.update(instanceCount=type_counts[identity], familyName=next(iter(family), None),
                   familyNameEvidence=family_evidence, specificationProperties=specifications)

    system_ids = {identity: set() for identity in by_id}
    members_by_system = {identity: set() for identity in systems}
    memberships, source_member_reference_count = [], 0
    for rel_id, related, system_id in group_relations:
        if system_id not in systems:
            continue
        source_member_reference_count += len(related)
        local_ids = sorted(set(related) & set(by_id))
        memberships.append({"systemId": system_id, "relationshipId": rel_id, "localIds": local_ids})
        members_by_system[system_id].update(local_ids)
        for local_id in local_ids:
            system_ids[local_id].add(system_id)
    for identity, row in systems.items():
        row["instanceCount"] = len(members_by_system[identity])
    result = json.loads(json.dumps(base))
    result["schemaVersion"] = "bim-lw-engineering-classification-evidence/2"
    result["types"] = [types[identity] for identity in sorted(types)]
    result["systems"] = [systems[identity] for identity in sorted(systems)]
    result["memberships"] = sorted(memberships, key=lambda row: (row["systemId"], row["relationshipId"]))
    for row in result["instances"]:
        target = types[row["typeId"]]
        row.update(typeGlobalId=target["typeGlobalId"], typeName=target["typeName"], systemIds=sorted(system_ids[row["localId"]]))
    for row in result["unresolved"]:
        row["systemIds"] = sorted(system_ids[row["localId"]])
    result["summary"].update(typeCount=len(types), systemCount=len(systems), systemMembershipRelationshipCount=len(memberships),
                             geometrySystemMembershipCount=sum(len(ids) for ids in system_ids.values()),
                             geometryInstancesWithSystem=sum(bool(ids) for ids in system_ids.values()),
                             geometryInstancesWithoutSystem=sum(not ids for ids in system_ids.values()),
                             geometryInstancesWithMultipleSystems=sum(len(ids) > 1 for ids in system_ids.values()),
                             typesWithFamilyName=sum(bool(row["familyName"]) for row in types.values()),
                             typesWithSpecificationProperties=sum(bool(row["specificationProperties"]) for row in types.values()))
    return result, {"typePropertySetCount": len(psets), "typePropertyCount": len(property_ids),
                    "selectedTypePropertyCount": len(properties), "sourceSystemCount": len(systems),
                    "sourceGroupRelationshipCount": len(group_relations), "sourceSystemMemberReferenceCount": source_member_reference_count,
                    "typeRelationshipCount": len(type_relations), "allGeometryGlobalIdsAndClassesMatched": True,
                    "typeNameSource": "IfcTypeObject.Name", "familyNameSource": "EXPLICIT_TYPE_PROPERTY_SET_ONLY",
                    "systemMembershipSource": "IfcRelAssignsToGroup.RelatingGroup", "noInstanceNameInference": True,
                    "unprovidedUnitsNotAssumed": True, "geometryConversionExecuted": False}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--artifacts", required=True, type=Path)
    parser.add_argument("--base-classification", required=True, type=Path)
    parser.add_argument("--expected-base-classification-sha256", required=True)
    parser.add_argument("--output-root", required=True, type=Path)
    options = parser.parse_args()
    for value in (options.expected_sha256, options.expected_base_classification_sha256):
        if not re.fullmatch(r"[0-9a-f]{64}", value):
            raise ValueError("Expected an explicit complete SHA256 admission")
    source = options.source.resolve(strict=True)
    artifacts = options.artifacts.resolve(strict=True)
    base_path = options.base_classification.resolve(strict=True)
    output_root = options.output_root.resolve()
    if output_root == artifacts or artifacts in output_root.parents:
        raise ValueError("New sidecar output must be outside frozen model artifacts")
    before = source.stat()
    source_hash = LEGACY.digest(source)
    if source_hash != options.expected_sha256 or LEGACY.digest(base_path) != options.expected_base_classification_sha256:
        raise ValueError("Source or admitted base classification checksum mismatch")
    base = json.loads(base_path.read_text())
    manifest_path, index_path = artifacts / "manifest.json", artifacts / "component-index.json"
    manifest = json.loads(manifest_path.read_text())
    index = json.loads(index_path.read_text())["components"]
    frozen_before = {name: LEGACY.digest(artifacts / name) for name in ("manifest.json", "component-index.json", "model.frag")}
    if manifest["source"]["checksum"] != source_hash or manifest["source"]["sizeBytes"] != before.st_size:
        raise ValueError("Frozen model belongs to another IFC source")
    for slot, filename in (("COMPONENT_INDEX", "component-index.json"), ("FRAGMENTS_MODEL", "model.frag")):
        descriptor = next(row for row in manifest["artifacts"] if row["slot"] == slot)
        if descriptor["path"] != filename or descriptor["checksum"] != frozen_before[filename] or descriptor["sizeBytes"] != (artifacts / filename).stat().st_size:
            raise ValueError("Frozen model artifact checksum/size mismatch")
    validate_base_classification(base, index, source_sha256=source_hash, source_size=before.st_size,
                                 manifest_sha256=frozen_before["manifest.json"], index_sha256=frozen_before["component-index.json"])
    result, derivation = enrich_source(source, base, index)
    result["deriveEvidence"].update(method="IFC_REL_DEFINES_BY_TYPE_AND_SYSTEM_METADATA_V2",
                                    baseClassificationSha256=options.expected_base_classification_sha256,
                                    generatorSha256=LEGACY.digest(Path(__file__)), parserSha256=LEGACY.digest(LEGACY_PATH),
                                    typeNameSource="IfcTypeObject.Name", familyNameSource="EXPLICIT_TYPE_PROPERTY_SET_ONLY",
                                    systemMembershipSource="IfcRelAssignsToGroup.RelatingGroup", unprovidedUnitsNotAssumed=True,
                                    noInstanceNameInference=True, geometryConversionExecuted=False)
    after = source.stat()
    if ((before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns) or LEGACY.digest(source) != source_hash
            or LEGACY.digest(base_path) != options.expected_base_classification_sha256
            or any(LEGACY.digest(artifacts / name) != checksum for name, checksum in frozen_before.items())):
        raise ValueError("Admitted source or frozen input changed during metadata derivation")
    now = dt.datetime.now(dt.timezone.utc)
    output_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    output = output_root / ("enriched-classification-" + now.strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex[:8])
    output.mkdir(mode=0o700)
    classification_path = output / "engineering-classification.json"
    classification_path.write_bytes(LEGACY.encoded(result))
    samples = {}
    for row in result["types"]:
        group = samples.setdefault(row["ifcTypeClass"], [])
        if len(group) < 3:
            group.append({key: row[key] for key in ("typeId", "typeGlobalId", "typeName", "familyName", "instanceCount", "specificationProperties")})
    summary_path = output / "metadata-summary.json"
    summary_path.write_bytes(LEGACY.encoded({"schemaVersion": "bim-lw-local-type-system-metadata-summary/1",
        "summary": result["summary"], "derivation": derivation, "typeClassCounts": dict(collections.Counter(row["ifcTypeClass"] for row in result["types"])),
        "typeNameSamples": samples, "systemNameSamples": result["systems"][:5],
        "boundary": "Source model taxonomy only; not a platform standard component library or formal backend records"}))
    receipt = {**derivation, "source": str(source), "baseArtifacts": str(artifacts), "baseClassification": str(base_path),
               "baseClassificationSha256": options.expected_base_classification_sha256, "sourceSha256": source_hash,
               "sourceUnchanged": True, "frozenInputsUnchanged": True, "frozenInputSha256": frozen_before,
               "generatedAtUtc": now.isoformat(), "generator": str(Path(__file__).resolve()),
               "generatorSha256": LEGACY.digest(Path(__file__)), "typePropertySetBudget": MAX_TYPE_PROPERTY_SETS,
               "typePropertyBudget": MAX_TYPE_PROPERTIES}
    receipt_path = output / "private-derivation-receipt.json"
    receipt_path.write_bytes(LEGACY.encoded(receipt))
    bundle_path = output / "bundle-manifest.json"
    public_files = [classification_path, summary_path]
    bundle_path.write_bytes(LEGACY.encoded({"schemaVersion": "bim-lw-local-source-sidecar-bundle/1",
        "publicationState": "LOCAL_SOURCE_EVIDENCE", "profile": "EXPLICIT_TYPE_SYSTEM_METADATA_V2",
        "sourceSha256": source_hash, "baseArtifactManifestSha256": frozen_before["manifest.json"],
        "componentIndexSha256": frozen_before["component-index.json"],
        "files": [{"path": p.name, "checksum": LEGACY.digest(p), "sizeBytes": p.stat().st_size} for p in public_files]}))
    (output / "SHA256SUMS").write_text("".join(LEGACY.digest(p) + "  " + p.name + "\n" for p in sorted(public_files + [receipt_path, bundle_path])), encoding="ascii")
    print(json.dumps({"output": str(output), "classificationSha256": LEGACY.digest(classification_path),
                      "classificationSizeBytes": classification_path.stat().st_size, "summary": result["summary"],
                      "derivation": derivation}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
