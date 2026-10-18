import {
  mkdtemp,
  rename,
  symlink,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { describe, expect, it } from "vitest";

import { readRegularFileNoFollow } from "../src/safe-file-reader.js";

describe("readRegularFileNoFollow", () => {
  it("rejects a symbolic-link input instead of following it", async () => {
    const directory = await mkdtemp(join(tmpdir(), "bim-lw-safe-read-"));
    const target = join(directory, "target.ifc");
    const link = join(directory, "input.ifc");
    await writeFile(target, "private-ifc");
    await symlink(target, link);

    await expect(
      readRegularFileNoFollow(link, {
        label: "IFC snapshot",
        maxBytes: 1024,
      }),
    ).rejects.toThrow("refused symbolic link");
  });

  it("rejects a path replacement after the private file descriptor opens", async () => {
    const directory = await mkdtemp(join(tmpdir(), "bim-lw-safe-swap-"));
    const input = join(directory, "input.ifc");
    const original = join(directory, "original.ifc");
    const replacement = join(directory, "replacement.ifc");
    await writeFile(input, "verified-original");
    await writeFile(replacement, "malicious-replacement");

    await expect(
      readRegularFileNoFollow(input, {
        label: "IFC snapshot",
        maxBytes: 1024,
        afterOpen: async () => {
          await rename(input, original);
          await rename(replacement, input);
        },
      }),
    ).rejects.toThrow("path identity changed");
  });
});
