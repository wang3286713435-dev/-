#!/usr/bin/env node

import { pathToFileURL } from "node:url";

import {
  FragmentsProbeError,
  probeFragmentsSnapshot,
  type FragmentsProbeRequest,
  type FragmentsProbeResultV1,
} from "./fragments-probe.js";

type ProbeExecutor = (
  request: FragmentsProbeRequest,
) => Promise<FragmentsProbeResultV1>;

const ARGUMENTS = Object.freeze({
  "--input-root": "inputRoot",
  "--input": "inputPath",
  "--output-root": "outputRoot",
  "--output": "outputPath",
  "--expected-sha256": "expectedSha256",
  "--expected-size": "expectedSizeBytes",
  "--worker-build-id": "workerBuildId",
} as const);

function invalidArguments(): never {
  throw new FragmentsProbeError("FRAGMENTS_PROBE_ARGUMENT_INVALID");
}

export function parseFragmentsProbeArguments(
  argv: readonly string[],
): FragmentsProbeRequest {
  if (argv.length !== Object.keys(ARGUMENTS).length * 2) invalidArguments();
  const values = new Map<keyof FragmentsProbeRequest, string>();
  for (let index = 0; index < argv.length; index += 2) {
    const name = argv[index];
    const value = argv[index + 1];
    const target = name === undefined
      ? undefined
      : ARGUMENTS[name as keyof typeof ARGUMENTS];
    if (
      target === undefined
      || value === undefined
      || value.length === 0
      || values.has(target)
    ) {
      invalidArguments();
    }
    values.set(target, value);
  }
  const expectedSizeText = values.get("expectedSizeBytes");
  if (!expectedSizeText || !/^[1-9][0-9]{0,15}$/.test(expectedSizeText)) {
    invalidArguments();
  }
  const expectedSizeBytes = Number(expectedSizeText);
  if (!Number.isSafeInteger(expectedSizeBytes)) invalidArguments();
  const inputRoot = values.get("inputRoot");
  const inputPath = values.get("inputPath");
  const outputRoot = values.get("outputRoot");
  const outputPath = values.get("outputPath");
  const expectedSha256 = values.get("expectedSha256");
  const workerBuildId = values.get("workerBuildId");
  if (
    inputRoot === undefined
    || inputPath === undefined
    || outputRoot === undefined
    || outputPath === undefined
    || expectedSha256 === undefined
    || workerBuildId === undefined
  ) {
    invalidArguments();
  }
  return {
    inputRoot,
    inputPath,
    outputRoot,
    outputPath,
    expectedSha256,
    expectedSizeBytes,
    workerBuildId,
  };
}

export async function runFragmentsProbeCli(
  argv: readonly string[],
  execute: ProbeExecutor = probeFragmentsSnapshot,
): Promise<FragmentsProbeResultV1> {
  return execute(parseFragmentsProbeArguments(argv));
}

async function main(): Promise<void> {
  await runFragmentsProbeCli(process.argv.slice(2));
}

if (
  process.argv[1] !== undefined
  && import.meta.url === pathToFileURL(process.argv[1]).href
) {
  main().catch((error: unknown) => {
    const errorCode = error instanceof FragmentsProbeError
      ? error.errorCode
      : "FRAGMENTS_PROBE_INTERNAL_ERROR";
    process.stderr.write(`${errorCode}\n`);
    process.exitCode = 1;
  });
}
