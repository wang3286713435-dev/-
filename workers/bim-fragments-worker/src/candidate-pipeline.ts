import { createHash } from "node:crypto";

import type { IfcOpenShellAnalysisProvenance } from "./evidence-loader.js";
import { verifyExpectedCoverage, type ExpectedIfcAnalysis } from "./expected-analysis.js";
import { convertIfcToFragments } from "./fragments-converter.js";
import {
  inspectFragments,
  validateSpatialTree,
  type JsonValue,
  type SpatialTreeNode,
} from "./fragments-inspector.js";
import { assertSafeArtifactPath } from "./path-safety.js";
import { renderFragmentsSurfacePreview } from "./surface-preview.js";

export const CANDIDATE_BUDGETS = Object.freeze({
  maxSourceBytes: 1024 * 1024 * 1024,
  maxFragmentsBytes: 768 * 1024 * 1024,
  maxJsonArtifactBytes: 128 * 1024 * 1024,
  maxImageArtifactBytes: 32 * 1024 * 1024,
  maxTotalArtifactBytes: 1024 * 1024 * 1024,
});

export type ArtifactSlot =
  | "FRAGMENTS_MODEL"
  | "PROPERTIES"
  | "RELATIONS"
  | "COMPONENT_INDEX"
  | "MODEL_METADATA"
  | "QUALITY_REPORT"
  | "THUMBNAIL_IMAGE"
  | "PREVIEW_IMAGE";

export interface ArtifactManifestEntry {
  slot: ArtifactSlot;
  path: string;
  mimeType: string;
  checksum: string;
  sizeBytes: number;
}

export interface CandidateArtifactManifest {
  manifestSchemaVersion: "bim-lw-artifact-set/1";
  profile: "BIM_VIEW";
  publicationState: "CANDIDATE_UNBOUND";
  readyForThumbnail: true;
  readyForQuick3d: true;
  readyForBimView: false;
  binding: {
    state: "UNBOUND_CANDIDATE";
    revisionId: null;
    artifactSetId: null;
  };
  checksumAlgorithm: "SHA-256";
  componentCoverage: ReturnType<typeof verifyExpectedCoverage>;
  verification: {
    mode:
      | "IFCOPENSHELL_V1"
      | "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1";
    ifcOpenShellGeometryComplete: boolean;
    fragmentsGeometryComplete: boolean;
    recoveredGeometryComponents: number;
    recoveredGeometryComponentIds: string[];
  };
  config: {
    hash: string;
    parameters: Record<string, JsonValue>;
  };
  converter: {
    name: "THAT_OPEN_FRAGMENTS";
    version: "3.4.7";
    webIfcVersion: "0.0.77";
    workerBuildId: string;
  };
  source: {
    format: "IFC";
    ifcSchema: string;
    checksum: string;
    sizeBytes: number;
  };
  artifacts: ArtifactManifestEntry[];
}

export interface CandidateArtifactSet {
  manifest: CandidateArtifactManifest;
  files: ReadonlyMap<string, Uint8Array>;
}

export interface CandidatePipelineInput {
  source: Uint8Array;
  modelId: string;
  workerBuildId: string;
  ifcImageDigest: string;
  expectedAnalysis: ExpectedIfcAnalysis;
  expectedSource: {
    checksum: string;
    sizeBytes: number;
  };
  analysisProvenance: IfcOpenShellAnalysisProvenance;
  propertiesEncoding?: "COMPACT_SORTED_V1";
}

interface ArtifactDefinition {
  slot: ArtifactSlot;
  path: string;
  mimeType: string;
  content: Uint8Array;
}

function checksum(content: Uint8Array): string {
  return createHash("sha256").update(content).digest("hex");
}

function fixedAnalysisProvenance(
  value: IfcOpenShellAnalysisProvenance,
  imageDigest: string,
): {
  manifestSchemaVersion: "bim-lw-ifc-analysis/1";
  profile: "IFC_OPEN_SHELL_ANALYSIS_V1";
  converter: {
    name: "IFCOPENSHELL";
    version: string;
    workerBuildId: string;
    imageDigest: string;
  };
  evidenceBundleChecksum: string;
} {
  if (
    value.converter.name !== "IFCOPENSHELL"
    || value.converter.version.trim().length === 0
    || value.converter.version !== value.converter.version.trim()
    || !/^git-[0-9a-f]{40}$/.test(value.converter.workerBuildId)
    || !/^sha256:[0-9a-f]{64}$/.test(imageDigest)
    || !/^[0-9a-f]{64}$/.test(value.evidenceBundleChecksum)
  ) {
    throw new Error("IfcOpenShell analysis provenance is invalid");
  }
  return {
    manifestSchemaVersion: "bim-lw-ifc-analysis/1",
    profile: "IFC_OPEN_SHELL_ANALYSIS_V1",
    converter: {
      name: "IFCOPENSHELL",
      version: value.converter.version,
      workerBuildId: value.converter.workerBuildId,
      imageDigest,
    },
    evidenceBundleChecksum: value.evidenceBundleChecksum,
  };
}

function normalizeJson(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(normalizeJson);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value)
        .sort(([left], [right]) => left.localeCompare(right))
        .map(([key, entry]) => [key, normalizeJson(entry)]),
    );
  }
  return value;
}

export function jsonBytes(value: unknown): Uint8Array {
  return new TextEncoder().encode(
    `${JSON.stringify(normalizeJson(value), null, 2)}\n`,
  );
}

function propertiesBytes(
  value: unknown,
  encoding: CandidatePipelineInput["propertiesEncoding"],
): Uint8Array {
  if (encoding === undefined) return jsonBytes(value);
  return new TextEncoder().encode(
    `${JSON.stringify(normalizeJson(value))}\n`,
  );
}

function assertArtifactBudget(definition: ArtifactDefinition): void {
  const limit = definition.mimeType === "application/json"
    ? CANDIDATE_BUDGETS.maxJsonArtifactBytes
    : definition.mimeType === "image/png"
      ? CANDIDATE_BUDGETS.maxImageArtifactBytes
      : CANDIDATE_BUDGETS.maxFragmentsBytes;
  if (definition.content.byteLength > limit) {
    throw new Error(
      `${definition.slot} exceeds its candidate artifact budget`,
    );
  }
}

function spatialAssignment(
  spatialTree: readonly SpatialTreeNode[],
  pickableLocalIds: readonly number[],
): {
  spatiallyAssignedPickableComponents: number;
  unassignedPickableComponents: number;
  assignmentComplete: boolean;
} {
  const pickable = new Set(pickableLocalIds);
  const assigned = new Set<number>();
  const pending = [...spatialTree];
  while (pending.length > 0) {
    const node = pending.pop();
    if (!node) break;
    if (pickable.has(node.localId)) assigned.add(node.localId);
    pending.push(...node.children);
  }
  const unassigned = pickable.size - assigned.size;
  return {
    spatiallyAssignedPickableComponents: assigned.size,
    unassignedPickableComponents: unassigned,
    assignmentComplete: unassigned === 0,
  };
}

export async function buildCandidateArtifactSet(
  input: CandidatePipelineInput,
): Promise<CandidateArtifactSet> {
  if (
    input.propertiesEncoding !== undefined
    && input.propertiesEncoding !== "COMPACT_SORTED_V1"
  ) {
    throw new Error("properties encoding is invalid");
  }
  if (
    input.source.byteLength === 0
    || input.source.byteLength > CANDIDATE_BUDGETS.maxSourceBytes
  ) {
    throw new Error("IFC source exceeds the candidate input budget");
  }
  if (
    input.modelId.trim().length === 0
    || input.modelId.length > 160
    || /[\u0000-\u001f\u007f]/.test(input.modelId)
  ) {
    throw new Error("modelId is invalid");
  }
  if (!/^sha256:[0-9a-f]{64}$/.test(input.workerBuildId)) {
    throw new Error("workerBuildId must be an immutable SHA-256 fingerprint");
  }
  const analysisProvenance = fixedAnalysisProvenance(
    input.analysisProvenance,
    input.ifcImageDigest,
  );
  const sourceChecksum = checksum(input.source);
  if (
    input.expectedSource.sizeBytes !== input.source.byteLength
    || input.expectedSource.checksum.toLowerCase() !== sourceChecksum
  ) {
    throw new Error(
      "IfcOpenShell source evidence does not match the IFC snapshot",
    );
  }

  const fragments = await convertIfcToFragments(input.source, {
    modelId: input.modelId,
  });
  if (fragments.byteLength > CANDIDATE_BUDGETS.maxFragmentsBytes) {
    throw new Error("FRAGMENTS_MODEL exceeds its candidate artifact budget");
  }
  const inspection = inspectFragments(input.modelId, fragments);
  const componentCoverage = verifyExpectedCoverage(
    inspection.componentIndex.components,
    input.expectedAnalysis,
  );
  const spatialTreeValidation = validateSpatialTree(
    inspection.relations.spatialTree,
  );
  const assignment = spatialAssignment(
    inspection.relations.spatialTree,
    inspection.componentIndex.components.map((component) => component.localId),
  );
  const thumbnail = renderFragmentsSurfacePreview(
    input.modelId,
    fragments,
    { width: 512, height: 512 },
  );
  const preview = renderFragmentsSurfacePreview(
    input.modelId,
    fragments,
    { width: 1600, height: 900 },
  );
  const qualityReport = {
    schemaVersion: "bim-lw-quality-report/1",
    status: "PASS",
    warnings: [
      ...(componentCoverage.recoveredGeometryComponents > 0
        ? ["IFCOPENSHELL_GEOMETRY_RECOVERED_BY_FRAGMENTS"]
        : []),
      ...(!assignment.assignmentComplete
        ? ["UNASSIGNED_SPATIAL_COMPONENTS"]
        : []),
    ],
    analysisProvenance,
    verificationMode: componentCoverage.verificationMode,
    ifcOpenShellGeometryComplete:
      componentCoverage.ifcOpenShellGeometryComplete,
    fragmentsGeometryComplete: inspection.modelMetadata.triangleCount > 0,
    recoveredGeometryComponents:
      componentCoverage.recoveredGeometryComponents,
    recoveredGeometryComponentIds:
      componentCoverage.recoveredGeometryComponentIds,
    mappingComplete: componentCoverage.complete,
    propertiesComplete:
      inspection.properties.records.length
        === componentCoverage.expectedGeometryComponents,
    relationsComplete: spatialTreeValidation.complete,
    geometry: {
      nonEmpty: inspection.modelMetadata.triangleCount > 0,
      triangleCount: inspection.modelMetadata.triangleCount,
    },
    componentCoverage,
    properties: {
      recordCount: inspection.properties.records.length,
      complete:
        inspection.properties.records.length
          === componentCoverage.expectedGeometryComponents,
    },
    relations: {
      complete: spatialTreeValidation.complete,
      spatialRootCount: inspection.relations.spatialTree.length,
      spatialNodeCount: spatialTreeValidation.nodeCount,
      maxDepth: spatialTreeValidation.maxDepth,
      ...assignment,
      relationCount: inspection.relations.relations.length,
      queryable: true,
    },
    images: {
      thumbnail: {
        width: thumbnail.width,
        height: thumbnail.height,
        renderedTriangleCount: thumbnail.renderedTriangleCount,
        visiblePixelCount: thumbnail.visiblePixelCount,
      },
      preview: {
        width: preview.width,
        height: preview.height,
        renderedTriangleCount: preview.renderedTriangleCount,
        visiblePixelCount: preview.visiblePixelCount,
        actualFragmentsSurfaceRender: true,
      },
    },
  };
  if (!qualityReport.properties.complete) {
    throw new Error("properties coverage is incomplete");
  }

  const definitions: ArtifactDefinition[] = [
    {
      slot: "FRAGMENTS_MODEL",
      path: "model.frag",
      mimeType: "application/vnd.zhuoyu.bim.fragments",
      content: fragments,
    },
    {
      slot: "PROPERTIES",
      path: "properties.json",
      mimeType: "application/json",
      content: propertiesBytes(inspection.properties, input.propertiesEncoding),
    },
    {
      slot: "RELATIONS",
      path: "relations.json",
      mimeType: "application/json",
      content: jsonBytes(inspection.relations),
    },
    {
      slot: "COMPONENT_INDEX",
      path: "component-index.json",
      mimeType: "application/json",
      content: jsonBytes(inspection.componentIndex),
    },
    {
      slot: "MODEL_METADATA",
      path: "model-metadata.json",
      mimeType: "application/json",
      content: jsonBytes(inspection.modelMetadata),
    },
    {
      slot: "QUALITY_REPORT",
      path: "quality-report.json",
      mimeType: "application/json",
      content: jsonBytes(qualityReport),
    },
    {
      slot: "THUMBNAIL_IMAGE",
      path: "thumbnail.png",
      mimeType: "image/png",
      content: thumbnail.png,
    },
    {
      slot: "PREVIEW_IMAGE",
      path: "preview.png",
      mimeType: "image/png",
      content: preview.png,
    },
  ];

  const files = new Map<string, Uint8Array>();
  let totalBytes = 0;
  const artifacts = definitions.map((definition) => {
    assertSafeArtifactPath(definition.path);
    assertArtifactBudget(definition);
    if (files.has(definition.path)) {
      throw new Error(`duplicate artifact path: ${definition.path}`);
    }
    files.set(definition.path, definition.content);
    totalBytes += definition.content.byteLength;
    return {
      slot: definition.slot,
      path: definition.path,
      mimeType: definition.mimeType,
      checksum: checksum(definition.content),
      sizeBytes: definition.content.byteLength,
    };
  });
  if (totalBytes > CANDIDATE_BUDGETS.maxTotalArtifactBytes) {
    throw new Error("candidate artifact set exceeds its total byte budget");
  }

  const configParameters = {
    ifcAnalysis: {
      manifestSchemaVersion: analysisProvenance.manifestSchemaVersion,
      profile: analysisProvenance.profile,
      converter: analysisProvenance.converter,
    },
    fragments: {
      packageVersion: "3.4.7",
      webIfcVersion: "0.0.77",
      compressed: true,
      coordinateToOrigin: true,
      includeUniqueAttributes: true,
      includeRelationNames: true,
    },
    thumbnail: { width: 512, height: 512, renderer: "SOFTWARE_SURFACE_V1" },
    preview: { width: 1600, height: 900, renderer: "SOFTWARE_SURFACE_V1" },
    ...(input.propertiesEncoding === "COMPACT_SORTED_V1"
      ? { propertiesEncoding: input.propertiesEncoding }
      : {}),
  } satisfies Record<string, JsonValue>;
  const configHash = checksum(jsonBytes(configParameters));
  return {
    manifest: {
      manifestSchemaVersion: "bim-lw-artifact-set/1",
      profile: "BIM_VIEW",
      publicationState: "CANDIDATE_UNBOUND",
      readyForThumbnail: true,
      readyForQuick3d: true,
      readyForBimView: false,
      binding: {
        state: "UNBOUND_CANDIDATE",
        revisionId: null,
        artifactSetId: null,
      },
      checksumAlgorithm: "SHA-256",
      componentCoverage,
      verification: {
        mode: componentCoverage.verificationMode,
        ifcOpenShellGeometryComplete:
          componentCoverage.ifcOpenShellGeometryComplete,
        fragmentsGeometryComplete:
          inspection.modelMetadata.triangleCount > 0,
        recoveredGeometryComponents:
          componentCoverage.recoveredGeometryComponents,
        recoveredGeometryComponentIds:
          componentCoverage.recoveredGeometryComponentIds,
      },
      config: {
        hash: configHash,
        parameters: configParameters,
      },
      converter: {
        name: "THAT_OPEN_FRAGMENTS",
        version: "3.4.7",
        webIfcVersion: "0.0.77",
        workerBuildId: input.workerBuildId,
      },
      source: {
        format: "IFC",
        ifcSchema: inspection.modelMetadata.ifcSchema,
        checksum: sourceChecksum,
        sizeBytes: input.source.byteLength,
      },
      artifacts,
    },
    files,
  };
}
