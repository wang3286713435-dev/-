import { createHash } from "node:crypto";
import {
  lstat,
  mkdir,
  mkdtemp,
  rename,
  rm,
  rmdir,
  writeFile,
} from "node:fs/promises";
import { basename, dirname, join } from "node:path";

import {
  jsonBytes,
  type ArtifactSlot,
  type CandidateArtifactSet,
} from "./candidate-pipeline.js";
import { assertSafeArtifactPath } from "./path-safety.js";

const FIXED_ARTIFACT_CONTRACT = Object.freeze({
  FRAGMENTS_MODEL: {
    path: "model.frag",
    mimeType: "application/vnd.zhuoyu.bim.fragments",
  },
  PROPERTIES: { path: "properties.json", mimeType: "application/json" },
  RELATIONS: { path: "relations.json", mimeType: "application/json" },
  COMPONENT_INDEX: {
    path: "component-index.json",
    mimeType: "application/json",
  },
  MODEL_METADATA: {
    path: "model-metadata.json",
    mimeType: "application/json",
  },
  QUALITY_REPORT: {
    path: "quality-report.json",
    mimeType: "application/json",
  },
  THUMBNAIL_IMAGE: { path: "thumbnail.png", mimeType: "image/png" },
  PREVIEW_IMAGE: { path: "preview.png", mimeType: "image/png" },
} satisfies Record<ArtifactSlot, { path: string; mimeType: string }>);

function checksum(content: Uint8Array): string {
  return createHash("sha256").update(content).digest("hex");
}

async function pathExists(path: string): Promise<boolean> {
  try {
    await lstat(path);
    return true;
  } catch (error) {
    if (
      error instanceof Error
      && "code" in error
      && error.code === "ENOENT"
    ) {
      return false;
    }
    throw error;
  }
}

function assertPublishableCandidate(artifactSet: CandidateArtifactSet): void {
  const { manifest, files } = artifactSet;
  if (
    manifest.publicationState !== "CANDIDATE_UNBOUND"
    || manifest.readyForBimView
    || manifest.binding.state !== "UNBOUND_CANDIDATE"
    || manifest.binding.revisionId !== null
    || manifest.binding.artifactSetId !== null
  ) {
    throw new Error("only an unbound candidate artifact set can be published");
  }
  if (manifest.artifacts.length !== files.size) {
    throw new Error("candidate artifact manifest and files do not match");
  }

  const seenPaths = new Set<string>();
  const seenSlots = new Set<ArtifactSlot>();
  for (const artifact of manifest.artifacts) {
    assertSafeArtifactPath(artifact.path);
    const expected = FIXED_ARTIFACT_CONTRACT[artifact.slot];
    if (
      expected.path !== artifact.path
      || expected.mimeType !== artifact.mimeType
      || seenSlots.has(artifact.slot)
    ) {
      throw new Error(
        `candidate violates the fixed artifact contract: ${artifact.slot}`,
      );
    }
    if (seenPaths.has(artifact.path)) {
      throw new Error(
        `candidate violates the fixed artifact contract: ${artifact.path}`,
      );
    }
    seenSlots.add(artifact.slot);
    seenPaths.add(artifact.path);
    const content = files.get(artifact.path);
    if (
      content === undefined
      || content.byteLength !== artifact.sizeBytes
      || checksum(content) !== artifact.checksum
    ) {
      throw new Error(`artifact verification failed: ${artifact.path}`);
    }
  }
  if (seenSlots.size !== Object.keys(FIXED_ARTIFACT_CONTRACT).length) {
    throw new Error("candidate violates the fixed artifact contract");
  }
}

export async function publishCandidateArtifactSet(
  artifactSet: CandidateArtifactSet,
  outputDirectory: string,
): Promise<string> {
  assertPublishableCandidate(artifactSet);
  if (await pathExists(outputDirectory)) {
    throw new Error(`candidate output already exists: ${outputDirectory}`);
  }

  const parentDirectory = dirname(outputDirectory);
  const outputName = basename(outputDirectory);
  const lockDirectory = join(parentDirectory, `.${outputName}.publish-lock`);
  await mkdir(lockDirectory);

  let stagingDirectory: string | null = null;
  try {
    if (await pathExists(outputDirectory)) {
      throw new Error(`candidate output already exists: ${outputDirectory}`);
    }
    stagingDirectory = await mkdtemp(
      join(parentDirectory, `.${outputName}.staging-`),
    );
    for (const artifact of artifactSet.manifest.artifacts) {
      const content = artifactSet.files.get(artifact.path);
      if (content === undefined) {
        throw new Error(`missing artifact content: ${artifact.path}`);
      }
      await writeFile(join(stagingDirectory, artifact.path), content, {
        flag: "wx",
      });
    }
    await writeFile(
      join(stagingDirectory, "manifest.json"),
      jsonBytes(artifactSet.manifest),
      { flag: "wx" },
    );
    await rename(stagingDirectory, outputDirectory);
    stagingDirectory = null;
    return join(outputDirectory, "manifest.json");
  } finally {
    if (stagingDirectory !== null) {
      await rm(stagingDirectory, { recursive: true, force: true });
    }
    await rmdir(lockDirectory).catch(() => undefined);
  }
}
