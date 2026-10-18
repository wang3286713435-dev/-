import { fileURLToPath, URL } from 'node:url';

import vue from '@vitejs/plugin-vue';
import { defineConfig, loadEnv } from 'vite';

import { requireProductionDataHubRoot } from './src/lib/datahub-link';

export default defineConfig(({ mode }) => {
  const environment = loadEnv(mode, process.cwd(), '');
  const apiProxyTarget = environment.VITE_API_PROXY_TARGET ?? 'http://127.0.0.1:18081';
  const collaborationOrigin = new URL(
    environment.VITE_COLLABORATION_ORIGIN ?? 'http://127.0.0.1:15174'
  ).origin;
  if (mode === 'production') {
    requireProductionDataHubRoot(environment.VITE_DATAHUB_BASE_URL);
  }

  return {
    plugins: [vue()],
    build: {
      rollupOptions: {
        input: {
          app: fileURLToPath(new URL('./index.html', import.meta.url)),
          bimViewer: fileURLToPath(new URL('./bim-viewer.html', import.meta.url))
        }
      }
    },
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url))
      }
    },
    server: {
      host: '127.0.0.1',
      port: 15174,
      strictPort: true,
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true,
          configure(proxy) {
            proxy.on('proxyReq', (proxyReq) => {
              proxyReq.setHeader('Origin', collaborationOrigin);
            });
          }
        }
      }
    }
  };
});
