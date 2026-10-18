import { createHash } from "node:crypto";
import { spawnSync } from "node:child_process";
import { mkdir, mkdtemp, readFile, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it, vi } from "vitest";

import { convertIfcToFragments } from "../src/fragments-converter.js";
import { runFragmentsProbeCli } from "../src/fragments-probe-cli.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

describe("runFragmentsProbeCli", () => {
  it("rejects unknown arguments with one stable error code", async () => {
    const execute = vi.fn();

    await expect(runFragmentsProbeCli([
      "--input-root", "/input",
      "--input", "/input/model.frag",
      "--output-root", "/output",
      "--output", "/output/result.json",
      "--expected-sha256", "0".repeat(64),
      "--expected-size", "100",
      "--worker-build-id", "sha256:" + "a".repeat(64),
      "--object-key", "模型.ifc",
    ], execute)).rejects.toMatchObject({
      errorCode: "FRAGMENTS_PROBE_ARGUMENT_INVALID",
    });
    expect(execute).not.toHaveBeenCalled();
  });

  it("runs the built probe against real Fragments without stdout leakage", async () => {
    const root = await mkdtemp(join(tmpdir(), "bim-lw-built-probe-"));
    const inputRoot = join(root, "input");
    const outputRoot = join(root, "output");
    const inputPath = join(inputRoot, "model.frag");
    const outputPath = join(outputRoot, "result.json");
    await Promise.all([mkdir(inputRoot), mkdir(outputRoot)]);
    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "built-probe-fixture" },
    );
    await writeFile(inputPath, fragments);
    const checksum = createHash("sha256").update(fragments).digest("hex");

    const processResult = spawnSync(process.execPath, [
      join(process.cwd(), "dist", "src", "fragments-probe-cli.js"),
      "--input-root", inputRoot,
      "--input", inputPath,
      "--output-root", outputRoot,
      "--output", outputPath,
      "--expected-sha256", checksum,
      "--expected-size", String(fragments.byteLength),
      "--worker-build-id", "sha256:" + "a".repeat(64),
    ], { encoding: "utf8", timeout: 30_000 });

    expect(processResult.status, processResult.stderr).toBe(0);
    expect(processResult.stdout).toBe("");
    const result = JSON.parse(await readFile(outputPath, "utf8")) as {
      schemaVersion: string;
      input: { sha256: string; sizeBytes: number };
    };
    expect(result).toMatchObject({
      schemaVersion: "bim-lw-fragments-probe/1",
      input: { sha256: checksum, sizeBytes: fragments.byteLength },
    });
  }, 30_000);
});
