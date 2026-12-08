#!/usr/bin/env node

import { createHash } from "node:crypto";
import { lstat } from "node:fs/promises";
import { pathToFileURL } from "node:url";

import {
  buildCandidateArtifactSet,
  CANDIDATE_BUDGETS,
} from "./candidate-pipeline.js";
import { publishCandidateArtifactSet } from "./candidate-publisher.js";
import {
  IfcOpenShellEvidenceIntegrityError,
  loadIfcOpenShellEvidence,
} from "./evidence-loader.js";
import { readRegularFileNoFollow } from "./safe-file-reader.js";

interface CandidateCliArguments {
  inputPath: string;
  evidenceDirectory: string;
  outputDirectory: string;
  workerBuildId: string;
  ifcImageDigest: string;
  modelId: string;
  propertiesEncoding?: "COMPACT_SORTED_V1";
}

export interface CandidateCliResult {
  manifestPath: string;
  publicationState: "CANDIDATE_UNBOUND";
  readyForBimView: false;
}

export type CandidateCliFailureCode =
  | "WORKER_INPUT_REJECTED"
  | "CANDIDATE_INTEGRITY_REJECTED"
  | "CANDIDATE_OUTPUT_REJECTED"
  | "WORKER_FAILED";

interface CandidateCliFailureContract {
  exitCode: 1 | 2;
  message: string;
}

const CANDIDATE_CLI_FAILURES = Object.freeze({
  WORKER_INPUT_REJECTED: {
    exitCode: 2,
    message: "Fragments 候选任务输入不符合安全约束",
  },
  CANDIDATE_INTEGRITY_REJECTED: {
    exitCode: 2,
    message: "Fragments 候选未通过完整性校验",
  },
  CANDIDATE_OUTPUT_REJECTED: {
    exitCode: 2,
    message: "Fragments 候选输出未通过发布校验",
  },
  WORKER_FAILED: {
    exitCode: 1,
    message: "Fragments 候选生成失败",
  },
} satisfies Record<CandidateCliFailureCode, CandidateCliFailureContract>);

export class CandidateCliFailure extends Error {
  readonly errorCode: CandidateCliFailureCode;
  readonly exitCode: 1 | 2;

  constructor(errorCode: CandidateCliFailureCode) {
    const contract = CANDIDATE_CLI_FAILURES[errorCode];
    super(contract.message);
    this.name = "CandidateCliFailure";
    this.errorCode = errorCode;
    this.exitCode = contract.exitCode;
  }
}

const ARGUMENT_NAMES: ReadonlyMap<string, keyof CandidateCliArguments> = new Map([
  ["--input", "inputPath"],
  ["--evidence", "evidenceDirectory"],
  ["--output", "outputDirectory"],
  ["--worker-build-id", "workerBuildId"],
  ["--ifc-image-digest", "ifcImageDigest"],
  ["--model-id", "modelId"],
  ["--properties-encoding", "propertiesEncoding"],
] as const);

function parseArguments(argv: readonly string[]): CandidateCliArguments {
  const values = new Map<string, string>();
  for (let index = 0; index < argv.length; index += 2) {
    const name = argv[index];
    const value = argv[index + 1];
    const target = name === undefined ? undefined : ARGUMENT_NAMES.get(name);
    if (
      target === undefined
      || value === undefined
      || value.length === 0
      || /[\u0000-\u001f\u007f]/.test(value)
      || values.has(target)
    ) {
      throw new CandidateCliFailure("WORKER_INPUT_REJECTED");
    }
    values.set(target, value);
  }
  const inputPath = values.get("inputPath");
  const evidenceDirectory = values.get("evidenceDirectory");
  const outputDirectory = values.get("outputDirectory");
  const workerBuildId = values.get("workerBuildId");
  const ifcImageDigest = values.get("ifcImageDigest");
  const modelId = values.get("modelId");
  const propertiesEncoding = values.get("propertiesEncoding");
  if (
    inputPath === undefined
    || evidenceDirectory === undefined
    || outputDirectory === undefined
    || workerBuildId === undefined
    || !/^sha256:[0-9a-f]{64}$/.test(workerBuildId)
    || ifcImageDigest === undefined
    || !/^sha256:[0-9a-f]{64}$/.test(ifcImageDigest)
    || modelId === undefined
    || modelId.trim().length === 0
    || modelId.length > 160
    || (propertiesEncoding !== undefined && propertiesEncoding !== "compact")
  ) {
    throw new CandidateCliFailure("WORKER_INPUT_REJECTED");
  }
  return {
    inputPath,
    evidenceDirectory,
    outputDirectory,
    workerBuildId,
    ifcImageDigest,
    modelId,
    ...(propertiesEncoding === "compact"
      ? { propertiesEncoding: "COMPACT_SORTED_V1" as const }
      : {}),
  };
}

async function readPrivateIfcSnapshot(path: string): Promise<Uint8Array> {
  return readRegularFileNoFollow(path, {
    label: "IFC snapshot",
    maxBytes: CANDIDATE_BUDGETS.maxSourceBytes,
  });
}

function errorCode(error: unknown): string | undefined {
  return error instanceof Error && "code" in error
    ? String(error.code)
    : undefined;
}

function assertSourceMatchesEvidence(
  source: Uint8Array,
  expectedSource: { checksum: string; sizeBytes: number },
): void {
  const checksum = createHash("sha256").update(source).digest("hex");
  if (
    expectedSource.sizeBytes !== source.byteLength
    || expectedSource.checksum.toLowerCase() !== checksum
  ) {
    throw new CandidateCliFailure("CANDIDATE_INTEGRITY_REJECTED");
  }
}

async function assertOutputDoesNotExist(path: string): Promise<void> {
  try {
    await lstat(path);
  } catch (error) {
    if (errorCode(error) === "ENOENT") return;
    throw error;
  }
  throw new CandidateCliFailure("CANDIDATE_OUTPUT_REJECTED");
}

export async function runCandidateCli(
  argv: readonly string[],
): Promise<CandidateCliResult> {
  const argumentsValue = parseArguments(argv);
  const source = await readPrivateIfcSnapshot(argumentsValue.inputPath);
  const evidence = await loadIfcOpenShellEvidence(
    argumentsValue.evidenceDirectory,
  );
  assertSourceMatchesEvidence(source, evidence.expectedSource);
  await assertOutputDoesNotExist(argumentsValue.outputDirectory);
  const artifactSet = await buildCandidateArtifactSet({
    source,
    modelId: argumentsValue.modelId,
    workerBuildId: argumentsValue.workerBuildId,
    ifcImageDigest: argumentsValue.ifcImageDigest,
    ...(argumentsValue.propertiesEncoding === undefined
      ? {}
      : { propertiesEncoding: argumentsValue.propertiesEncoding }),
    ...evidence,
  });
  const manifestPath = await publishCandidateArtifactSet(
    artifactSet,
    argumentsValue.outputDirectory,
  );
  return {
    manifestPath,
    publicationState: "CANDIDATE_UNBOUND",
    readyForBimView: false,
  };
}

function normalizedFailure(error: unknown): CandidateCliFailure {
  if (error instanceof CandidateCliFailure) return error;
  if (error instanceof IfcOpenShellEvidenceIntegrityError) {
    return new CandidateCliFailure(error.errorCode);
  }
  return new CandidateCliFailure("WORKER_FAILED");
}

export async function executeCandidateCli(
  argv: readonly string[],
  writeStdout: (output: string) => unknown = (output) =>
    process.stdout.write(output),
  runner: (argumentsValue: readonly string[]) => Promise<CandidateCliResult> =
    runCandidateCli,
): Promise<0 | 1 | 2> {
  try {
    const result = await runner(argv);
    writeStdout(`${JSON.stringify(result)}\n`);
    return 0;
  } catch (error) {
    const failure = normalizedFailure(error);
    writeStdout(`${JSON.stringify({
      status: "FAILED",
      errorCode: failure.errorCode,
      message: failure.message,
    })}\n`);
    return failure.exitCode;
  }
}

if (
  process.argv[1] !== undefined
  && import.meta.url === pathToFileURL(process.argv[1]).href
) {
  executeCandidateCli(process.argv.slice(2)).then(
    (exitCode) => {
      process.exitCode = exitCode;
    },
    () => {
      process.exitCode = 1;
    },
  );
}
