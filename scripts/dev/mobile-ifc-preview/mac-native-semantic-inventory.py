#!/usr/bin/env python3
"""Read IFC product/representation semantics. Never tessellate or call create_shape."""
from __future__ import annotations
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import ifcopenshell
from ifcopenshell.util.unit import calculate_unit_scale

GUID = re.compile(r"[0-3][0-9A-Za-z_$]{21}")
MESH_TOKENS = ("brep", "csg", "clipping", "mesh", "solid", "surface", "swept", "tessellation")


def representation_record(rep, seen=None):
    seen = set() if seen is None else seen
    if rep.id() in seen:
        raise ValueError("Cyclic mapped representation")
    if len(seen) > 256:
        raise ValueError("Mapped representation exceeds depth budget")
    seen = seen | {rep.id()}
    identifier = str(getattr(rep, "RepresentationIdentifier", "") or "")
    rep_type = str(getattr(rep, "RepresentationType", "") or "")
    mapped = []
    items = []
    for item in getattr(rep, "Items", ()):
        items.append({"expressId": item.id(), "ifcClass": item.is_a()})
        if item.is_a("IfcMappedItem"):
            target = getattr(getattr(item, "MappingSource", None), "MappedRepresentation", None)
            if target:
                mapped.append(representation_record(target, seen))
    candidate = identifier.lower() == "body" or any(x in rep_type.lower() for x in MESH_TOKENS) or any(x["semanticMeshCandidate"] for x in mapped)
    return {"expressId": rep.id(), "ifcClass": rep.is_a(), "identifier": identifier,
            "representationType": rep_type, "items": items, "mappedRepresentations": mapped,
            "semanticMeshCandidate": candidate}


def inspect_source(path):
    before = path.stat()
    checksum = hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
    model = ifcopenshell.open(str(path))
    projects = model.by_type("IfcProject")
    if len(projects) != 1:
        raise ValueError("Exactly one IFC project required")
    scale = calculate_unit_scale(model)
    if not math.isfinite(scale) or scale <= 0:
        raise ValueError("Invalid source length unit")
    products, seen = [], set()
    for product in sorted(model.by_type("IfcProduct"), key=lambda x: x.id()):
        guid = getattr(product, "GlobalId", None)
        if not isinstance(guid, str) or not GUID.fullmatch(guid) or guid in seen:
            raise ValueError("Invalid/duplicate source product GlobalId")
        seen.add(guid)
        representation = getattr(product, "Representation", None)
        reps = [representation_record(x) for x in getattr(representation, "Representations", ())]
        mesh = any(x["semanticMeshCandidate"] for x in reps)
        opening = product.is_a("IfcOpeningElement")
        products.append({"expressId": product.id(), "globalId": guid, "ifcClass": product.is_a(),
                         "name": getattr(product, "Name", None), "hasRepresentation": bool(representation),
                         "semanticMeshCandidate": mesh, "pickableCandidate": mesh and not opening,
                         "exclusionReason": "NON_PICKABLE_OPENING" if opening else None,
                         "representations": reps})
        if len(products) > 1_000_000:
            raise ValueError("Product inventory exceeds budget")
    after = path.stat()
    after_hash = hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
    if (before.st_size, before.st_mtime_ns, checksum) != (after.st_size, after.st_mtime_ns, after_hash):
        raise ValueError("IFC source changed during semantic read")
    return {"schemaVersion": "bim-lw-local-semantic-inventory/1", "profile": "MAC_NATIVE_PREVIEW",
            "source": {"checksum": checksum, "sizeBytes": before.st_size, "checksumAfter": after_hash},
            "ifcSchema": model.schema, "sourceLengthMetersPerUnit": scale,
            "projectGlobalId": projects[0].GlobalId, "products": products,
            "provenance": {"engine": "IFCOPENSHELL", "version": ifcopenshell.version,
                           "helperSha256": hashlib.file_digest(Path(__file__).open("rb"), "sha256").hexdigest(),
                           "geometryCreateShapeCalled": False, "validationProfile": "SEMANTIC_REPRESENTATION_COVERAGE",
                           "independentGeometryValidation": "NOT_COMPLETED",
                           "candidateRule": "BODY_OR_MESH_TYPE_OR_MAPPED_REPRESENTATION_V1",
                           "candidateRuleNote": "Semantic candidate only; representation does not prove renderable geometry"}}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    options = parser.parse_args()
    with options.output.open("x", encoding="utf8") as stream:
        json.dump(inspect_source(options.input), stream, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False)
        stream.write("\n")
