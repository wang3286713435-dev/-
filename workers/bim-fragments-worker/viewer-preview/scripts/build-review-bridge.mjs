import {build} from 'vite';
import {lstat} from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
const output=process.argv[2];if(!output||!path.isAbsolute(output))throw new Error('Provide a new absolute bridge output directory');
try{await lstat(output);throw new Error('Bridge output already exists; preserve deployed resources');}catch(error){if(error.code!=='ENOENT')throw error;}
const packageRoot=fileURLToPath(new URL('../',import.meta.url));
await build({configFile:false,base:'/viewer-review-bridge/',root:path.join(packageRoot,'review-bridge'),build:{target:'es2022',outDir:output,emptyOutDir:false}});
