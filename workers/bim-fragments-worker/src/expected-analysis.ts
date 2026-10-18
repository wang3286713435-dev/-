import type {
  ComponentCoverage,
  ComponentIndexRecord,
} from "./fragments-inspector.js";

export interface ExpectedIfcComponent {
  sourceStableId: string;
  ifcClass: string;
}

export interface ExpectedIfcAnalysis {
  geometricComponentIds: string[];
  geometryFailureIds?: string[];
  components: ExpectedIfcComponent[];
}

export interface IndependentlyVerifiedCoverage extends ComponentCoverage {
  evidenceSource: "IFCOPENSHELL" | "IFCOPENSHELL_PLUS_FRAGMENTS";
  verificationMode:
    | "IFCOPENSHELL_V1"
    | "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1";
  ifcOpenShellGeometryComplete: boolean;
  recoveredGeometryComponents: number;
  recoveredGeometryComponentIds: string[];
  sourceGeometryComponents: number;
  excludedNonPickableComponents: number;
  exclusionPolicy: "IFC_VOID_FEATURES_V1";
  excludedComponents: {
    sourceStableId: string;
    ifcClass: string;
    reason: "VOID_SUBTRACTION_FEATURE";
  }[];
}

function uniqueIds(ids: readonly string[], label: string): Set<string> {
  const result = new Set<string>();
  for (const id of ids) {
    if (id.trim().length === 0) {
      throw new Error(`${label} contains an empty GlobalId`);
    }
    if (result.has(id)) {
      throw new Error(`${label} contains duplicate GlobalId ${id}`);
    }
    result.add(id);
  }
  return result;
}

function difference(left: ReadonlySet<string>, right: ReadonlySet<string>): string[] {
  return [...left].filter((id) => !right.has(id)).sort();
}

function normalizedIfcClass(value: string): string {
  return value.replace(/[^A-Za-z0-9]/g, "").toUpperCase();
}

export function verifyExpectedCoverage(
  actualComponents: readonly ComponentIndexRecord[],
  expected: ExpectedIfcAnalysis,
): IndependentlyVerifiedCoverage {
  const actualLocalIds = new Set<number>();
  for (const component of actualComponents) {
    if (
      !Number.isSafeInteger(component.localId)
      || component.localId < 0
      || actualLocalIds.has(component.localId)
    ) {
      throw new Error(
        `Fragments component index contains duplicate localId ${component.localId}`,
      );
    }
    actualLocalIds.add(component.localId);
  }
  const expectedGeometry = uniqueIds(
    expected.geometricComponentIds,
    "IfcOpenShell model metadata",
  );
  const geometryFailures = uniqueIds(
    expected.geometryFailureIds ?? [],
    "IfcOpenShell mesh-representation geometry failures",
  );
  const overlappingFailures = difference(geometryFailures, new Set(
    [...geometryFailures].filter((id) => !expectedGeometry.has(id)),
  ));
  if (overlappingFailures.length > 0) {
    throw new Error(
      "IfcOpenShell evidence lists one component as both successful and failed geometry",
    );
  }
  const expectedGeometryOrRecovered = new Set([
    ...expectedGeometry,
    ...geometryFailures,
  ]);
  const expectedIndex = uniqueIds(
    expected.components.map((component) => component.sourceStableId),
    "IfcOpenShell component index",
  );
  const analysisMissing = difference(expectedGeometryOrRecovered, expectedIndex);
  if (analysisMissing.length > 0) {
    throw new Error(
      `IfcOpenShell evidence is inconsistent: ${analysisMissing.length} geometry ids are absent from its component index`,
    );
  }
  const expectedById = new Map(
    expected.components.map((component) => [
      component.sourceStableId,
      component.ifcClass,
    ]),
  );
  const excludedComponents = [...expectedGeometryOrRecovered]
    .flatMap((sourceStableId) => {
      const ifcClass = expectedById.get(sourceStableId);
      return ifcClass
        && normalizedIfcClass(ifcClass) === "IFCOPENINGELEMENT"
        ? [{
          sourceStableId,
          ifcClass,
          reason: "VOID_SUBTRACTION_FEATURE" as const,
        }]
        : [];
    })
    .sort((left, right) =>
      left.sourceStableId.localeCompare(right.sourceStableId)
    );
  const excludedIds = new Set(
    excludedComponents.map((component) => component.sourceStableId),
  );
  const expectedPickable = new Set(
    [...expectedGeometryOrRecovered].filter((id) => !excludedIds.has(id)),
  );

  const actual = uniqueIds(
    actualComponents.map((component) => component.sourceStableId),
    "Fragments component index",
  );
  const missing = difference(expectedPickable, actual);
  const unexpected = difference(actual, expectedPickable);
  if (missing.length > 0 || unexpected.length > 0) {
    throw new Error(
      `Fragments coverage mismatch: missing=${missing.length}, unexpected=${unexpected.length}`,
    );
  }
  for (const component of actualComponents) {
    const expectedClass = expectedById.get(component.sourceStableId);
    if (
      expectedClass
      && normalizedIfcClass(expectedClass)
        !== normalizedIfcClass(component.ifcClass)
    ) {
      throw new Error(
        `IFC class mismatch for ${component.sourceStableId}: expected ${expectedClass}, received ${component.ifcClass}`,
      );
    }
  }

  const recoveredGeometryComponentIds = [...geometryFailures]
    .filter((id) => expectedPickable.has(id))
    .sort();
  const recoveryMode = recoveredGeometryComponentIds.length > 0;
  return {
    complete: true,
    sourceGeometryComponents: expectedGeometryOrRecovered.size,
    expectedGeometryComponents: expectedPickable.size,
    mappedGeometryComponents: actual.size,
    excludedNonPickableComponents: excludedComponents.length,
    exclusionPolicy: "IFC_VOID_FEATURES_V1",
    excludedComponents,
    evidenceSource: recoveryMode
      ? "IFCOPENSHELL_PLUS_FRAGMENTS"
      : "IFCOPENSHELL",
    verificationMode: recoveryMode
      ? "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1"
      : "IFCOPENSHELL_V1",
    ifcOpenShellGeometryComplete: geometryFailures.size === 0,
    recoveredGeometryComponents: recoveredGeometryComponentIds.length,
    recoveredGeometryComponentIds,
  };
}
