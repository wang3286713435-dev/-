import { describe, expect, it } from "vitest";

import { assertSafeArtifactPath } from "../src/path-safety.js";

describe("assertSafeArtifactPath", () => {
  it("rejects traversal, absolute paths, URLs, and nested paths", () => {
    const unsafe = [
      "../model.frag",
      "/tmp/model.frag",
      "https://storage.example/model.frag",
      "nested/model.frag",
      "nested\\model.frag",
    ];

    for (const candidate of unsafe) {
      expect(() => assertSafeArtifactPath(candidate)).toThrow(
        "unsafe artifact path",
      );
    }
  });
});
