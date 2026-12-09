import { build } from 'vite';
import { copyFile, lstat } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const output = process.argv[2];
const extra=process.argv.slice(3);
if(extra.length && (extra.length!==2 || extra[0]!=='--title' || !extra[1].trim() || extra[1].length>256 || /[\u0000-\u001f\u007f]/.test(extra[1])))throw new Error('Optional --title requires a bounded plain title');
const title=extra[1]?.trim(),escape=value=>value.replace(/[&<>"']/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
if (!output || !path.isAbsolute(output)) throw new Error('Provide a new absolute output directory');
try { await lstat(output); throw new Error('Output already exists; use a new directory to preserve running previews'); }
catch (error) { if (error.code !== 'ENOENT') throw error; }
const packageRoot = fileURLToPath(new URL('../', import.meta.url));
await build({ configFile: false, base: './', root: path.join(packageRoot, 'review-candidate'),
  plugins:title?[{name:'viewer-preview-title',transformIndexHtml:html=>html.replace(/<title>[^<]*<\/title>/,`<title>${escape(title)}</title>`)}]:[],
  resolve: { alias: [
    { find: /^three$/, replacement: path.join(packageRoot, 'node_modules/three/build/three.module.js') },
    { find: /^three\/(.*)$/, replacement: path.join(packageRoot, 'node_modules/three/') + '$1' },
    { find: /^@thatopen\/fragments$/, replacement: path.join(packageRoot, 'node_modules/@thatopen/fragments/dist/index.mjs') },
  ] }, build: { target: 'es2022', outDir: output, emptyOutDir: false } });
await copyFile(path.join(packageRoot, 'node_modules/@thatopen/fragments/dist/Worker/worker.mjs'), path.join(output, 'fragments-worker.mjs'));
