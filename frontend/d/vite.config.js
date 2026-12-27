import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';
import vue from '@vitejs/plugin-vue';

const gateway = process.env.D_GATEWAY_URL || 'http://127.0.0.1:8080';
export default defineConfig({
  base: './',
  plugins: [vue()],
  resolve: { dedupe: ['vue'] },
  server: {
    host: '127.0.0.1',
    proxy: {
      '/pricing': gateway,
      '/payment': gateway,
      '/api/session': gateway,
    },
  },
  test: {
    environment: 'jsdom',
    restoreMocks: true,
    // 独立安装资金端时，司机收款测试直接使用共享源码，HTTP 和提示组件由测试替换。
    alias: {
      '@rh/api': fileURLToPath(new URL('../packages/api/src/errors.ts', import.meta.url)),
      '@rh/tokens': fileURLToPath(new URL('../packages/tokens/src/index.ts', import.meta.url)),
      '@rh/map': fileURLToPath(new URL('../packages/map/src/index.ts', import.meta.url)),
      '@rh/ui-mobile': fileURLToPath(new URL('../packages/ui-mobile/src/index.ts', import.meta.url)),
      'vue-router': fileURLToPath(new URL('./tests/vue-router-stub.mjs', import.meta.url)),
    },
  },
});
