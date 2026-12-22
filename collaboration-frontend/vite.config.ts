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
      target: 'es2022',
      manifest: true,
      rollupOptions: {
        input: {
          app: fileURLToPath(new URL('./index.html', import.meta.url)),
          bimViewer: fileURLToPath(new URL('./bim-viewer.html', import.meta.url)),
          publicBimViewer: fileURLToPath(new URL('./public-bim-viewer.html', import.meta.url))
        }
      }
    },
    resolve: {
      alias: [
        { find: '@', replacement: fileURLToPath(new URL('./src', import.meta.url)) },
        {
          find: /^@zhuoyu\/file-manager-ui\/content-safety$/,
          replacement: fileURLToPath(new URL('../packages/file-manager-ui/src/content-safety.ts', import.meta.url))
        },
        {
          find: /^@zhuoyu\/platform-contracts$/,
          replacement: fileURLToPath(new URL('../packages/platform-contracts/src/index.ts', import.meta.url))
        }
      ]
    },
    server: {
      host: environment.VITE_DEV_HOST || '127.0.0.1',
      port: 15174,
      strictPort: true,
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true,
          timeout: 600_000,
          proxyTimeout: 600_000,
          configure(proxy) {
            proxy.on('proxyReq', (proxyReq) => {
              proxyReq.setHeader('Origin', collaborationOrigin);
              const cookie = proxyReq.getHeader('cookie');
              if (typeof cookie === 'string' && cookie.includes('zhuoyu-bim-preview=')) {
                proxyReq.setHeader(
                  'cookie',
                  cookie.replace(/(^|;\s*)zhuoyu-bim-preview=/g, '$1__Host-zhuoyu-bim-preview=')
                );
              }
            });
            proxy.on('proxyRes', (proxyRes) => {
              const setCookie = proxyRes.headers['set-cookie'];
              if (Array.isArray(setCookie)) {
                proxyRes.headers['set-cookie'] = setCookie.map((cookie) =>
                  cookie
                    .replace(/;\s*Secure\b/gi, '')
                    .replace(/^__Host-zhuoyu-bim-preview=/, 'zhuoyu-bim-preview=')
                );
              }
            });
          }
        }
      }
    }
  };
});
