import { sha256 } from '@noble/hashes/sha2.js';

const workerSha256 = 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b';
const anchor = `  checkMaterialExists(material, ids) {
    if (material.preserveOriginalMaterial) {
      return false;
    }`;
const replacement = `  checkMaterialExists(material, ids) {
    if (material.preserveOriginalMaterial) {
      const ancestors = new Set();
      const stable = value => {
        const type = typeof value;
        if (type === "function" || type === "symbol") throw new TypeError("Unsupported material definition");
        if (value === null || type !== "object") {
          if (type === "number") return "number:" + (Object.is(value, -0) ? "-0" : String(value));
          if (type === "bigint") return "bigint:" + String(value);
          return type + ":" + JSON.stringify(value);
        }
        const array = Array.isArray(value);
        if ((!array && Object.prototype.toString.call(value) !== "[object Object]") || ancestors.has(value)) {
          throw new TypeError("Unsupported material definition");
        }
        ancestors.add(value);
        const body = Object.keys(value).sort().map(key => JSON.stringify(key) + ":" + stable(value[key])).join(",");
        ancestors.delete(value);
        return (array ? "array:" + value.length : "object") + ":{" + body + "}";
      };
      let key;
      try { key = stable(material); } catch { return false; }
      const cache = this.__viewerPreservedMaterialIds ??= new Map();
      if (cache.has(key)) { ids.push(cache.get(key)); return true; }
      // The pinned synchronous caller immediately pushes this missing definition.
      cache.set(key, this._list.length);
      return false;
    }`;

/** Startup-only compatibility for one pinned browser SDK Worker; source files stay unchanged. */
export async function prepareViewerWorkerBlob(blob) {
  const bytes = new Uint8Array(await blob.arrayBuffer());
  const sourceSha256 = Array.from(sha256(bytes), byte => byte.toString(16).padStart(2, '0')).join('');
  if (sourceSha256 !== workerSha256) return { blob, status: 'UNPATCHED_UNKNOWN_WORKER', sourceSha256 };
  const source = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  const start = source.indexOf(anchor);
  if (start < 0 || start !== source.lastIndexOf(anchor)) throw new Error('Pinned Viewer Worker compatibility anchor mismatch');
  return {
    blob: new Blob([source.replace(anchor, replacement)], { type: blob.type }),
    status: 'PATCHED_PRESERVE_ORIGINAL_MATERIAL_CACHE', sourceSha256,
  };
}
