import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { describe, expect, it } from "vitest";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

describe("Fragments probe OCI image contract", () => {
  const containerfile = readFileSync(resolve(ROOT, "Containerfile"), "utf8");

  it("pins the exact multi-architecture Node base and pnpm release", () => {
    expect(containerfile).toContain(
      "docker/dockerfile:1.7@sha256:a57df69d0ea827fb7266491f2813635de6f17269be881f696fbfdf2d83dda33e",
    );
    expect(containerfile).toContain(
      "node:24.14.1-bookworm-slim@sha256:b506e7321f176aae77317f99d67a24b272c1f09f1d10f1761f2773447d8da26c",
    );
    expect(containerfile).toContain(
      "gcr.io/distroless/cc-debian12:nonroot@sha256:fccdbb0a547c14e23fcf4ce8ad62ca5d43b4faae8d22cd292f490fef9946c96e",
    );
    expect(containerfile).toContain(
      "/usr/local/bin/node /nodejs/bin/node",
    );
    expect(containerfile).toContain("corepack prepare pnpm@10.11.1 --activate");
    expect(containerfile).toContain("pnpm install --frozen-lockfile");
  });

  it("copies only production runtime files into a non-root image", () => {
    expect(containerfile).toContain("pnpm prune --prod");
    expect(containerfile).toContain("COPY --from=build --chown=65532:65532");
    expect(containerfile).toContain("USER 65532:65532");
    expect(containerfile).not.toContain(
      "/app/package.json /app/pnpm-lock.yaml ./",
    );
    expect(containerfile).toContain(
      'ENTRYPOINT ["/nodejs/bin/node"]',
    );
    expect(containerfile).toContain(
      'CMD ["/app/dist/src/fragments-probe-cli.js"]',
    );
    expect(containerfile).toContain(
      "/app/pnpm-lock.yaml ./pnpm-lock.yaml",
    );
    expect(containerfile).not.toContain("/app/src ./src");
    expect(containerfile).not.toMatch(/^\s*ADD\s/im);
    expect(containerfile).not.toMatch(/curl|wget|git clone/i);
  });
});
