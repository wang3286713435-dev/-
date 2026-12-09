import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';

export default defineConfig({
  resolve: {
    alias: [
      { find: /^three$/, replacement: fileURLToPath(new URL('./node_modules/three/build/three.module.js', import.meta.url)) },
      { find: /^three\/(.*)$/, replacement: fileURLToPath(new URL('./node_modules/three/', import.meta.url)) + '$1' },
      { find: /^@thatopen\/fragments$/, replacement: fileURLToPath(new URL('./node_modules/@thatopen/fragments/dist/index.mjs', import.meta.url)) },
    ],
  },
  build: { target: 'es2022', outDir: 'dist', emptyOutDir: true },
});
