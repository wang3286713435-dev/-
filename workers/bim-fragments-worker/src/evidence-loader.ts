import { createHash } from "node:crypto";
import { lstat, realpath } from "node:fs/promises";
import { join } from "node:path";

import type { ExpectedIfcAnalysis } from "./expected-analysis.js";
import {
  readRegularFileNoFollow,
  SafeFileIntegrityError,
} from "./safe-file-reader.js";

const MAX_EVIDENCE_JSON_BYTES = 64 * 1024 * 1024;
const ANALYSIS_ARTIFACT_PATH_BY_SLOT = new Map([
  ["MODEL_METADATA", "model-metadata.json"],
  ["COMPONENT_INDEX", "component-index.json"],
  ["QUALITY_REPORT", "quality-report.json"],
]);

export interface IfcOpenShellEvidence {
  expectedSource: {
    checksum: string;
    sizeBytes: number;
  };
  expectedAnalysis: ExpectedIfcAnalysis;
  analysisProvenance: IfcOpenShellAnalysisProvenance;
}

export interface IfcOpenShellAnalysisProvenance {
  converter: {
    name: "IFCOPENSHELL";
    version: string;
    workerBuildId: string;
  };
  evidenceBundleChecksum: string;
}

interface AnalysisArtifactDescriptor {
  slot: string;
  path: string;
  checksum: string;
  sizeBytes: number;
}

export class IfcOpenShellEvidenceIntegrityError extends Error {
  readonly errorCode = "CANDIDATE_INTEGRITY_REJECTED" as const;

  constructor(message: string) {
    super(message);
    this.name = "IfcOpenShellEvidenceIntegrityError";
  }
}

async function resolveEvidenceDirectory(directory: string): Promise<string> {
  const before = await lstat(directory);
  if (before.isSymbolicLink()) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell evidence directory refused symbolic link",
    );
  }
  if (!before.isDirectory()) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell evidence directory",
    );
  }
  const canonicalDirectory = await realpath(directory);
  const after = await lstat(directory);
  if (
    after.isSymbolicLink()
    || before.dev !== after.dev
    || before.ino !== after.ino
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell evidence directory path identity changed",
    );
  }
  return canonicalDirectory;
}

async function readEvidenceBytes(
  directory: string,
  fileName: string,
): Promise<Uint8Array> {
  const path = join(directory, fileName);
  try {
    return await readRegularFileNoFollow(path, {
      label: `IfcOpenShell evidence ${fileName}`,
      maxBytes: MAX_EVIDENCE_JSON_BYTES,
    });
  } catch (error) {
    if (error instanceof SafeFileIntegrityError) {
      throw new IfcOpenShellEvidenceIntegrityError(error.message);
    }
    throw error;
  }
}

function parseEvidenceJson(content: Uint8Array): unknown {
  try {
    return JSON.parse(new TextDecoder().decode(content)) as unknown;
  } catch {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell evidence JSON",
    );
  }
}

function encodedLength(value: number): Uint8Array {
  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setBigUint64(0, BigInt(value), false);
  return bytes;
}

function fingerprintEvidenceBundle(
  files: readonly { path: string; content: Uint8Array }[],
): string {
  const hash = createHash("sha256");
  hash.update("zhuoyu-ifc-analysis-evidence-bundle-v1\0");
  for (const file of files) {
    const pathBytes = new TextEncoder().encode(file.path);
    hash.update(encodedLength(pathBytes.byteLength));
    hash.update(pathBytes);
    hash.update(encodedLength(file.content.byteLength));
    hash.update(file.content);
  }
  return hash.digest("hex");
}

function object(value: unknown, label: string): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `invalid IfcOpenShell ${label}`,
    );
  }
  return value as Record<string, unknown>;
}

function stringArray(value: unknown, label: string): string[] {
  if (
    !Array.isArray(value)
    || value.length === 0
    || value.some((item) => typeof item !== "string" || item.length === 0)
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `invalid IfcOpenShell ${label}`,
    );
  }
  return value as string[];
}

function possiblyEmptyStringArray(value: unknown, label: string): string[] {
  if (
    !Array.isArray(value)
    || value.some((item) => typeof item !== "string" || item.length === 0)
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `invalid IfcOpenShell ${label}`,
    );
  }
  const values = value as string[];
  if (new Set(values).size !== values.length) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `invalid IfcOpenShell ${label}`,
    );
  }
  return values;
}

function assertFixedAnalysisManifest(
  manifest: Record<string, unknown>,
): IfcOpenShellAnalysisProvenance["converter"] {
  if (
    manifest.manifestSchemaVersion !== "bim-lw-ifc-analysis/1"
    || manifest.profile !== "IFC_OPEN_SHELL_ANALYSIS_V1"
    || manifest.stage !== "IFC_ANALYSIS"
    || manifest.publicationState !== "CANDIDATE_UNBOUND"
    || manifest.readyForBimView !== false
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell manifest violates the fixed analysis-only contract",
    );
  }
  const converter = object(manifest.converter, "manifest converter");
  if (
    converter.name !== "IFCOPENSHELL"
    || typeof converter.version !== "string"
    || converter.version.trim().length === 0
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell converter identity",
    );
  }
  if (
    typeof converter.workerBuildId !== "string"
    || !/^git-[0-9a-f]{40}$/.test(converter.workerBuildId)
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell converter workerBuildId",
    );
  }
  return {
    name: "IFCOPENSHELL",
    version: converter.version,
    workerBuildId: converter.workerBuildId,
  };
}

function assertExactAnalysisArtifactSlots(
  manifest: Record<string, unknown>,
): Map<string, AnalysisArtifactDescriptor> {
  if (!Array.isArray(manifest.artifacts) || manifest.artifacts.length !== 3) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell manifest lacks exact analysis artifact slots",
    );
  }
  const slots = new Set<string>();
  const descriptors = new Map<string, AnalysisArtifactDescriptor>();
  for (const value of manifest.artifacts) {
    const artifact = object(value, "manifest artifact");
    const expectedPath = typeof artifact.slot === "string"
      ? ANALYSIS_ARTIFACT_PATH_BY_SLOT.get(artifact.slot)
      : undefined;
    if (
      typeof artifact.slot !== "string"
      || expectedPath === undefined
      || slots.has(artifact.slot)
    ) {
      throw new IfcOpenShellEvidenceIntegrityError(
        "IfcOpenShell manifest lacks exact analysis artifact slots",
      );
    }
    if (artifact.path !== expectedPath) {
      throw new IfcOpenShellEvidenceIntegrityError(
        "IfcOpenShell manifest violates a fixed analysis artifact path",
      );
    }
    if (artifact.mimeType !== "application/json") {
      throw new IfcOpenShellEvidenceIntegrityError(
        "IfcOpenShell analysis artifacts must use application/json",
      );
    }
    if (
      !Number.isSafeInteger(artifact.sizeBytes)
      || (artifact.sizeBytes as number) <= 0
      || (artifact.sizeBytes as number) > MAX_EVIDENCE_JSON_BYTES
    ) {
      throw new IfcOpenShellEvidenceIntegrityError(
        "IfcOpenShell analysis artifact has an unsafe declared size",
      );
    }
    if (
      typeof artifact.checksum !== "string"
      || !/^[0-9a-f]{64}$/.test(artifact.checksum)
    ) {
      throw new IfcOpenShellEvidenceIntegrityError(
        "IfcOpenShell analysis artifact has an invalid SHA-256 checksum",
      );
    }
    slots.add(artifact.slot);
    descriptors.set(artifact.slot, {
      slot: artifact.slot,
      path: expectedPath,
      checksum: artifact.checksum,
      sizeBytes: artifact.sizeBytes as number,
    });
  }
  return descriptors;
}

function requiredArtifact(
  artifacts: ReadonlyMap<string, AnalysisArtifactDescriptor>,
  slot: string,
): AnalysisArtifactDescriptor {
  const artifact = artifacts.get(slot);
  if (!artifact) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell manifest lacks exact analysis artifact slots",
    );
  }
  return artifact;
}

async function readVerifiedArtifactBytes(
  directory: string,
  artifact: AnalysisArtifactDescriptor,
): Promise<Uint8Array> {
  const content = await readEvidenceBytes(directory, artifact.path);
  if (content.byteLength !== artifact.sizeBytes) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `IfcOpenShell analysis artifact ${artifact.slot} actual size does not match manifest`,
    );
  }
  const checksum = createHash("sha256").update(content).digest("hex");
  if (checksum !== artifact.checksum) {
    throw new IfcOpenShellEvidenceIntegrityError(
      `IfcOpenShell analysis artifact ${artifact.slot} checksum does not match manifest`,
    );
  }
  return content;
}

export async function loadIfcOpenShellEvidence(
  directory: string,
): Promise<IfcOpenShellEvidence> {
  const evidenceDirectory = await resolveEvidenceDirectory(directory);
  const manifestBytes = await readEvidenceBytes(
    evidenceDirectory,
    "manifest.json",
  );
  const manifestValue = parseEvidenceJson(manifestBytes);
  const manifest = object(manifestValue, "manifest");
  const converter = assertFixedAnalysisManifest(manifest);
  const artifacts = assertExactAnalysisArtifactSlots(manifest);
  const source = object(manifest.source, "manifest source");
  const checksum = source.checksum;
  const sizeBytes = source.sizeBytes;
  if (
    source.format !== "IFC"
    || typeof source.ifcSchema !== "string"
    || !/^IFC[A-Z0-9_]{1,63}$/.test(source.ifcSchema)
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell manifest source format or schema",
    );
  }
  if (
    typeof checksum !== "string"
    || !/^[0-9a-f]{64}$/i.test(checksum)
    || !Number.isSafeInteger(sizeBytes)
    || (sizeBytes as number) <= 0
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell manifest source",
    );
  }
  const [metadataBytes, componentIndexBytes, qualityReportBytes] =
    await Promise.all([
      readVerifiedArtifactBytes(
        evidenceDirectory,
        requiredArtifact(artifacts, "MODEL_METADATA"),
      ),
      readVerifiedArtifactBytes(
        evidenceDirectory,
        requiredArtifact(artifacts, "COMPONENT_INDEX"),
      ),
      readVerifiedArtifactBytes(
        evidenceDirectory,
        requiredArtifact(artifacts, "QUALITY_REPORT"),
      ),
    ]);
  const metadataValue = parseEvidenceJson(metadataBytes);
  const componentIndexValue = parseEvidenceJson(componentIndexBytes);
  const qualityReportValue = parseEvidenceJson(qualityReportBytes);
  const metadata = object(metadataValue, "model metadata");
  const geometricComponentIds = stringArray(
    metadata.geometricComponentIds,
    "geometric component ids",
  );
  const qualityReport = object(qualityReportValue, "quality report");
  const geometryFailureIds = possiblyEmptyStringArray(
    qualityReport.geometryFailureIds,
    "quality geometry failure ids",
  );
  const meshRepresentationGeometryFailureIds = possiblyEmptyStringArray(
    qualityReport.meshRepresentationGeometryFailureIds,
    "mesh-representation geometry failure ids",
  );
  if (
    qualityReport.geometryFailureClassification
      !== "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1"
    || geometryFailureIds.length
      !== meshRepresentationGeometryFailureIds.length
    || geometryFailureIds.some(
      (id, index) => id !== meshRepresentationGeometryFailureIds[index],
    )
  ) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "IfcOpenShell geometry failures lack mesh-representation confirmation",
    );
  }
  const componentIndex = object(componentIndexValue, "component index");
  if (!Array.isArray(componentIndex.components)) {
    throw new IfcOpenShellEvidenceIntegrityError(
      "invalid IfcOpenShell components",
    );
  }
  const components = componentIndex.components.map((entry) => {
    const component = object(entry, "component");
    if (
      typeof component.sourceStableId !== "string"
      || component.sourceStableId.length === 0
      || typeof component.ifcClass !== "string"
      || component.ifcClass.length === 0
    ) {
      throw new IfcOpenShellEvidenceIntegrityError(
        "invalid IfcOpenShell component",
      );
    }
    return {
      sourceStableId: component.sourceStableId,
      ifcClass: component.ifcClass,
    };
  });

  return {
    expectedSource: {
      checksum: checksum.toLowerCase(),
      sizeBytes: sizeBytes as number,
    },
    expectedAnalysis: {
      geometricComponentIds,
      geometryFailureIds,
      components,
    },
    analysisProvenance: {
      converter,
      evidenceBundleChecksum: fingerprintEvidenceBundle([
        { path: "manifest.json", content: manifestBytes },
        { path: "model-metadata.json", content: metadataBytes },
        { path: "component-index.json", content: componentIndexBytes },
        { path: "quality-report.json", content: qualityReportBytes },
      ]),
    },
  };
}
