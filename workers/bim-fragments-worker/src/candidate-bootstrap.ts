#!/usr/bin/env node

import { pathToFileURL } from "node:url";

interface CandidateCliModule {
  executeCandidateCli(
    argv: readonly string[],
    writeStdout?: (output: string) => unknown,
  ): Promise<0 | 1 | 2>;
}

type CandidateCliLoader = () => Promise<CandidateCliModule>;

const SAFE_INITIALIZATION_FAILURE = Object.freeze({
  status: "FAILED",
  errorCode: "WORKER_FAILED",
  message: "Fragments 候选生成失败",
});

export async function executeCandidateBootstrap(
  argv: readonly string[],
  writeStdout: (output: string) => unknown = (output) =>
    process.stdout.write(output),
  loadCli: CandidateCliLoader = async () => import("./cli.js"),
): Promise<0 | 1 | 2> {
  try {
    const candidateCli = await loadCli();
    return await candidateCli.executeCandidateCli(argv, writeStdout);
  } catch {
    writeStdout(`${JSON.stringify(SAFE_INITIALIZATION_FAILURE)}\n`);
    return 1;
  }
}

if (
  process.argv[1] !== undefined
  && import.meta.url === pathToFileURL(process.argv[1]).href
) {
  executeCandidateBootstrap(process.argv.slice(2)).then(
    (exitCode) => {
      process.exitCode = exitCode;
    },
    () => {
      process.exitCode = 1;
    },
  );
}
