import { createHash } from "node:crypto";

import { describe, expect, it } from "vitest";

import {
  buildCandidateArtifactSet,
  CANDIDATE_BUDGETS,
} from "../src/candidate-pipeline.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

const EXPECTED_ANALYSIS = {
  geometricComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
  components: [
    {
      sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
      ifcClass: "IfcBuildingElementProxy",
    },
  ],
};
const FIXTURE_WORKER_BUILD_ID = `sha256:${"a".repeat(64)}`;
const FIXTURE_IFC_IMAGE_DIGEST = `sha256:${"a".repeat(64)}`;
const ANALYSIS_PROVENANCE = {
  converter: {
    name: "IFCOPENSHELL" as const,
    version: "0.8.3",
    workerBuildId: `git-${"b".repeat(40)}`,
  },
  evidenceBundleChecksum: "c".repeat(64),
};

describe("buildCandidateArtifactSet", () => {
  it("accepts the same one-GiB IFC source budget as the upstream evidence stage", () => {
    expect(CANDIDATE_BUDGETS.maxSourceBytes).toBe(1024 * 1024 * 1024);
  });

  it("records Fragments recovery without claiming IfcOpenShell geometry completeness", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-recovery-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedAnalysis: {
        geometricComponentIds: [],
        geometryFailureIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
        components: EXPECTED_ANALYSIS.components,
      },
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
    });

    expect(artifactSet.manifest.componentCoverage).toMatchObject({
      verificationMode: "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1",
      ifcOpenShellGeometryComplete: false,
      recoveredGeometryComponents: 1,
      recoveredGeometryComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
    });
    expect(artifactSet.manifest).toMatchObject({
      verification: {
        mode: "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1",
        ifcOpenShellGeometryComplete: false,
        fragmentsGeometryComplete: true,
        recoveredGeometryComponents: 1,
        recoveredGeometryComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
      },
    });
    const quality = JSON.parse(
      new TextDecoder().decode(
        artifactSet.files.get("quality-report.json"),
      ),
    ) as Record<string, unknown>;
    expect(quality).toMatchObject({
      verificationMode: "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1",
      ifcOpenShellGeometryComplete: false,
      fragmentsGeometryComplete: true,
      recoveredGeometryComponents: 1,
      recoveredGeometryComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
    });
    expect(quality).not.toHaveProperty("geometryComplete");
  }, 30_000);

  it("records the explicitly supplied immutable worker content fingerprint", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const workerBuildId = `sha256:${"a".repeat(64)}`;
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model",
      workerBuildId,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
    });

    expect(artifactSet.manifest.converter.workerBuildId).toBe(workerBuildId);
  }, 30_000);

  it("binds the exact IfcOpenShell analysis provenance into quality and config identity", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-provenance-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
      analysisProvenance: ANALYSIS_PROVENANCE,
    });

    expect(artifactSet.manifest.config.parameters).toMatchObject({
      ifcAnalysis: {
        manifestSchemaVersion: "bim-lw-ifc-analysis/1",
        profile: "IFC_OPEN_SHELL_ANALYSIS_V1",
        converter: ANALYSIS_PROVENANCE.converter,
      },
    });
    expect(
      artifactSet.manifest.config.parameters.ifcAnalysis,
    ).toMatchObject({
      converter: {
        imageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      },
    });
    expect(artifactSet.manifest.config.hash).toBe(
      "ff142ea63603029d15f0c5bfa749b26d42e25b75cfab13a23b68632eb8014d14",
    );
    expect(artifactSet.manifest.config.parameters.ifcAnalysis).not.toHaveProperty(
      "evidenceBundleChecksum",
    );
    const quality = JSON.parse(
      new TextDecoder().decode(
        artifactSet.files.get("quality-report.json"),
      ),
    ) as Record<string, unknown>;
    expect(quality).toMatchObject({
      analysisProvenance: {
        manifestSchemaVersion: "bim-lw-ifc-analysis/1",
        profile: "IFC_OPEN_SHELL_ANALYSIS_V1",
        ...ANALYSIS_PROVENANCE,
      },
    });

    const differentEvidence = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-provenance-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
      analysisProvenance: {
        ...ANALYSIS_PROVENANCE,
        evidenceBundleChecksum: "d".repeat(64),
      },
    });
    expect(differentEvidence.manifest.config.hash).toBe(
      artifactSet.manifest.config.hash,
    );
    const differentQuality = JSON.parse(
      new TextDecoder().decode(
        differentEvidence.files.get("quality-report.json"),
      ),
    ) as Record<string, unknown>;
    expect(differentQuality).toMatchObject({
      analysisProvenance: {
        evidenceBundleChecksum: "d".repeat(64),
      },
    });
  }, 30_000);

  it("builds the fixed unbound BIM_VIEW package with verified artifact bytes", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);

    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
    });

    expect(artifactSet.manifest).toMatchObject({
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
      source: {
        format: "IFC",
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
      componentCoverage: {
        complete: true,
        sourceGeometryComponents: 1,
        expectedGeometryComponents: 1,
        mappedGeometryComponents: 1,
        excludedNonPickableComponents: 0,
        exclusionPolicy: "IFC_VOID_FEATURES_V1",
        excludedComponents: [],
        evidenceSource: "IFCOPENSHELL",
      },
    });
    expect(artifactSet.manifest.artifacts.map((artifact) => artifact.slot)).toEqual([
      "FRAGMENTS_MODEL",
      "PROPERTIES",
      "RELATIONS",
      "COMPONENT_INDEX",
      "MODEL_METADATA",
      "QUALITY_REPORT",
      "THUMBNAIL_IMAGE",
      "PREVIEW_IMAGE",
    ]);
    for (const artifact of artifactSet.manifest.artifacts) {
      const content = artifactSet.files.get(artifact.path);
      expect(content).toBeDefined();
      expect(content?.byteLength).toBe(artifact.sizeBytes);
      expect(
        createHash("sha256").update(content ?? new Uint8Array()).digest("hex"),
      ).toBe(artifact.checksum);
    }
  }, 30_000);

  it("rejects mismatched IfcOpenShell source evidence before conversion", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);

    await expect(
      buildCandidateArtifactSet({
        source,
        modelId: "fixture-model",
        workerBuildId: FIXTURE_WORKER_BUILD_ID,
        ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
        analysisProvenance: ANALYSIS_PROVENANCE,
        expectedAnalysis: EXPECTED_ANALYSIS,
        expectedSource: {
          checksum: "0".repeat(64),
          sizeBytes: source.byteLength,
        },
      }),
    ).rejects.toThrow("IfcOpenShell source evidence does not match");
  });

  it("derives relations completion from validated spatial-tree evidence", async () => {
    const source = new TextEncoder().encode(MINIMAL_IFC);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
    });
    const qualityBytes = artifactSet.files.get("quality-report.json");
    expect(qualityBytes).toBeDefined();
    const quality = JSON.parse(
      new TextDecoder().decode(qualityBytes),
    ) as Record<string, unknown>;

    expect(quality).toMatchObject({
      relationsComplete: true,
      warnings: [],
      relations: {
        complete: true,
        spatialRootCount: 1,
        spatialNodeCount: 2,
        maxDepth: 2,
        spatiallyAssignedPickableComponents: 1,
        unassignedPickableComponents: 0,
        assignmentComplete: true,
        queryable: true,
      },
    });
  }, 30_000);

  it("warns without failing complete geometry when IFC spatial assignment is absent", async () => {
    const unassignedIfc = MINIMAL_IFC.replace(
      "#17=IFCRELAGGREGATES('2YvctVUK5A9uCtEqgw4Gxc',$,$,$,#8,(#16));",
      "",
    );
    const source = new TextEncoder().encode(unassignedIfc);
    const artifactSet = await buildCandidateArtifactSet({
      source,
      modelId: "fixture-model-unassigned",
      workerBuildId: FIXTURE_WORKER_BUILD_ID,
      ifcImageDigest: FIXTURE_IFC_IMAGE_DIGEST,
      analysisProvenance: ANALYSIS_PROVENANCE,
      expectedAnalysis: EXPECTED_ANALYSIS,
      expectedSource: {
        checksum: createHash("sha256").update(source).digest("hex"),
        sizeBytes: source.byteLength,
      },
    });
    const qualityBytes = artifactSet.files.get("quality-report.json");
    expect(qualityBytes).toBeDefined();
    const quality = JSON.parse(
      new TextDecoder().decode(qualityBytes),
    ) as Record<string, unknown>;

    expect(quality).toMatchObject({
      status: "PASS",
      fragmentsGeometryComplete: true,
      ifcOpenShellGeometryComplete: true,
      warnings: ["UNASSIGNED_SPATIAL_COMPONENTS"],
      relations: {
        spatiallyAssignedPickableComponents: 0,
        unassignedPickableComponents: 1,
        assignmentComplete: false,
      },
    });
  }, 30_000);
});
