import type { ProxyOptions } from 'vite';

/**
 * 三端共用的开发代理表（网关 B 尚未就绪时的临时路由）。
 *
 * 规则：**最长前缀优先** —— 例如 `/api/order/pay` 必须排在 `/api/order` 之前，
 * 否则支付请求会被 A 的服务吞掉。网关就绪后把 `VITE_API_GATEWAY` 设为
 * `http://localhost:8080` 即可一键切换，其余分表自动失效。
 *
 * 这些目标地址按"服务"而不是"成员"划分，与 service-catalog §2 的端口一致。
 */

const GATEWAY = process.env.VITE_API_GATEWAY || '';

function target(name: string, fallback: string): string {
  return GATEWAY || process.env[name] || fallback;
}

export function proxyTable(): Record<string, ProxyOptions> {
  const dispatch = target('VITE_DISPATCH_TARGET', 'http://localhost:8093');
  const map = target('VITE_MAP_TARGET', 'http://localhost:8094');
  const notify = target('VITE_NOTIFY_TARGET', 'http://localhost:8095');
  const mock = target('VITE_MOCK_TARGET', 'http://localhost:18080');

  const table: Record<string, ProxyOptions> = {
    // —— D：支付与计价（必须排在 /api/order 之前）——
    '/api/order/pay': { target: mock, changeOrigin: true },
    '/api/pay': { target: mock, changeOrigin: true },
    '/api/wallet': { target: mock, changeOrigin: true },
    '/api/cities': { target: mock, changeOrigin: true },
    '/api/forecast-price': { target: mock, changeOrigin: true },
    '/api/quote': { target: mock, changeOrigin: true },
    '/api/bill/statistics': { target: mock, changeOrigin: true },

    // —— C：地图 ——
    '/api/map': { target: map, changeOrigin: true },
    '/api/address': { target: map, changeOrigin: true },
    '/api/route': { target: map, changeOrigin: true },

    // —— C：调度 ——
    '/api/work-status': { target: dispatch, changeOrigin: true },
    '/api/driver-user-work-status': { target: dispatch, changeOrigin: true },
    '/api/city': { target: dispatch, changeOrigin: true },
    '/api/point': { target: dispatch, changeOrigin: true },
    '/api/dispatch': { target: dispatch, changeOrigin: true },

    // —— C：推送（SSE 必须关闭缓冲）——
    '/api/sse': { target: notify, changeOrigin: true },
    '/api/connect': {
      target: notify,
      changeOrigin: true,
      configure: (proxy) => {
        proxy.on('proxyRes', (proxyRes) => {
          proxyRes.headers['cache-control'] = 'no-cache';
          proxyRes.headers['x-accel-buffering'] = 'no';
          delete proxyRes.headers['content-length'];
        });
      },
    },
    '/api/close': { target: notify, changeOrigin: true },
    '/api/notify': { target: notify, changeOrigin: true },

    // —— A：订单（其余 /api/order 交给 mock）——
    '/api/order': { target: mock, changeOrigin: true },

    // —— B：身份与资料 ——
    '/api/users': { target: mock, changeOrigin: true },
    '/api/basic-user': { target: mock, changeOrigin: true },
    '/api/verification-code': { target: mock, changeOrigin: true },
    '/api/driver-car-binding-relationship': { target: mock, changeOrigin: true },

    // —— 开发工具：造单/重置（仅 mock 提供，生产不会命中）——
    '/__mock__': { target: mock, changeOrigin: true },
  };

  // 网关就绪时，所有前缀都转发到同一个入口，避免逐个维护
  if (GATEWAY) {
    for (const key of Object.keys(table)) {
      table[key] = { target: GATEWAY, changeOrigin: true };
    }
  }

  return table;
}
