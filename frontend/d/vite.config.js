import { defineConfig } from 'vitest/config';
import vue from '@vitejs/plugin-vue';

const gateway = process.env.D_GATEWAY_URL || 'http://127.0.0.1:8080';
export default defineConfig({
  base: './',
  plugins: [vue()],
  server: {
    host: '127.0.0.1',
    proxy: {
      '/pricing': gateway,
      '/payment': gateway,
      '/api/session': gateway,
    },
  },
  test: { environment: 'jsdom', restoreMocks: true },
});
