import { createHash, randomUUID } from "node:crypto";
import { constants } from "node:fs";
import { link, lstat, open, realpath, unlink } from "node:fs/promises";
import { dirname, relative, resolve } from "node:path";

import {
  inspectFragments,
  type FragmentsInspection,
} from "./fragments-inspector.js";
import { readRegularFileNoFollow } from "./safe-file-reader.js";

export const FRAGMENTS_PROBE_SCHEMA = "bim-lw-fragments-probe/1" as const;
export const MAX_FRAGMENTS_PROBE_BYTES = 768 * 1024 * 1024;
export const MAX_FRAGMENTS_PROBE_RESULT_BYTES = 128 * 1024 * 1024;
export const MAX_FRAGMENTS_PROBE_COMPONENTS = 1_000_000;
const MAX_METADATA_VALUES = 32_000_000;

const SHA256 = /^[a-f0-9]{64}$/;
const WORKER_BUILD_ID = /^sha256:[a-f0-9]{64}$/;

export type Vector3 = [number, number, number];

export interface FragmentsProbeComponentIdentity {
  localId: number;
  sourceStableId: string;
  ifcClass: string;
}

export interface FragmentsProbeResultV1 {
  schemaVersion: typeof FRAGMENTS_PROBE_SCHEMA;
  workerBuildId: string;
  input: {
    sha256: string;
    sizeBytes: number;
  };
  safeMetadataEvidence: {
    schemaVersion: "bim-lw-safe-metadata-evidence/1";
    scanned: true;
    violations: 0;
  };
  components: FragmentsProbeComponentIdentity[];
  triangleCount: number;
  bounds: {
    minimum: Vector3;
    maximum: Vector3;
  };
}

export interface FragmentsProbeRequest {
  inputRoot: string;
  inputPath: string;
  outputRoot: string;
  outputPath: string;
  expectedSha256: string;
  expectedSizeBytes: number;
  workerBuildId: string;
}

export class FragmentsProbeError extends Error {
  constructor(readonly errorCode: string) {
    super(errorCode);
    this.name = "FragmentsProbeError";
  }
}

function fail(code: string): never {
  throw new FragmentsProbeError(code);
}

function assertContained(root: string, candidate: string): void {
  const rootPath = resolve(root);
  const candidatePath = resolve(candidate);
  const remainder = relative(rootPath, candidatePath);
  if (
    remainder.length === 0
    || remainder === ".."
    || remainder.startsWith(`..${process.platform === "win32" ? "\\" : "/"}`)
    || resolve(rootPath, remainder) !== candidatePath
  ) {
    fail("FRAGMENTS_PROBE_PATH_INVALID");
  }
}

async function assertResolvedParentContained(
  root: string,
  candidate: string,
): Promise<void> {
  try {
    const [resolvedRoot, resolvedParent] = await Promise.all([
      realpath(root),
      realpath(dirname(candidate)),
    ]);
    assertContained(resolvedRoot, resolve(resolvedParent, "probe-output"));
  } catch (error) {
    if (error instanceof FragmentsProbeError) throw error;
    fail("FRAGMENTS_PROBE_PATH_INVALID");
  }
}

async function assertResolvedInputContained(
  root: string,
  inputPath: string,
): Promise<void> {
  try {
    const [resolvedRoot, resolvedInput] = await Promise.all([
      realpath(root),
      realpath(inputPath),
    ]);
    assertContained(resolvedRoot, resolvedInput);
  } catch (error) {
    if (error instanceof FragmentsProbeError) throw error;
    fail("FRAGMENTS_PROBE_PATH_INVALID");
  }
}

function assertFiniteBounds(bounds: {
  minimum: Vector3;
  maximum: Vector3;
}): void {
  const coordinates = [...bounds.minimum, ...bounds.maximum];
  if (
    coordinates.length !== 6
    || coordinates.some((coordinate) => !Number.isFinite(coordinate))
    || bounds.minimum.some((coordinate, index) =>
      coordinate >= (bounds.maximum[index] ?? Number.NEGATIVE_INFINITY)
    )
  ) {
    fail("FRAGMENTS_PROBE_MODEL_INVALID");
  }
}

const SENSITIVE_METADATA_KEYS = new Set([
  "apikey",
  "clientsecret",
  "accesskey",
  "accesskeyid",
  "secretkey",
  "secretaccesskey",
  "password",
  "credential",
  "credentials",
  "authorization",
  "token",
  "bucket",
  "bucketname",
  "objectkey",
  "versionid",
  "objectversionid",
  "storageobjectid",
  "storageobjectversionid",
  "databaseurl",
  "jdbcurl",
  "naspath",
  "sourcepath",
  "filesystempath",
  "filepath",
  "localpath",
  "sessiontoken",
  "securitytoken",
  "xamzcredential",
  "xamzsecuritytoken",
  "xamzsignature",
]);

const SENSITIVE_URL_QUERY_FIELDS = new Set([
  "awsaccesskeyid",
  "credential",
  "signature",
  "sessiontoken",
  "securitytoken",
  "token",
  "xamzcredential",
  "xamzsecuritytoken",
  "xamzsignature",
]);

function normalizedMetadataKey(value: string): string {
  return value.toLowerCase().replace(/[^a-z0-9]/g, "");
}

function sensitiveHttpUrl(candidate: string): boolean {
  try {
    const url = new URL(candidate);
    const authority = url.hostname.toLowerCase();
    const path = url.pathname.toLowerCase();
    if (
      url.username.length > 0
      || url.password.length > 0
      || authority.includes("storage")
      || authority.includes("minio")
      || authority === "s3"
      || authority.startsWith("s3.")
      || authority.includes("object")
      || authority.includes("bucket")
      || /(?:^|\/)(?:storage|minio|s3|objects?|buckets?)(?:\/|$)/.test(path)
    ) {
      return true;
    }
    for (const name of url.searchParams.keys()) {
      if (SENSITIVE_URL_QUERY_FIELDS.has(normalizedMetadataKey(name))) {
        return true;
      }
    }
    return false;
  } catch {
    return true;
  }
}

function sensitiveMetadataString(value: string): boolean {
  const trimmed = value.trim();
  if (
    /(?:file|s3|minio|nas):\/\//i.test(trimmed)
    || /(?:^|[\s"'(<\[=:])[A-Za-z]:[\\/][^\s"'<>]+/.test(trimmed)
    || /(?:^|[\s"'(<\[=:])\\\\[^\\\s"'<>]+\\[^\s"'<>]+/.test(trimmed)
    || /(?:^|[\s"'(<\[=:])\/[A-Za-z0-9._-]+(?:\/[A-Za-z0-9._-]+)+/.test(trimmed)
    || /^bearer\s/i.test(trimmed)
    || trimmed.includes("-----BEGIN PRIVATE KEY-----")
  ) {
    return true;
  }
  for (const match of trimmed.matchAll(/https?:\/\/[^\s\u0000-\u001f\u007f"'<>]+/gi)) {
    const candidate = match[0];
    if (candidate !== undefined && sensitiveHttpUrl(candidate)) return true;
  }
  return false;
}

function assertMetadataSafe(value: unknown): void {
  // Keep one cursor per nesting level so wide property arrays do not fill the heap.
  type Entry = [string | number, unknown];
  const pending: Iterator<Entry>[] = [[[0, value] as Entry].values()];
  let visited = 0;
  for (let cursor = pending.at(-1); cursor; cursor = pending.at(-1)) {
    const current = cursor.next();
    if (current.done) {
      pending.pop();
      continue;
    }
    visited += 1;
    if (visited > MAX_METADATA_VALUES) fail("FRAGMENTS_PROBE_METADATA_LIMIT_EXCEEDED");
    const [key, entry] = current.value;
    if (
      typeof key === "string"
      && SENSITIVE_METADATA_KEYS.has(normalizedMetadataKey(key))
    ) {
      fail("FRAGMENTS_PROBE_METADATA_INVALID");
    }
    if (typeof entry === "string" && sensitiveMetadataString(entry)) {
      fail("FRAGMENTS_PROBE_METADATA_INVALID");
    } else if (Array.isArray(entry)) {
      pending.push(entry.entries());
    } else if (entry !== null && typeof entry === "object") {
      pending.push(Object.entries(entry).values());
    }
  }
}

export function createFragmentsProbeResult(
  inspection: FragmentsInspection,
  input: { sha256: string; sizeBytes: number },
  workerBuildId: string,
): FragmentsProbeResultV1 {
  if (!WORKER_BUILD_ID.test(workerBuildId)) {
    fail("FRAGMENTS_PROBE_WORKER_BUILD_INVALID");
  }
  const components = inspection.componentIndex.components.map((component) => ({
    localId: component.localId,
    sourceStableId: component.sourceStableId,
    ifcClass: component.ifcClass,
  }));
  if (components.length > MAX_FRAGMENTS_PROBE_COMPONENTS) {
    fail("FRAGMENTS_PROBE_MODEL_INVALID");
  }
  const localIds = new Set<number>();
  const stableIds = new Set<string>();
  let estimatedResultBytes = 1024;
  for (const component of components) {
    if (
      !Number.isSafeInteger(component.localId)
      || component.localId <= 0
      || component.sourceStableId.trim().length === 0
      || component.sourceStableId.length > 4096
      || component.ifcClass.trim().length === 0
      || !/^[A-Za-z][A-Za-z0-9_]{0,255}$/.test(component.ifcClass)
      || /[\u0000-\u001f\u007f]/.test(component.sourceStableId)
      || sensitiveMetadataString(component.sourceStableId)
      || localIds.has(component.localId)
      || stableIds.has(component.sourceStableId)
    ) {
      fail("FRAGMENTS_PROBE_MODEL_INVALID");
    }
    localIds.add(component.localId);
    stableIds.add(component.sourceStableId);
    estimatedResultBytes += Buffer.byteLength(
      component.sourceStableId,
      "utf8",
    ) + Buffer.byteLength(component.ifcClass, "utf8") + 128;
    if (estimatedResultBytes > MAX_FRAGMENTS_PROBE_RESULT_BYTES) {
      fail("FRAGMENTS_PROBE_OUTPUT_LIMIT_EXCEEDED");
    }
  }
  if (
    components.length === 0
    || !Number.isSafeInteger(inspection.modelMetadata.triangleCount)
    || inspection.modelMetadata.triangleCount <= 0
  ) {
    fail("FRAGMENTS_PROBE_MODEL_INVALID");
  }
  assertFiniteBounds(inspection.modelMetadata.bounds);
  assertMetadataSafe({
    properties: inspection.properties,
    relations: inspection.relations,
    modelMetadata: inspection.modelMetadata,
  });
  return {
    schemaVersion: FRAGMENTS_PROBE_SCHEMA,
    workerBuildId,
    input,
    safeMetadataEvidence: {
      schemaVersion: "bim-lw-safe-metadata-evidence/1",
      scanned: true,
      violations: 0,
    },
    components,
    triangleCount: inspection.modelMetadata.triangleCount,
    bounds: inspection.modelMetadata.bounds,
  };
}

async function writeJsonAtomically(
  root: string,
  outputPath: string,
  value: FragmentsProbeResultV1,
): Promise<void> {
  assertContained(root, outputPath);
  await assertResolvedParentContained(root, outputPath);
  try {
    await lstat(outputPath);
    fail("FRAGMENTS_PROBE_OUTPUT_INVALID");
  } catch (error) {
    if (error instanceof FragmentsProbeError) throw error;
    if (!(error instanceof Error) || !("code" in error) || error.code !== "ENOENT") {
      fail("FRAGMENTS_PROBE_OUTPUT_INVALID");
    }
  }
  const temporaryPath = `${outputPath}.${randomUUID()}.tmp`;
  let file;
  try {
    file = await open(
      temporaryPath,
      constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | constants.O_NOFOLLOW,
      0o600,
    );
    const serialized = `${JSON.stringify(value)}\n`;
    if (Buffer.byteLength(serialized, "utf8") > MAX_FRAGMENTS_PROBE_RESULT_BYTES) {
      fail("FRAGMENTS_PROBE_OUTPUT_LIMIT_EXCEEDED");
    }
    await file.writeFile(serialized, "utf8");
    await file.sync();
    await file.close();
    file = undefined;
    await link(temporaryPath, outputPath);
    await unlink(temporaryPath);
  } catch (error) {
    await file?.close().catch(() => undefined);
    await unlink(temporaryPath).catch(() => undefined);
    if (error instanceof FragmentsProbeError) throw error;
    fail("FRAGMENTS_PROBE_OUTPUT_INVALID");
  }
}

export async function probeFragmentsSnapshot(
  request: FragmentsProbeRequest,
  inspector: typeof inspectFragments = inspectFragments,
): Promise<FragmentsProbeResultV1> {
  assertContained(request.inputRoot, request.inputPath);
  if (
    !request.inputPath.endsWith(".frag")
    || !SHA256.test(request.expectedSha256)
    || !Number.isSafeInteger(request.expectedSizeBytes)
    || request.expectedSizeBytes <= 0
    || request.expectedSizeBytes > MAX_FRAGMENTS_PROBE_BYTES
  ) {
    fail("FRAGMENTS_PROBE_ARGUMENT_INVALID");
  }
  await assertResolvedInputContained(request.inputRoot, request.inputPath);
  const fragments = await readRegularFileNoFollow(request.inputPath, {
    label: "Fragments snapshot",
    maxBytes: MAX_FRAGMENTS_PROBE_BYTES,
  }).catch((error: unknown) => {
    if (error instanceof FragmentsProbeError) throw error;
    return fail("FRAGMENTS_PROBE_INPUT_INVALID");
  });
  if (fragments.byteLength !== request.expectedSizeBytes) {
    fail("FRAGMENTS_PROBE_SIZE_MISMATCH");
  }
  const actualSha256 = createHash("sha256").update(fragments).digest("hex");
  if (actualSha256 !== request.expectedSha256) {
    fail("FRAGMENTS_PROBE_SHA256_MISMATCH");
  }
  let inspection: FragmentsInspection;
  try {
    inspection = inspector("fragments-probe", fragments);
  } catch {
    fail("FRAGMENTS_PROBE_MODEL_INVALID");
  }
  const result = createFragmentsProbeResult(
    inspection,
    { sha256: actualSha256, sizeBytes: fragments.byteLength },
    request.workerBuildId,
  );
  await writeJsonAtomically(request.outputRoot, request.outputPath, result);
  return result;
}
