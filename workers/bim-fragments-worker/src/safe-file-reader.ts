import { constants } from "node:fs";
import { open } from "node:fs/promises";

export interface SafeFileReadOptions {
  label: string;
  maxBytes: number;
  afterOpen?: () => void | Promise<void>;
}

export class SafeFileIntegrityError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SafeFileIntegrityError";
  }
}

function errorCode(error: unknown): string | undefined {
  return error instanceof Error && "code" in error
    ? String(error.code)
    : undefined;
}

export async function readRegularFileNoFollow(
  path: string,
  options: SafeFileReadOptions,
): Promise<Uint8Array> {
  let file;
  try {
    file = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW);
  } catch (error) {
    if (errorCode(error) === "ELOOP") {
      throw new SafeFileIntegrityError(
        `${options.label} refused symbolic link`,
      );
    }
    throw error;
  }

  try {
    const before = await file.stat();
    if (
      !before.isFile()
      || before.size <= 0
      || before.size > options.maxBytes
    ) {
      throw new SafeFileIntegrityError(
        `${options.label} violates its file or size budget`,
      );
    }
    await options.afterOpen?.();
    const content = await file.readFile();
    const after = await file.stat();
    if (
      before.dev !== after.dev
      || before.ino !== after.ino
      || before.size !== after.size
      || content.byteLength !== after.size
    ) {
      throw new SafeFileIntegrityError(
        `${options.label} changed while it was being read`,
      );
    }
    let currentPathFile;
    try {
      currentPathFile = await open(
        path,
        constants.O_RDONLY | constants.O_NOFOLLOW,
      );
      const currentPath = await currentPathFile.stat();
      if (
        before.dev !== currentPath.dev
        || before.ino !== currentPath.ino
        || before.size !== currentPath.size
      ) {
        throw new SafeFileIntegrityError(
          `${options.label} path identity changed`,
        );
      }
    } catch (error) {
      if (
        errorCode(error) === "ELOOP"
        || errorCode(error) === "ENOENT"
      ) {
        throw new SafeFileIntegrityError(
          `${options.label} path identity changed`,
        );
      }
      throw error;
    } finally {
      await currentPathFile?.close();
    }
    return content;
  } finally {
    await file.close();
  }
}
