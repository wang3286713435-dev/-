import { describe, expect, it, vi } from "vitest";

import { executeCandidateBootstrap } from "../src/candidate-bootstrap.js";

describe("candidate CLI bootstrap", () => {
  it("sanitizes a module initialization failure before the worker CLI loads", async () => {
    const output: string[] = [];
    const exitCode = await executeCandidateBootstrap(
      ["--input", "/private/source.ifc"],
      (value) => output.push(value),
      async () => {
        throw new Error("secret module path /app/dist/src/candidate-pipeline.js");
      },
    );

    expect(exitCode).toBe(1);
    expect(output).toHaveLength(1);
    expect(JSON.parse(output[0] ?? "{}")).toEqual({
      status: "FAILED",
      errorCode: "WORKER_FAILED",
      message: "Fragments 候选生成失败",
    });
    expect(output[0]).not.toContain("secret");
    expect(output[0]).not.toContain("/app/");
  });

  it("delegates to the loaded candidate CLI without changing its exit code", async () => {
    const executeCandidateCli = vi.fn().mockResolvedValue(2);

    await expect(executeCandidateBootstrap(
      ["--input", "source.ifc"],
      vi.fn(),
      async () => ({ executeCandidateCli }),
    )).resolves.toBe(2);

    expect(executeCandidateCli).toHaveBeenCalledWith(
      ["--input", "source.ifc"],
      expect.any(Function),
    );
  });
});
