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

/** 浏览器定位（GCJ-02）。失败时返回 null，由页面引导用户手动选点。 */
export function locate(): Promise<{ lng: number; lat: number } | null> {
  return new Promise((resolve) => {
    if (!navigator.geolocation) {
      resolve(null);
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (position) => {
        // 注意：浏览器原生定位是 WGS-84，高德展示要求 GCJ-02；这里交给 AMap.convertFrom 转换
        void loadAmap()
          .then((AMap) => {
            const converted = AMap.convertFrom(
              [position.coords.longitude, position.coords.latitude],
              'gps',
            );
            const point = converted?.locations?.[0];
            resolve(point ? { lng: point.lng, lat: point.lat } : null);
          })
          .catch(() => resolve(null));
      },
      () => resolve(null),
      { enableHighAccuracy: true, timeout: 6000, maximumAge: 10_000 },
    );
  });
}
