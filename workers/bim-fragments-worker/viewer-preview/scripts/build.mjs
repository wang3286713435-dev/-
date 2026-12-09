import { build } from 'vite';
import { copyFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('../', import.meta.url));
await build({ root });
await copyFile(new URL('../node_modules/@thatopen/fragments/dist/Worker/worker.mjs', import.meta.url), new URL('../dist/fragments-worker.mjs', import.meta.url));
