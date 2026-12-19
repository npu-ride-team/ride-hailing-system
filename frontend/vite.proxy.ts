import type { ProxyOptions } from 'vite';

/**
 * 三端共用代理：统一后端只有一个入口（默认 :8080）。
 *
 * <p>C 的地图、派单、SSE 与 A/B/D 的订单、计价、资金在同一个进程内，
 * 因此不再按服务拆代理表，也不存在“最长前缀优先”的路由冲突。</p>
 */
const BACKEND = process.env.VITE_API_GATEWAY || 'http://localhost:8080';

function sseAware(): ProxyOptions {
  return {
    target: BACKEND,
    changeOrigin: true,
    configure: (proxy) => {
      proxy.on('proxyRes', (proxyRes) => {
        if (String(proxyRes.headers['content-type'] || '').includes('text/event-stream')) {
          proxyRes.headers['cache-control'] = 'no-cache';
          proxyRes.headers['x-accel-buffering'] = 'no';
          delete proxyRes.headers['content-length'];
        }
      });
    },
  };
}

export function proxyTable(): Record<string, ProxyOptions> {
  const dGateway = process.env.D_GATEWAY_URL;
  const dRoutes: Record<string, ProxyOptions> = {};
  if (process.env.VITE_D_PORTAL === 'true' && dGateway) {
    dRoutes['/d-console/'] = { target: dGateway, rewrite: path => path.replace(/^\/d-console\//, '/') };
    for (const prefix of ['/api/session', '/pricing/', '/payment/']) {
      dRoutes[prefix] = { target: dGateway };
    }
  }
  return {
    ...dRoutes,
    '/api': sseAware(),
    '/dev-api': sseAware(),
    // 仅开发演示的造单入口；禁止进入生产构建的默认部署路径
    '/__mock__': { target: BACKEND, changeOrigin: true },
  };
}
