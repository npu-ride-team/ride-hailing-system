import { fileURLToPath, URL } from 'node:url';
import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import { proxyTable } from '../vite.proxy';

// 代理明确列出的联调页面和依赖。登录、支付和 SPA 共用同一标签页的会话。
const proxy = proxyTable();
for (const file of [
  'login.html',
  'login.js',
  'ui.js',
  'account-fields.js',
  'app.css',
  'xian.webp',
  'portal.css',
  'portal.js',
  'orders.html',
  'driver-review.js',
  'finance.html',
  'finance.css',
  'finance.js',
  'history.html',
  'history.js',
  'history.css',
  'trip-card.js',
  'journey.html',
  'journey.css',
  'journey.js',
  'journey-chat.js',
  'journey-live.js',
  'journey-aftercare.js',
  'journey-aftercare.css',
  'journey-intervention.js',
  'journey-intervention.css',
  'pricing.html',
  'pricing.js',
  'pricing.css',
  'desk.js',
  'desk.css',
  'vehicles.html',
  'vehicles.js',
  'directory.js',
  'directory.css',
  'account.html',
  'account.js',
  'account.css',
]) {
  proxy['/' + file] = proxy['/api'];
}

/** 乘客端（:5173）。C 负责地图选点/路线/车辆跟踪；下单与支付页面由 A/D 挂载。 */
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
      { find: '@rh/map', replacement: fileURLToPath(new URL('../packages/map/src/index.ts', import.meta.url)) },
      {
        find: '@rh/ui-mobile',
        replacement: fileURLToPath(new URL('../packages/ui-mobile/src/index.ts', import.meta.url)),
      },
      { find: '@', replacement: fileURLToPath(new URL('./src', import.meta.url)) },
    ],
  },
  server: {
    port: 5173,
    host: true,
    proxy,
  },
});
