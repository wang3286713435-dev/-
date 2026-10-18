import { createHash } from "node:crypto";
import {
  mkdtemp,
  readFile,
  symlink,
  unlink,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it } from "vitest";

import { loadIfcOpenShellEvidence } from "../src/evidence-loader.js";

const FIXTURE_WORKER_BUILD_ID = `git-${"a".repeat(40)}`;

const DEFAULT_MODEL_METADATA = {
  geometricComponentIds: ["ifc-guid-1"],
};
const DEFAULT_COMPONENT_INDEX = {
  components: [
    {
      sourceStableId: "ifc-guid-1",
      ifcClass: "IfcWall",
    },
    {
      sourceStableId: "ifc-guid-2",
      ifcClass: "IfcCovering",
    },
  ],
};
const DEFAULT_QUALITY_REPORT = {
  geometryFailureIds: ["ifc-guid-2"],
  meshRepresentationGeometryFailureIds: ["ifc-guid-2"],
  geometryFailureClassification:
    "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1",
};

interface EvidenceArtifactFixture {
  slot: string;
  path: string;
  mimeType: string;
  checksum: string;
  sizeBytes: number;
}

interface EvidenceFixtureOptions {
  modelMetadata?: unknown;
  componentIndex?: unknown;
  qualityReport?: unknown;
  mutateManifest?: (manifest: Record<string, unknown>) => void;
}

function jsonBytes(value: unknown): Uint8Array {
  return new TextEncoder().encode(JSON.stringify(value));
}

function encodedLength(value: number): Uint8Array {
  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setBigUint64(0, BigInt(value), false);
  return bytes;
}

async function evidenceBundleChecksum(directory: string): Promise<string> {
  const hash = createHash("sha256");
  hash.update("zhuoyu-ifc-analysis-evidence-bundle-v1\0");
  for (const path of [
    "manifest.json",
    "model-metadata.json",
    "component-index.json",
    "quality-report.json",
  ]) {
    const pathBytes = new TextEncoder().encode(path);
    const content = await readFile(join(directory, path));
    hash.update(encodedLength(pathBytes.byteLength));
    hash.update(pathBytes);
    hash.update(encodedLength(content.byteLength));
    hash.update(content);
  }
  return hash.digest("hex");
}

function artifactFixture(
  slot: string,
  path: string,
  content: Uint8Array,
): EvidenceArtifactFixture {
  return {
    slot,
    path,
    mimeType: "application/json",
    checksum: createHash("sha256").update(content).digest("hex"),
    sizeBytes: content.byteLength,
  };
}

async function createEvidenceFixture(
  options: EvidenceFixtureOptions = {},
): Promise<string> {
  const directory = await mkdtemp(join(tmpdir(), "bim-lw-evidence-"));
  const files = [
    {
      slot: "MODEL_METADATA",
      path: "model-metadata.json",
      content: jsonBytes(options.modelMetadata ?? DEFAULT_MODEL_METADATA),
    },
    {
      slot: "COMPONENT_INDEX",
      path: "component-index.json",
      content: jsonBytes(options.componentIndex ?? DEFAULT_COMPONENT_INDEX),
    },
    {
      slot: "QUALITY_REPORT",
      path: "quality-report.json",
      content: jsonBytes(options.qualityReport ?? DEFAULT_QUALITY_REPORT),
    },
  ] as const;
  const manifest: Record<string, unknown> = {
    manifestSchemaVersion: "bim-lw-ifc-analysis/1",
    profile: "IFC_OPEN_SHELL_ANALYSIS_V1",
    stage: "IFC_ANALYSIS",
    publicationState: "CANDIDATE_UNBOUND",
    readyForBimView: false,
    converter: {
      name: "IFCOPENSHELL",
      version: "0.8.3",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
    },
    source: {
      format: "IFC",
      ifcSchema: "IFC4",
      checksum: "a".repeat(64),
      sizeBytes: 100,
    },
    artifacts: files.map(({ slot, path, content }) =>
      artifactFixture(slot, path, content)
    ),
  };
  options.mutateManifest?.(manifest);
  await Promise.all([
    ...files.map(({ path, content }) =>
      writeFile(join(directory, path), content)
    ),
    writeFile(join(directory, "manifest.json"), JSON.stringify(manifest)),
  ]);
  return directory;
}

describe("loadIfcOpenShellEvidence", () => {
  it("loads the fixed manifest, metadata, and component index shapes", async () => {
    const directory = await createEvidenceFixture();
    const bundleChecksum = await evidenceBundleChecksum(directory);

    await expect(loadIfcOpenShellEvidence(directory)).resolves.toEqual({
      expectedSource: {
        checksum: "a".repeat(64),
        sizeBytes: 100,
      },
      expectedAnalysis: {
        geometricComponentIds: ["ifc-guid-1"],
        geometryFailureIds: ["ifc-guid-2"],
        components: [
          {
            sourceStableId: "ifc-guid-1",
            ifcClass: "IfcWall",
          },
          {
            sourceStableId: "ifc-guid-2",
            ifcClass: "IfcCovering",
          },
        ],
      },
      analysisProvenance: {
        converter: {
          name: "IFCOPENSHELL",
          version: "0.8.3",
          workerBuildId: FIXTURE_WORKER_BUILD_ID,
        },
        evidenceBundleChecksum: bundleChecksum,
      },
    });
  });

  it("rejects manifests outside the fixed analysis-only boundary", async () => {
    const invalidFields: [string, unknown][] = [
      ["manifestSchemaVersion", "bim-lw-ifc-analysis/2"],
      ["profile", "BIM_VIEW"],
      ["stage", "FRAGMENTS_CONVERSION"],
      ["publicationState", "READY"],
      ["readyForBimView", true],
    ];

    for (const [field, value] of invalidFields) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          manifest[field] = value;
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "fixed analysis-only contract",
      );
    }
  });

  it("rejects a converter workerBuildId that is not a lowercase git commit", async () => {
    const invalidBuildIds: unknown[] = [
      undefined,
      `git-${"a".repeat(39)}`,
      `git-${"A".repeat(40)}`,
      `sha256:${"a".repeat(64)}`,
    ];

    for (const workerBuildId of invalidBuildIds) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          manifest.converter = {
            name: "IFCOPENSHELL",
            version: "0.8.3",
            workerBuildId,
          };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "converter workerBuildId",
      );
    }
  });

  it("rejects an unexpected or unversioned IfcOpenShell converter", async () => {
    const invalidConverters: Record<string, unknown>[] = [
      {
        name: "OTHER",
        version: "0.8.3",
        workerBuildId: FIXTURE_WORKER_BUILD_ID,
      },
      {
        name: "IFCOPENSHELL",
        version: "",
        workerBuildId: FIXTURE_WORKER_BUILD_ID,
      },
      {
        name: "IFCOPENSHELL",
        version: "   ",
        workerBuildId: FIXTURE_WORKER_BUILD_ID,
      },
      {
        name: "IFCOPENSHELL",
        workerBuildId: FIXTURE_WORKER_BUILD_ID,
      },
    ];

    for (const converter of invalidConverters) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          manifest.converter = converter;
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "converter identity",
      );
    }
  });

  it("rejects a non-IFC source format or malformed IFC schema", async () => {
    const invalidSourceIdentities = [
      { format: "RVT", ifcSchema: "IFC4" },
      { format: "IFC", ifcSchema: "" },
      { format: "IFC", ifcSchema: "ifc4" },
      { format: "IFC", ifcSchema: "IFC4/../OTHER" },
    ];

    for (const identity of invalidSourceIdentities) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          manifest.source = {
            ...manifest.source as Record<string, unknown>,
            ...identity,
          };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "manifest source format or schema",
      );
    }
  });

  it("rejects missing, extra, duplicate, or unknown analysis artifact slots", async () => {
    const mutations: ((artifacts: EvidenceArtifactFixture[]) => EvidenceArtifactFixture[])[] = [
      (artifacts) => artifacts.slice(0, 2),
      (artifacts) => [
        ...artifacts,
        {
          ...artifacts[0]!,
          slot: "EXTRA",
          path: "extra.json",
        },
      ],
      (artifacts) => [
        artifacts[0]!,
        artifacts[1]!,
        { ...artifacts[0]! },
      ],
      (artifacts) => [
        { ...artifacts[0]!, slot: "UNKNOWN" },
        artifacts[1]!,
        artifacts[2]!,
      ],
    ];

    for (const mutate of mutations) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          manifest.artifacts = mutate(
            manifest.artifacts as EvidenceArtifactFixture[],
          );
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "exact analysis artifact slots",
      );
    }
  });

  it("rejects renamed or path-escaping analysis artifacts", async () => {
    for (const path of [
      "renamed.json",
      "../model-metadata.json",
      "/tmp/model-metadata.json",
      "nested/model-metadata.json",
      "nested\\model-metadata.json",
    ]) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          const artifacts = manifest.artifacts as EvidenceArtifactFixture[];
          artifacts[0] = { ...artifacts[0]!, path };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "fixed analysis artifact path",
      );
    }
  });

  it("rejects analysis artifacts without the fixed application/json MIME type", async () => {
    for (const mimeType of [
      "text/json",
      "application/json; charset=utf-8",
      undefined,
    ]) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          const artifacts = manifest.artifacts as EvidenceArtifactFixture[];
          artifacts[1] = {
            ...artifacts[1]!,
            mimeType: mimeType as string,
          };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "application/json",
      );
    }
  });

  it("rejects unsafe declared analysis artifact sizes", async () => {
    for (const sizeBytes of [
      0,
      -1,
      1.5,
      64 * 1024 * 1024 + 1,
      "100",
      undefined,
    ]) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          const artifacts = manifest.artifacts as EvidenceArtifactFixture[];
          artifacts[2] = {
            ...artifacts[2]!,
            sizeBytes: sizeBytes as number,
          };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "declared size",
      );
    }
  });

  it("rejects malformed analysis artifact SHA-256 checksums", async () => {
    for (const checksum of [
      "a".repeat(63),
      "A".repeat(64),
      `sha256:${"a".repeat(64)}`,
      "g".repeat(64),
      undefined,
    ]) {
      const directory = await createEvidenceFixture({
        mutateManifest: (manifest) => {
          const artifacts = manifest.artifacts as EvidenceArtifactFixture[];
          artifacts[0] = {
            ...artifacts[0]!,
            checksum: checksum as string,
          };
        },
      });
      await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
        "SHA-256",
      );
    }
  });

  it("rejects an analysis artifact whose actual byte size differs from the manifest", async () => {
    const directory = await createEvidenceFixture({
      mutateManifest: (manifest) => {
        const artifacts = manifest.artifacts as EvidenceArtifactFixture[];
        artifacts[0] = {
          ...artifacts[0]!,
          sizeBytes: artifacts[0]!.sizeBytes + 1,
        };
      },
    });

    await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
      "actual size does not match",
    );
  });

  it("checks the SHA-256 of the same raw bytes before parsing JSON", async () => {
    const directory = await createEvidenceFixture();
    const path = join(directory, "model-metadata.json");
    const tampered = new Uint8Array(await readFile(path));
    tampered[0] = "!".charCodeAt(0);
    await writeFile(path, tampered);

    await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
      "checksum does not match",
    );
  });

  it("rejects symbolic links in independent evidence files", async () => {
    const directory = await createEvidenceFixture();
    const realManifest = join(directory, "real-manifest.json");
    const manifest = await readFile(join(directory, "manifest.json"));
    await writeFile(realManifest, manifest);
    await unlink(join(directory, "manifest.json"));
    await symlink(realManifest, join(directory, "manifest.json"));

    await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
      "IfcOpenShell evidence manifest.json refused symbolic link",
    );
  });

  it("rejects symbolic links for manifest-declared analysis artifacts", async () => {
    const directory = await createEvidenceFixture();
    const artifactPath = join(directory, "model-metadata.json");
    const realArtifactPath = join(directory, "real-model-metadata.json");
    await writeFile(realArtifactPath, await readFile(artifactPath));
    await unlink(artifactPath);
    await symlink(realArtifactPath, artifactPath);

    await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
      "IfcOpenShell evidence model-metadata.json refused symbolic link",
    );
  });

  it("rejects a symbolic-link evidence directory", async () => {
    const directory = await createEvidenceFixture();
    const parent = await mkdtemp(join(tmpdir(), "bim-lw-evidence-root-link-"));
    const linkedDirectory = join(parent, "evidence");
    await symlink(directory, linkedDirectory, "dir");

    await expect(loadIfcOpenShellEvidence(linkedDirectory)).rejects.toThrow(
      "evidence directory refused symbolic link",
    );
  });

  it("rejects failure IDs without exactly matching mesh confirmation", async () => {
    const directory = await createEvidenceFixture({
      qualityReport: {
        geometryFailureIds: ["ifc-guid-2"],
        meshRepresentationGeometryFailureIds: [],
      },
    });

    await expect(loadIfcOpenShellEvidence(directory)).rejects.toThrow(
      "lack mesh-representation confirmation",
    );
  });
});
