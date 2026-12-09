import { mountViewer } from './viewer-engine.mjs';

const workerFile = 'fragments-worker.mjs';

/** The host supplies a trusted bootstrap. Rendering and the Worker come from this build. */
export function mountUnifiedViewer(options = {}) {
  return mountViewer({ ...options, workerPath: new URL(workerFile, import.meta.url).href });
}
