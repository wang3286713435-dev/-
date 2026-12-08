import { createHash } from "node:crypto";
import {
  mkdir,
  mkdtemp,
  readFile,
  symlink,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it } from "vitest";

import { convertIfcToFragments } from "../src/fragments-converter.js";
import {
  createFragmentsProbeResult,
  probeFragmentsSnapshot,
  type FragmentsProbeResultV1,
} from "../src/fragments-probe.js";
import type { FragmentsInspection } from "../src/fragments-inspector.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

function sha256(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function inspectionWithComponents(
  components: FragmentsInspection["componentIndex"]["components"],
): FragmentsInspection {
  return {
    componentIndex: {
      schemaVersion: "bim-lw-component-index/1",
      sourceSystem: "IFC_GLOBAL_ID",
      components,
    },
    componentCoverage: {
      complete: true,
      expectedGeometryComponents: components.length,
      mappedGeometryComponents: components.length,
    },
    properties: { schemaVersion: "bim-lw-properties/1", records: [] },
    relations: {
      schemaVersion: "bim-lw-relations/1",
      spatialTree: [],
      relations: [],
    },
    modelMetadata: {
      schemaVersion: "bim-lw-model-metadata/1",
      ifcSchema: "IFC4",
      lengthUnit: "METRE",
      componentCount: components.length,
      geometricComponentCount: components.length,
      triangleCount: 12,
      bounds: { minimum: [0, 0, 0], maximum: [1, 1, 1] },
    },
  };
}

describe("probeFragmentsSnapshot", () => {
  it("probes a real MINIMAL_IFC Fragments snapshot with the frozen V1 schema", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-probe-"));
    const inputRoot = join(root, "input");
    const outputRoot = join(root, "output");
    const inputPath = join(inputRoot, "model.frag");
    const outputPath = join(outputRoot, "result.json");
    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );
    await import("node:fs/promises").then(async ({ mkdir, writeFile }) => {
      await mkdir(inputRoot);
      await mkdir(outputRoot);
      await writeFile(inputPath, fragments);
    });

    const result = await probeFragmentsSnapshot({
      inputRoot,
      inputPath,
      outputRoot,
      outputPath,
      expectedSha256: sha256(fragments),
      expectedSizeBytes: fragments.byteLength,
      workerBuildId: "sha256:" + "a".repeat(64),
    });

    expect(result).toEqual<FragmentsProbeResultV1>({
      schemaVersion: "bim-lw-fragments-probe/1",
      workerBuildId: "sha256:" + "a".repeat(64),
      input: {
        sha256: sha256(fragments),
        sizeBytes: fragments.byteLength,
      },
      safeMetadataEvidence: {
        schemaVersion: "bim-lw-safe-metadata-evidence/1",
        scanned: true,
        violations: 0,
      },
      components: [
        {
          localId: 16,
          sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
          ifcClass: "IfcBuildingElementProxy",
        },
      ],
      triangleCount: 12,
      bounds: {
        minimum: [0, -3, -1],
        maximum: [2, 0, 0],
      },
    });
    expect(JSON.parse(await readFile(outputPath, "utf8"))).toEqual(result);
  });

  it("rejects a snapshot whose expected checksum does not match", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-probe-"));
    const inputRoot = join(root, "input");
    const outputRoot = join(root, "output");
    const inputPath = join(inputRoot, "model.frag");
    const outputPath = join(outputRoot, "result.json");
    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );
    await import("node:fs/promises").then(async ({ mkdir, writeFile }) => {
      await mkdir(inputRoot);
      await mkdir(outputRoot);
      await writeFile(inputPath, fragments);
    });

    await expect(probeFragmentsSnapshot({
      inputRoot,
      inputPath,
      outputRoot,
      outputPath,
      expectedSha256: "0".repeat(64),
      expectedSizeBytes: fragments.byteLength,
      workerBuildId: "sha256:" + "a".repeat(64),
    })).rejects.toMatchObject({ errorCode: "FRAGMENTS_PROBE_SHA256_MISMATCH" });
  });

  it("rejects path escape through a symlinked input directory", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-probe-"));
    const inputRoot = join(root, "input");
    const outside = join(root, "outside");
    const outputRoot = join(root, "output");
    const linkedDirectory = join(inputRoot, "linked");
    const inputPath = join(linkedDirectory, "model.frag");
    const outputPath = join(outputRoot, "result.json");
    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );
    await Promise.all([mkdir(inputRoot), mkdir(outside), mkdir(outputRoot)]);
    await writeFile(join(outside, "model.frag"), fragments);
    await symlink(outside, linkedDirectory, "dir");

    await expect(probeFragmentsSnapshot({
      inputRoot,
      inputPath,
      outputRoot,
      outputPath,
      expectedSha256: sha256(fragments),
      expectedSizeBytes: fragments.byteLength,
      workerBuildId: "sha256:" + "a".repeat(64),
    })).rejects.toMatchObject({ errorCode: "FRAGMENTS_PROBE_PATH_INVALID" });
  });

  it("rejects duplicate component local ids even when stable ids differ", () => {
    const inspection = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
      { localId: 16, sourceStableId: "GUID-B", ifcClass: "IfcDoor" },
    ]);

    expect(() => createFragmentsProbeResult(
      inspection,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_MODEL_INVALID");
  });

  it("rejects duplicate stable component identities and non-finite bounds", () => {
    const duplicateStableId = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
      { localId: 17, sourceStableId: "GUID-A", ifcClass: "IfcDoor" },
    ]);
    expect(() => createFragmentsProbeResult(
      duplicateStableId,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_MODEL_INVALID");

    const nonFinite = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    nonFinite.modelMetadata.bounds.maximum[0] = Number.POSITIVE_INFINITY;
    expect(() => createFragmentsProbeResult(
      nonFinite,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_MODEL_INVALID");
  });

  it("rejects sensitive keys and presigned URLs embedded in Fragments metadata", () => {
    const inspection = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    inspection.properties.records = [{
      localId: 16,
      sourceStableId: "GUID-A",
      attributes: {
        clientSecret: "must-not-leave-the-worker",
        reference: "https://minio.invalid/model?X-Amz-Signature=abc",
      },
      propertySets: [],
    }];

    expect(() => createFragmentsProbeResult(
      inspection,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_METADATA_INVALID");
  });

  it("scans large property sets completely and keeps a finite metadata budget", () => {
    const inspection = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    const values = Array<number>(2_000).fill(7);
    const rows = Array<number[]>(2_100).fill(values);
    const attributes: FragmentsInspection["properties"]["records"][number]["attributes"] = { rows };
    inspection.properties.records = [{
      localId: 16, sourceStableId: "GUID-A", attributes, propertySets: [],
    }];
    const probe = () => createFragmentsProbeResult(
      inspection, { sha256: "0".repeat(64), sizeBytes: 100 }, "sha256:" + "a".repeat(64),
    );

    expect(probe().safeMetadataEvidence.violations).toBe(0);
    attributes.afterAllRows = { clientSecret: "private-marker" };
    expect(probe).toThrow("FRAGMENTS_PROBE_METADATA_INVALID");
    delete attributes.afterAllRows;
    rows.push(...Array<number[]>(2_000).fill(values));
    expect(probe).toThrow("FRAGMENTS_PROBE_METADATA_LIMIT_EXCEEDED");
  });

  it("rejects secret-like field names and embedded private storage paths", () => {
    const inspection = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    inspection.properties.records = [{
      localId: 16,
      sourceStableId: "GUID-A",
      attributes: {
        sourcePath: "copied from /mnt/nas/project/model.ifc",
        sessionToken: "must-not-leave-the-worker",
      },
      propertySets: [],
    }];

    expect(() => createFragmentsProbeResult(
      inspection,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_METADATA_INVALID");
  });

  it("rejects a source-path field even when its value is redacted", () => {
    const inspection = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    inspection.properties.records = [{
      localId: 16,
      sourceStableId: "GUID-A",
      attributes: { sourcePath: "redacted" },
      propertySets: [],
    }];

    expect(() => createFragmentsProbeResult(
      inspection,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).toThrow("FRAGMENTS_PROBE_METADATA_INVALID");
  });

  it("rejects storage URLs without rejecting an ordinary documentation URL", () => {
    const base = inspectionWithComponents([
      { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
    ]);
    base.properties.records = [{
      localId: 16,
      sourceStableId: "GUID-A",
      attributes: { reference: "https://docs.example.com/ifc/构件编码" },
      propertySets: [],
    }];
    expect(() => createFragmentsProbeResult(
      base,
      { sha256: "0".repeat(64), sizeBytes: 100 },
      "sha256:" + "a".repeat(64),
    )).not.toThrow();

    for (const reference of [
      "https://minio.internal/bucket/model.frag",
      "https://files.example.com/objects/model.frag",
      "https://files.example.com/model.frag?X-Amz-Credential=secret",
    ]) {
      const unsafe = structuredClone(base);
      unsafe.properties.records[0]!.attributes.reference = reference;
      expect(() => createFragmentsProbeResult(
        unsafe,
        { sha256: "0".repeat(64), sizeBytes: 100 },
        "sha256:" + "a".repeat(64),
      )).toThrow("FRAGMENTS_PROBE_METADATA_INVALID");
    }
  });

  it("rejects wrong size, corrupt bytes, final symlinks, and pre-existing output", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-probe-"));
    const inputRoot = join(root, "input");
    const outputRoot = join(root, "output");
    const inputPath = join(inputRoot, "model.frag");
    const outputPath = join(outputRoot, "result.json");
    const corrupt = new Uint8Array([1, 2, 3, 4]);
    await Promise.all([mkdir(inputRoot), mkdir(outputRoot)]);
    await writeFile(inputPath, corrupt);
    const base = {
      inputRoot,
      inputPath,
      outputRoot,
      outputPath,
      expectedSha256: sha256(corrupt),
      expectedSizeBytes: corrupt.byteLength,
      workerBuildId: "sha256:" + "a".repeat(64),
    };

    await expect(probeFragmentsSnapshot({
      ...base,
      expectedSizeBytes: corrupt.byteLength + 1,
    })).rejects.toMatchObject({ errorCode: "FRAGMENTS_PROBE_SIZE_MISMATCH" });
    await expect(probeFragmentsSnapshot(base)).rejects.toMatchObject({
      errorCode: "FRAGMENTS_PROBE_MODEL_INVALID",
    });

    const realPath = join(inputRoot, "real.frag");
    await import("node:fs/promises").then(({ rename }) =>
      rename(inputPath, realPath)
    );
    await symlink(realPath, inputPath);
    await expect(probeFragmentsSnapshot(base)).rejects.toMatchObject({
      errorCode: "FRAGMENTS_PROBE_INPUT_INVALID",
    });

    await import("node:fs/promises").then(async ({ rm }) => {
      await rm(inputPath);
      await writeFile(inputPath, corrupt);
      await writeFile(outputPath, "do-not-replace");
    });
    await expect(probeFragmentsSnapshot(base, () =>
      inspectionWithComponents([
        { localId: 16, sourceStableId: "GUID-A", ifcClass: "IfcWall" },
      ])
    )).rejects.toMatchObject({ errorCode: "FRAGMENTS_PROBE_OUTPUT_INVALID" });
    expect(await readFile(outputPath, "utf8")).toBe("do-not-replace");
  });
});
