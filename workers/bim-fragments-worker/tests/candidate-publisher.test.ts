import { createHash } from "node:crypto";
import { mkdtemp, readFile, readdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it } from "vitest";

import { buildCandidateArtifactSet } from "../src/candidate-pipeline.js";
import { publishCandidateArtifactSet } from "../src/candidate-publisher.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

const FIXTURE_WORKER_BUILD_ID = `sha256:${"a".repeat(64)}`;
const FIXTURE_IFC_IMAGE_DIGEST = `sha256:${"d".repeat(64)}`;
const ANALYSIS_PROVENANCE = {
  converter: {
    name: "IFCOPENSHELL" as const,
    version: "0.8.3",
    workerBuildId: `git-${"b".repeat(40)}`,
  },
  evidenceBundleChecksum: "c".repeat(64),
};

describe("publishCandidateArtifactSet", () => {
  it("atomically writes the verified files and manifest without overwrite", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
      expectedAnalysis: {
        geometricComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
        components: [
          {
            sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
            ifcClass: "IfcBuildingElementProxy",
          },
        ],
      },
    });
    const parent = await mkdtemp(join(tmpdir(), "bim-lw-package-"));
    const output = join(parent, "artifact-set");

    await expect(
      publishCandidateArtifactSet(artifactSet, output),
    ).resolves.toBe(join(output, "manifest.json"));
    expect((await readdir(output)).sort()).toEqual([
      "component-index.json",
      "manifest.json",
      "model-metadata.json",
      "model.frag",
      "preview.png",
      "properties.json",
      "quality-report.json",
      "relations.json",
      "thumbnail.png",
    ]);
    const manifest = JSON.parse(
      await readFile(join(output, "manifest.json"), "utf8"),
    ) as { publicationState: string; readyForBimView: boolean };
    expect(manifest).toMatchObject({
      publicationState: "CANDIDATE_UNBOUND",
      readyForBimView: false,
    });
    await expect(
      publishCandidateArtifactSet(artifactSet, output),
    ).rejects.toThrow("already exists");
  }, 30_000);

  it("rejects a package whose fixed Fragments slot was renamed", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
      expectedAnalysis: {
        geometricComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
        components: [
          {
            sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
            ifcClass: "IfcBuildingElementProxy",
          },
        ],
      },
    });
    const fragments = artifactSet.files.get("model.frag");
    expect(fragments).toBeDefined();
    const renamedFiles = new Map(artifactSet.files);
    renamedFiles.delete("model.frag");
    renamedFiles.set("renamed.frag", fragments!);
    const renamedSet = {
      manifest: {
        ...artifactSet.manifest,
        artifacts: artifactSet.manifest.artifacts.map((artifact) =>
          artifact.slot === "FRAGMENTS_MODEL"
            ? { ...artifact, path: "renamed.frag" }
            : artifact,
        ),
      },
      files: renamedFiles,
    };
    const parent = await mkdtemp(join(tmpdir(), "bim-lw-package-invalid-"));

    await expect(
      publishCandidateArtifactSet(renamedSet, join(parent, "artifact-set")),
    ).rejects.toThrow("fixed artifact contract");
  }, 30_000);
});
