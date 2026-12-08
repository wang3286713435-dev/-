import { createHash } from "node:crypto";
import { spawnSync } from "node:child_process";
import {
  mkdir,
  mkdtemp,
  readFile,
  rm,
  symlink,
  unlink,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it } from "vitest";

import {
  executeCandidateCli,
  runCandidateCli,
} from "../src/cli.js";
import { MINIMAL_IFC, MINIMAL_IFC_WITH_PROPERTY_SET } from "./fixtures/minimal-ifc.js";

const FIXTURE_EVIDENCE_WORKER_BUILD_ID = `git-${"a".repeat(40)}`;
const FIXTURE_FRAGMENTS_IMAGE_DIGEST = `sha256:${"b".repeat(64)}`;
const FIXTURE_IFC_IMAGE_DIGEST = `sha256:${"c".repeat(64)}`;
const BUILT_CLI_PATH = join(process.cwd(), "dist", "src", "cli.js");

async function writeEvidenceFixture(
  directory: string,
  source: Uint8Array,
  options: { componentSourceStableId?: string } = {},
): Promise<void> {
  await mkdir(directory);
  const artifactPayloads = [
    {
      slot: "MODEL_METADATA",
      path: "model-metadata.json",
      value: {
        geometricComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
      },
    },
    {
      slot: "COMPONENT_INDEX",
      path: "component-index.json",
      value: {
        components: [{
          sourceStableId:
            options.componentSourceStableId ?? "1YvctVUK5A9uCtEqgw4Gxb",
          ifcClass: "IfcBuildingElementProxy",
        }],
      },
    },
    {
      slot: "QUALITY_REPORT",
      path: "quality-report.json",
      value: {
        geometryFailureIds: [],
        meshRepresentationGeometryFailureIds: [],
        geometryFailureClassification:
          "MESH_REPRESENTATION_CREATE_SHAPE_FAILED_V1",
      },
    },
  ].map((artifact) => ({
    ...artifact,
    content: new TextEncoder().encode(JSON.stringify(artifact.value)),
  }));
  const manifest = {
    manifestSchemaVersion: "bim-lw-ifc-analysis/1",
    profile: "IFC_OPEN_SHELL_ANALYSIS_V1",
    stage: "IFC_ANALYSIS",
    publicationState: "CANDIDATE_UNBOUND",
    readyForBimView: false,
    converter: {
      name: "IFCOPENSHELL",
      version: "0.8.3",
      workerBuildId: FIXTURE_EVIDENCE_WORKER_BUILD_ID,
    },
    source: {
      format: "IFC",
      ifcSchema: "IFC4",
      checksum: createHash("sha256").update(source).digest("hex"),
      sizeBytes: source.byteLength,
    },
    artifacts: artifactPayloads.map(({ slot, path, content }) => ({
      slot,
      path,
      mimeType: "application/json",
      checksum: createHash("sha256").update(content).digest("hex"),
      sizeBytes: content.byteLength,
    })),
  };
  await Promise.all([
    ...artifactPayloads.map(({ path, content }) =>
      writeFile(join(directory, path), content)
    ),
    writeFile(join(directory, "manifest.json"), JSON.stringify(manifest)),
  ]);
}

describe("runCandidateCli", () => {
  it("maps an unexpected exception to fixed WORKER_FAILED output", async () => {
    const secret = "/private/sensitive/internal-stack-value";
    const outputs: string[] = [];

    const exitCode = await executeCandidateCli(
      [],
      (output) => outputs.push(output),
      async () => {
        throw new Error(secret);
      },
    );

    expect(exitCode).toBe(1);
    expect(outputs).toEqual([
      `${JSON.stringify({
        status: "FAILED",
        errorCode: "WORKER_FAILED",
        message: "Fragments 候选生成失败",
      })}\n`,
    ]);
    expect(outputs.join("")).not.toContain(secret);
  });

  it("prints a fixed input rejection as JSON without leaking arguments", () => {
    const secretPath = "/private/sensitive/customer-model.ifc";
    const result = spawnSync(
      process.execPath,
      [BUILT_CLI_PATH, "--input", secretPath],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_INPUT_REJECTED",
      message: "Fragments 候选任务输入不符合安全约束",
    });
    expect(result.stdout).not.toContain(secretPath);
  });

  it("keeps an untyped IFC read failure retryable and sanitized", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-input-failure-"));
    const target = join(root, "sensitive-target.ifc");
    const link = join(root, "customer-input.ifc");
    await writeFile(target, MINIMAL_IFC);
    await symlink(target, link);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        link,
        "--evidence",
        join(root, "missing-sensitive-evidence"),
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(1);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_FAILED",
      message: "Fragments 候选生成失败",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("symbolic link");
  });

  it("maps an invalid model identifier to the fixed input rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-model-id-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "sensitive\nmodel-id",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_INPUT_REJECTED",
      message: "Fragments 候选任务输入不符合安全约束",
    });
    expect(result.stdout).not.toContain("model-id");
  });

  it("keeps an untyped evidence-loader failure retryable and sanitized", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-evidence-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidencePath = join(root, "sensitive-missing-evidence");
    await writeFile(inputPath, MINIMAL_IFC);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidencePath,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(1);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_FAILED",
      message: "Fragments 候选生成失败",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("ENOENT");
  });

  it("maps a malformed evidence manifest to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-manifest-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    await writeFile(
      join(evidenceDirectory, "manifest.json"),
      "{\"manifestSchemaVersion\":",
    );

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("manifestSchemaVersion");
  });

  it("maps an evidence artifact checksum mismatch to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-checksum-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    await writeFile(
      join(evidenceDirectory, "model-metadata.json"),
      JSON.stringify({ geometricComponentIds: ["tampered-private-id"] }),
    );

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("tampered-private-id");
    expect(result.stdout).not.toContain("checksum");
  });

  it("maps an invalid evidence artifact slot to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-slot-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    const manifestPath = join(evidenceDirectory, "manifest.json");
    const manifest = JSON.parse(await readFile(manifestPath, "utf8")) as {
      artifacts: Array<Record<string, unknown>>;
    };
    manifest.artifacts[0] = {
      ...manifest.artifacts[0],
      slot: "PRIVATE_UNKNOWN_SLOT",
    };
    await writeFile(manifestPath, JSON.stringify(manifest));

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("PRIVATE_UNKNOWN_SLOT");
    expect(result.stdout).not.toContain("slot");
  });

  it("maps an escaping evidence artifact path to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-path-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    const manifestPath = join(evidenceDirectory, "manifest.json");
    const manifest = JSON.parse(await readFile(manifestPath, "utf8")) as {
      artifacts: Array<Record<string, unknown>>;
    };
    manifest.artifacts[0] = {
      ...manifest.artifacts[0],
      path: "../private-model-metadata.json",
    };
    await writeFile(manifestPath, JSON.stringify(manifest));

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("private-model-metadata");
    expect(result.stdout).not.toContain("path");
  });

  it("maps an invalid evidence artifact size to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-size-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    const manifestPath = join(evidenceDirectory, "manifest.json");
    const manifest = JSON.parse(await readFile(manifestPath, "utf8")) as {
      artifacts: Array<Record<string, unknown>>;
    };
    manifest.artifacts[0] = {
      ...manifest.artifacts[0],
      sizeBytes: 0,
    };
    await writeFile(manifestPath, JSON.stringify(manifest));

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("size");
  });

  it("maps a symbolic-link evidence file to the fixed final integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-link-rejection-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);
    const manifestPath = join(evidenceDirectory, "manifest.json");
    const privateTarget = join(evidenceDirectory, "private-manifest.json");
    await writeFile(privateTarget, await readFile(manifestPath));
    await unlink(manifestPath);
    await symlink(privateTarget, manifestPath);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("private-manifest");
    expect(result.stdout).not.toContain("symbolic link");
  });

  it("maps source-evidence mismatch to the fixed integrity rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-integrity-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const differentSource = new TextEncoder().encode(`${MINIMAL_IFC}\n`);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, differentSource),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_INTEGRITY_REJECTED",
      message: "Fragments 候选未通过完整性校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("does not match");
  });

  it("keeps an untyped candidate-build failure retryable and sanitized", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-build-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source, {
        componentSourceStableId: "sensitive-inconsistent-id",
      }),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(1);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_FAILED",
      message: "Fragments 候选生成失败",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("sensitive-inconsistent-id");
  }, 30_000);

  it("maps an existing output directory to the fixed output rejection", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-output-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const outputDirectory = join(root, "sensitive-existing-candidate");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
      mkdir(outputDirectory),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        outputDirectory,
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(2);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "CANDIDATE_OUTPUT_REJECTED",
      message: "Fragments 候选输出未通过发布校验",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("already exists");
  }, 30_000);

  it("keeps an untyped publisher I/O failure retryable and sanitized", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-publish-failure-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const outputDirectory = join(root, "missing-parent", "candidate");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        outputDirectory,
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status).toBe(1);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      status: "FAILED",
      errorCode: "WORKER_FAILED",
      message: "Fragments 候选生成失败",
    });
    expect(result.stdout).not.toContain(root);
    expect(result.stdout).not.toContain("ENOENT");
  }, 30_000);

  it("builds one unbound candidate from a private IFC snapshot and evidence", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const outputDirectory = join(root, "candidate");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);

    await expect(
      runCandidateCli([
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        outputDirectory,
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ]),
    ).resolves.toEqual({
      manifestPath: join(outputDirectory, "manifest.json"),
      publicationState: "CANDIDATE_UNBOUND",
      readyForBimView: false,
    });
    const manifest = JSON.parse(
      await readFile(join(outputDirectory, "manifest.json"), "utf8"),
    ) as {
      source: { checksum: string };
      converter: { workerBuildId: string };
    };
    expect(manifest.source.checksum).toBe(
      createHash("sha256").update(source).digest("hex"),
    );
    expect(manifest.converter.workerBuildId).toBe(
      FIXTURE_FRAGMENTS_IMAGE_DIGEST,
    );
  }, 30_000);

  it("preserves all IFC properties and records the compact encoding requested by the Mac worker", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-compact-"));
    try {
      const source = new TextEncoder().encode(MINIMAL_IFC_WITH_PROPERTY_SET);
      const input = join(root, "fixture.ifc");
      const evidence = join(root, "evidence");
      await writeFile(input, source);
      await writeEvidenceFixture(evidence, source);
      const args = [
        "--input", input, "--evidence", evidence, "--model-id", "fixture-model",
        "--worker-build-id", FIXTURE_FRAGMENTS_IMAGE_DIGEST, "--ifc-image-digest", FIXTURE_IFC_IMAGE_DIGEST,
      ];
      const legacy = join(root, "legacy");
      const compact = join(root, "compact");
      await runCandidateCli([...args, "--output", legacy]);
      await runCandidateCli([...args, "--output", compact, "--properties-encoding", "compact"]);

      const original = await readFile(join(legacy, "properties.json"), "utf8");
      const encoded = await readFile(join(compact, "properties.json"), "utf8");
      expect(original).toContain("FireRating");
      expect(encoded).toBe(JSON.stringify(JSON.parse(original)) + "\n");
      expect(Buffer.byteLength(encoded)).toBeLessThan(Buffer.byteLength(original));

      const oldManifest = JSON.parse(await readFile(join(legacy, "manifest.json"), "utf8"));
      const newManifest = JSON.parse(await readFile(join(compact, "manifest.json"), "utf8"));
      expect(oldManifest.config.parameters).not.toHaveProperty("propertiesEncoding");
      expect(newManifest.config.parameters.propertiesEncoding).toBe("COMPACT_SORTED_V1");
      expect(newManifest.config.hash).not.toBe(oldManifest.config.hash);
      expect(newManifest.artifacts).toContainEqual(expect.objectContaining({
        slot: "PROPERTIES",
        sizeBytes: Buffer.byteLength(encoded),
        checksum: createHash("sha256").update(encoded).digest("hex"),
      }));
    } finally {
      await rm(root, { recursive: true, force: true });
    }
  }, 30_000);

  it("rejects a symbolic-link IFC input before loading evidence", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-cli-link-"));
    const target = join(root, "target.ifc");
    const link = join(root, "input.ifc");
    await writeFile(target, MINIMAL_IFC);
    await symlink(target, link);

    await expect(
      runCandidateCli([
        "--input",
        link,
        "--evidence",
        join(root, "missing-evidence"),
        "--output",
        join(root, "candidate"),
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "fixture-model",
      ]),
    ).rejects.toThrow("IFC snapshot refused symbolic link");
  });

  it("runs the built CLI from dist without treating dist as the worker root", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-built-cli-"));
    const inputPath = join(root, "fixture.ifc");
    const evidenceDirectory = join(root, "evidence");
    const outputDirectory = join(root, "candidate");
    const source = new TextEncoder().encode(MINIMAL_IFC);
    await Promise.all([
      writeFile(inputPath, source),
      writeEvidenceFixture(evidenceDirectory, source),
    ]);

    const result = spawnSync(
      process.execPath,
      [
        BUILT_CLI_PATH,
        "--input",
        inputPath,
        "--evidence",
        evidenceDirectory,
        "--output",
        outputDirectory,
        "--worker-build-id",
        FIXTURE_FRAGMENTS_IMAGE_DIGEST,
        "--ifc-image-digest",
        FIXTURE_IFC_IMAGE_DIGEST,
        "--model-id",
        "built-fixture-model",
      ],
      { encoding: "utf8", timeout: 30_000 },
    );

    expect(result.status, result.stderr).toBe(0);
    expect(result.stderr).toBe("");
    expect(JSON.parse(result.stdout)).toEqual({
      manifestPath: join(outputDirectory, "manifest.json"),
      publicationState: "CANDIDATE_UNBOUND",
      readyForBimView: false,
    });
    await expect(
      readFile(join(outputDirectory, "manifest.json"), "utf8"),
    ).resolves.toContain('"publicationState": "CANDIDATE_UNBOUND"');
  }, 30_000);
});
