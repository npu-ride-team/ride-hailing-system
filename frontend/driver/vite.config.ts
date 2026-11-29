import { fileURLToPath, URL } from 'node:url';
import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import { proxyTable } from '../vite.proxy';

/** 司机端（:5174）。代理表与另外两端共用 frontend/vite.proxy.ts。 */
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: [
      { find: '@rh/tokens/tokens.css', replacement: fileURLToPath(new URL('../packages/tokens/src/tokens.css', import.meta.url)) },
      { find: '@rh/tokens', replacement: fileURLToPath(new URL('../packages/tokens/src/index.ts', import.meta.url)) },
      { find: '@rh/api', replacement: fileURLToPath(new URL('../packages/api/src/index.ts', import.meta.url)) },
      { find: '@rh/map', replacement: fileURLToPath(new URL('../packages/map/src/index.ts', import.meta.url)) },
      { find: '@rh/ui-mobile', replacement: fileURLToPath(new URL('../packages/ui-mobile/src/index.ts', import.meta.url)) },
      { find: '@', replacement: fileURLToPath(new URL('./src', import.meta.url)) },
    ],
  },
  server: {
    port: 5174,
    host: true,
    proxy: proxyTable(),
  },
  build: {
    target: 'es2020',
    chunkSizeWarningLimit: 900,
  },
});
