#!/usr/bin/env node
// Local preview packaging only; the pinned standard candidate pipeline is unchanged.
import { createHash, randomUUID } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, renameSync, statSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { convertIfcToFragments } from "/app/dist/src/fragments-converter.js";
import { inspectFragments, validateSpatialTree } from "/app/dist/src/fragments-inspector.js";
import { verifyExpectedCoverage } from "/app/dist/src/expected-analysis.js";
import { loadIfcOpenShellEvidence } from "/app/dist/src/evidence-loader.js";
import { renderFragmentsSurfacePreview } from "/app/dist/src/surface-preview.js";
import { jsonBytes } from "/app/dist/src/candidate-pipeline.js";

const PROFILE = "MAC_PREVIEW_SHARDED";
const PROPERTY_BUDGET = 128 * 1024 * 1024;
const args = new Map();
for (let i = 2; i < process.argv.length; i += 2) {
  if (args.has(process.argv[i]) || !process.argv[i + 1]) throw new Error("Invalid duplicate/missing argument");
  args.set(process.argv[i], process.argv[i + 1]);
}
const input = args.get("--input"), evidenceDirectory = args.get("--evidence"), output = args.get("--output");
const modelId = args.get("--model-id"), ifcImage = args.get("--ifc-image-digest"), fragmentsImage = args.get("--fragments-image-digest");
if (!input || !evidenceDirectory || !output || !/^bimmodel_[a-f0-9]{64}$/.test(modelId ?? "")
    || !/^sha256:[a-f0-9]{64}$/.test(ifcImage ?? "") || !/^sha256:[a-f0-9]{64}$/.test(fragmentsImage ?? "")) {
  throw new Error("Missing exact local input and pinned converter identity");
}
if (existsSync(output)) throw new Error("Output already exists; refusing overwrite");
const sha = bytes => createHash("sha256").update(bytes).digest("hex");
const log = value => console.log(JSON.stringify({ profile: PROFILE, ...value }));
const sourceStat = statSync(input);
const source = readFileSync(input);
const sourceChecksum = sha(source);
const evidence = await loadIfcOpenShellEvidence(evidenceDirectory);
if (source.length !== evidence.expectedSource.sizeBytes || sourceChecksum !== evidence.expectedSource.checksum) {
  throw new Error("Source does not match the independent IfcOpenShell evidence");
}
log({ phase: "SOURCE_EVIDENCE_VERIFIED", sourceBytes: source.length, sourceChecksum });
const fragments = await convertIfcToFragments(source, { modelId });
log({ phase: "FRAGMENTS_CONVERTED", fragmentsBytes: fragments.byteLength });
const inspection = inspectFragments(modelId, fragments);
const coverage = verifyExpectedCoverage(inspection.componentIndex.components, evidence.expectedAnalysis);
const tree = validateSpatialTree(inspection.relations.spatialTree);
if (!coverage.complete || !inspection.modelMetadata.triangleCount) throw new Error("Geometry coverage is incomplete");
const originalPropertiesJsonBytes = jsonBytes(inspection.properties).byteLength;
const observed = {
  profile: PROFILE, originalPropertiesJsonBytes, standardPropertiesBudgetBytes: PROPERTY_BUDGET,
  recordCount: inspection.properties.records.length,
  originalRecordKeys: Object.keys(inspection.properties.records[0] ?? {}),
  originalAttributeTypes: Object.fromEntries(Object.entries(inspection.properties.records[0]?.attributes ?? {}).map(([key, value]) => [key, value === null ? "null" : Array.isArray(value) ? "array" : typeof value])),
  firstLocalId: inspection.properties.records[0]?.localId,
  firstPropertySetKeys: Object.keys(inspection.properties.records[0]?.propertySets[0] ?? {}),
  firstPropertyValueKeys: Object.keys(inspection.properties.records[0]?.propertySets[0]?.properties[0] ?? {}),
  metadata: inspection.modelMetadata, componentCoverage: coverage,
};
writeFileSync(join(dirname(output), "schema-observation.json"), jsonBytes(observed), { flag: "wx" });
log({ phase: "INSPECTED", originalPropertiesJsonBytes, recordCount: observed.recordCount, triangleCount: inspection.modelMetadata.triangleCount });
if (inspection.properties.records.length !== coverage.expectedGeometryComponents) throw new Error("Property record coverage is incomplete");

const staging = join(dirname(output), ".local-preview-staging-" + randomUUID());
mkdirSync(staging, { mode: 0o700 });
mkdirSync(join(staging, "properties"), { mode: 0o700 });
const artifacts = [];
function writeArtifact(slot, path, content, mimeType) {
  writeFileSync(join(staging, path), content, { flag: "wx", mode: 0o600 });
  const descriptor = { slot, path, checksum: sha(content), sizeBytes: content.byteLength, mimeType };
  artifacts.push(descriptor);
  return descriptor;
}
writeArtifact("FRAGMENTS_MODEL", "model.frag", fragments, "application/vnd.zhuoyu.bim.fragments");
writeArtifact("COMPONENT_INDEX", "component-index.json", jsonBytes(inspection.componentIndex), "application/json");
writeArtifact("RELATIONS", "relations.json", jsonBytes(inspection.relations), "application/json");
writeArtifact("MODEL_METADATA", "model-metadata.json", jsonBytes(inspection.modelMetadata), "application/json");
const byId = new Map(inspection.componentIndex.components.map(item => [item.localId, item]));
const shards = [], summaryRecords = [];
let maxShardSizeBytes = 0, totalShardBytes = 0;
for (const record of inspection.properties.records) {
  const component = byId.get(record.localId);
  if (!component || component.sourceStableId !== record.sourceStableId || !Number.isSafeInteger(record.localId) || record.localId <= 0) {
    throw new Error("Property identity does not match the verified geometry component");
  }
  const path = `properties/component-${record.localId}.json`;
  const content = jsonBytes({ schemaVersion: "bim-lw-local-component-properties/1", record });
  writeFileSync(join(staging, path), content, { flag: "wx", mode: 0o600 });
  shards.push({ localId: record.localId, sourceStableId: record.sourceStableId, path, checksum: sha(content), sizeBytes: content.byteLength });
  maxShardSizeBytes = Math.max(maxShardSizeBytes, content.byteLength);
  totalShardBytes += content.byteLength;
  const scalarAttributes = Object.fromEntries(Object.entries(record.attributes).filter(([, value]) => value === null || ["boolean", "number", "string"].includes(typeof value)));
  summaryRecords.push({ localId: record.localId, sourceStableId: record.sourceStableId, ifcType: component.ifcClass, attributes: scalarAttributes, propertySets: [] });
}
const summary = writeArtifact("LOCAL_PROPERTIES_SUMMARY", "properties.json", jsonBytes({
  schemaVersion: "bim-lw-properties/1", profile: PROFILE, contentScope: "SUMMARY_ONLY", complete: false, records: summaryRecords,
}), "application/json");
log({ phase: "PROPERTIES_SHARDED", shardCount: shards.length, maxShardSizeBytes, totalShardBytes, summaryBytes: summary.sizeBytes });

const thumbnail = renderFragmentsSurfacePreview(modelId, fragments, { width: 512, height: 512 });
const preview = renderFragmentsSurfacePreview(modelId, fragments, { width: 1600, height: 900 });
writeArtifact("THUMBNAIL_IMAGE", "thumbnail.png", thumbnail.png, "image/png");
writeArtifact("PREVIEW_IMAGE", "preview.png", preview.png, "image/png");
const pickableIds = new Set(byId.keys()), assigned = new Set();
const pending = [...inspection.relations.spatialTree];
while (pending.length) {
  const node = pending.pop();
  if (pickableIds.has(node.localId)) assigned.add(node.localId);
  pending.push(...node.children);
}
const warning = originalPropertiesJsonBytes > PROPERTY_BUDGET ? "STANDARD_PROPERTIES_BUDGET_EXCEEDED" : "NONSTANDARD_LOCAL_PROPERTIES_LAYOUT";
const quality = {
  schemaVersion: "bim-lw-local-preview-quality/1", profile: PROFILE, status: "LOCAL_PREVIEW_VERIFIED",
  publicationState: "LOCAL_PREVIEW_ONLY", readyForBimView: false, standardCandidateCompliant: false,
  warnings: [warning, ...(assigned.size < pickableIds.size ? ["UNASSIGNED_SPATIAL_COMPONENTS"] : [])],
  standardCandidate: { accepted: false, reason: warning, originalPropertiesJsonBytes, standardPropertiesBudgetBytes: PROPERTY_BUDGET },
  componentCoverage: coverage, geometry: { nonEmpty: true, triangleCount: inspection.modelMetadata.triangleCount },
  properties: { completeOriginalRecordsPreserved: true, recordCount: shards.length, summaryOnly: true, originalPropertiesJsonBytes, maxShardSizeBytes, totalShardBytes },
  relations: { complete: tree.complete, nodeCount: tree.nodeCount, maxDepth: tree.maxDepth, spatialRootCount: inspection.relations.spatialTree.length,
    spatiallyAssignedPickableComponents: assigned.size, unassignedPickableComponents: pickableIds.size - assigned.size, assignmentComplete: assigned.size === pickableIds.size },
  images: { thumbnail: { width: thumbnail.width, height: thumbnail.height, renderedTriangleCount: thumbnail.renderedTriangleCount, visiblePixelCount: thumbnail.visiblePixelCount },
    preview: { width: preview.width, height: preview.height, renderedTriangleCount: preview.renderedTriangleCount, visiblePixelCount: preview.visiblePixelCount, actualFragmentsSurfaceRender: true } },
};
writeArtifact("QUALITY_REPORT", "quality-report.json", jsonBytes(quality), "application/json");
const helperChecksum = sha(readFileSync(new URL(import.meta.url)));
const config = { profile: PROFILE, propertiesLayout: "PER_COMPONENT", summaryContent: "SCALAR_ATTRIBUTES_ONLY", shardContent: "COMPLETE_ORIGINAL_RECORD",
  ifcAnalysis: { ...evidence.analysisProvenance, imageDigest: ifcImage },
  fragments: { packageVersion: "3.4.7", webIfcVersion: "0.0.77", compressed: true, coordinateToOrigin: true, includeUniqueAttributes: true, includeRelationNames: true },
  thumbnail: { width: 512, height: 512, renderer: "SOFTWARE_SURFACE_V1" }, preview: { width: 1600, height: 900, renderer: "SOFTWARE_SURFACE_V1" } };
const manifest = {
  manifestSchemaVersion: "bim-lw-local-preview-artifact-set/1", profile: PROFILE, publicationState: "LOCAL_PREVIEW_ONLY",
  readyForBimView: false, standardCandidateCompliant: false, modelId,
  binding: { state: "LOCAL_UNBOUND_PREVIEW", revisionId: null, artifactSetId: null },
  checksumAlgorithm: "SHA-256", source: { format: "IFC", ifcSchema: inspection.modelMetadata.ifcSchema, checksum: sourceChecksum, sizeBytes: source.length },
  converter: { name: "THAT_OPEN_FRAGMENTS", version: "3.4.7", webIfcVersion: "0.0.77", workerBuildId: fragmentsImage },
  localPackager: { name: "local-sharded-preview.mjs", checksum: helperChecksum, standardCandidatePipelineModified: false },
  config: { hash: sha(jsonBytes(config)), parameters: config }, componentCoverage: coverage, artifacts,
  localPreview: { properties: { layout: "PER_COMPONENT", summary: { path: summary.path, checksum: summary.checksum, sizeBytes: summary.sizeBytes },
    originalPropertiesJsonBytes, standardPropertiesBudgetBytes: PROPERTY_BUDGET, shardSchemaVersion: "bim-lw-local-component-properties/1",
    recordCount: shards.length, maxShardSizeBytes, totalShardBytes, shards } },
};
writeFileSync(join(staging, "manifest.json"), jsonBytes(manifest), { flag: "wx", mode: 0o600 });
const sourceAfter = statSync(input);
if (sourceAfter.size !== sourceStat.size || sourceAfter.mtimeMs !== sourceStat.mtimeMs || sha(readFileSync(input)) !== sourceChecksum) {
  throw new Error("Source changed during local packaging");
}
renameSync(staging, output);
log({ phase: "LOCAL_PREVIEW_ONLY", output, fragmentsBytes: fragments.byteLength, componentCount: shards.length,
  triangleCount: inspection.modelMetadata.triangleCount, originalPropertiesJsonBytes, maxShardSizeBytes, totalShardBytes, manifestSha256: sha(jsonBytes(manifest)) });
