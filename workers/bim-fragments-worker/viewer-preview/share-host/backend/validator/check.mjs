import { readFileSync } from 'node:fs';
import { validateViewpointSnapshot } from './viewer-viewpoint-state.mjs';
try {
  validateViewpointSnapshot(JSON.parse(readFileSync(0, 'utf8')));
} catch {
  process.exitCode = 1;
}
