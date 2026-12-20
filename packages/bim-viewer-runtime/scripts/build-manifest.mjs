import { createHash } from 'node:crypto';

export const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');
export const entry = 'viewer-core.mjs';
export const worker = 'fragments-worker.mjs';
export const channel = 'bootstrap-channel.mjs';

export function describeSharedBuild(files, runtimeVersion) {
  const paths = [...files.keys()].sort();
  const styles = paths.filter((path) => path.endsWith('.css'));
  if (![entry, worker, channel].every((path) => files.has(path)) || styles.length !== 1
    || paths.some((path) => !/^(?:assets\/)?[A-Za-z0-9][A-Za-z0-9._-]*\.(?:m?js|css)$/.test(path))) {
    throw new Error('Unified Viewer asset tree does not match its expected shape');
  }
  const assets = paths.map((path) => {
    const bytes = files.get(path);
    if (!bytes.length) throw new Error(`Empty Viewer asset: ${path}`);
    return { path, sizeBytes: bytes.length, sha256: sha256(bytes) };
  });
  const treeSha256 = sha256(JSON.stringify(
    assets.map(({ path, sizeBytes, sha256: digest }) => [path, sizeBytes, digest]),
  ));
  return {
    schemaVersion: 'unified-viewer-build/1',
    runtimeVersion,
    buildId: `viewer-${runtimeVersion}-${treeSha256.slice(0, 16)}`,
    entry: {
      module: entry,
      stylesheet: styles[0],
      fragmentsWorker: worker,
      bootstrapChannel: channel,
    },
    treeSha256,
    assets,
  };
}
