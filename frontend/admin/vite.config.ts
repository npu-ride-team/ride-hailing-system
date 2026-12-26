import { fileURLToPath, URL } from 'node:url';
import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import { proxyTable } from '../vite.proxy';

/** 管理端（:9528）。C 只提供公共布局与派单监控页；其余页面由 A/B/D 在 features/ 下挂载。 */
export default defineConfig({
  // 三端共用 frontend/.env.local（高德 Key 等）；workspace 下 Vite 默认只从子目录读 .env，需显式指向根目录
  envDir: fileURLToPath(new URL('..', import.meta.url)),
  plugins: [vue()],
  resolve: {
    alias: [
      {
        find: '@rh/tokens/tokens.css',
        replacement: fileURLToPath(new URL('../packages/tokens/src/tokens.css', import.meta.url)),
      },
      { find: '@rh/tokens', replacement: fileURLToPath(new URL('../packages/tokens/src/index.ts', import.meta.url)) },
      { find: '@rh/api', replacement: fileURLToPath(new URL('../packages/api/src/index.ts', import.meta.url)) },
      { find: '@', replacement: fileURLToPath(new URL('./src', import.meta.url)) },
    ],
  },
  server: {
    port: 9528,
    host: true,
    proxy: proxyTable(),
  },
});
