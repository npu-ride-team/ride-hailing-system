import AMapLoader from '@amap/amap-jsapi-loader';

/** 高德 JS API 2.0 加载器（单例 + 8s 超时降级）。 */

let loading: Promise<any> | null = null;

export function amapConfigured(): boolean {
  return Boolean(import.meta.env.VITE_AMAP_JS_KEY);
}

export function loadAmap(): Promise<any> {
  if (loading) return loading;

  if (!amapConfigured()) {
    return Promise.reject(new Error('未配置 VITE_AMAP_JS_KEY'));
  }

  // 安全密钥必须在加载前注入（高德 2.0 要求，否则请求被拒）
  (window as unknown as Record<string, unknown>)._AMapSecurityConfig = {
    securityJsCode: import.meta.env.VITE_AMAP_SECURITY_CODE,
  };

  const load = AMapLoader.load({
    key: import.meta.env.VITE_AMAP_JS_KEY,
    version: '2.0',
    plugins: ['AMap.Geolocation', 'AMap.Scale', 'AMap.ToolBar'],
  });

  const timeout = new Promise((_, reject) =>
    window.setTimeout(() => reject(new Error('高德地图加载超时（8s）')), 8000),
  );

  loading = Promise.race([load, timeout]).catch((error) => {
    loading = null;
    throw error;
  });

  return loading;
}

import { wgs84ToGcj02 } from './coord';

/** 定位失败的原因，用于给用户可操作的提示（而不是笼统的"定位失败"）。 */
export type LocateFailure = 'unsupported' | 'insecure' | 'denied' | 'unavailable' | 'timeout' | 'stale' | 'inaccurate';

export type LocateResult =
  | { ok: true; lng: number; lat: number; accuracy: number; timestamp: number }
  | { ok: false; reason: LocateFailure };

/**
 * 浏览器定位 → GCJ-02。
 *
 * 三个坑，逐一处理：
 * 1. 非安全上下文（用 IP 或 http 打开）浏览器直接禁止定位 → 提前判掉并说明；
 * 2. 原生坐标是 WGS-84，高德要 GCJ-02 → 本地算法转换，**不依赖高德 SDK**；
 * 3. 失败要区分"拒绝/不可用/超时"，否则用户不知道是该改权限还是挪位置。
 */
export function locate(): Promise<LocateResult> {
  return new Promise((resolve) => {
    if (typeof window !== 'undefined' && !window.isSecureContext) {
      resolve({ ok: false, reason: 'insecure' });
      return;
    }
    if (!navigator.geolocation) {
      resolve({ ok: false, reason: 'unsupported' });
      return;
    }

    navigator.geolocation.getCurrentPosition(
      (position) => {
        const { longitude, latitude, accuracy } = position.coords;
        const age = Date.now() - position.timestamp;
        // 能返回坐标并不代表该点能用于派单，例如桌面浏览器可能只提供数百公里精度的网络位置。
        if (
          !Number.isFinite(accuracy) ||
          accuracy < 0 ||
          accuracy > 200 ||
          !Number.isFinite(longitude) ||
          Math.abs(longitude) > 180 ||
          !Number.isFinite(latitude) ||
          Math.abs(latitude) > 90 ||
          (longitude === 0 && latitude === 0)
        ) {
          resolve({ ok: false, reason: 'inaccurate' });
          return;
        }
        if (!Number.isFinite(age) || age < -5000 || age > 60_000) {
          resolve({ ok: false, reason: 'stale' });
          return;
        }
        const converted = wgs84ToGcj02(longitude, latitude);
        resolve({
          ok: true,
          lng: converted.lng,
          lat: converted.lat,
          accuracy,
          timestamp: position.timestamp,
        });
      },
      (error) => {
        const reason: LocateFailure =
          error.code === error.PERMISSION_DENIED
            ? 'denied'
            : error.code === error.POSITION_UNAVAILABLE
              ? 'unavailable'
              : 'timeout';
        resolve({ ok: false, reason });
      },
      { enableHighAccuracy: true, timeout: 8000, maximumAge: 0 },
    );
  });
}
