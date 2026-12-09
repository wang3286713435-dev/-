import { defineConfig, loadEnv } from 'vite';
import vue from '@vitejs/plugin-vue';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const apiProxyTarget = env.VITE_API_PROXY_TARGET || 'http://127.0.0.1:8080';
  const frontendPort = Number(env.VITE_FRONTEND_PORT || 5173);

  return {
    plugins: [vue(), react()],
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
        '@': fileURLToPath(new URL('./src', import.meta.url)),
        '@zhuoyu/file-manager-ui/content-safety': fileURLToPath(
          new URL('../packages/file-manager-ui/src/content-safety.ts', import.meta.url)
        )
      }
    },
    server: {
      port: Number.isFinite(frontendPort) ? frontendPort : 5173,
      strictPort: true,
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true
        },
        '/Tools/output/model': {
          target: apiProxyTarget,
          changeOrigin: true
        }
      }
    }
  };
});
