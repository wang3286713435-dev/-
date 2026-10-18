import { dirname, sep } from "node:path";
import { createRequire } from "node:module";

import { IfcImporter } from "@thatopen/fragments";

const require = createRequire(import.meta.url);

export interface FragmentsConversionOptions {
  modelId: string;
}

function bundledWebIfcDirectory(): string {
  const wasmPath = require.resolve("web-ifc/web-ifc-node.wasm");
  return `${dirname(wasmPath)}${sep}`;
}

export async function convertIfcToFragments(
  ifcBytes: Uint8Array,
  options: FragmentsConversionOptions,
): Promise<Uint8Array> {
  if (ifcBytes.byteLength === 0) {
    throw new Error("IFC snapshot is empty");
  }
  if (options.modelId.trim().length === 0) {
    throw new Error("modelId is required");
  }

  const importer = new IfcImporter();
  importer.wasm = {
    path: bundledWebIfcDirectory(),
    absolute: true,
  };
  importer.includeUniqueAttributes = true;
  importer.includeRelationNames = true;

  return importer.process({
    bytes: ifcBytes,
    id: options.modelId,
    raw: false,
  });
}
