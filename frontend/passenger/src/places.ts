import type { PlaceItem, RouteInfo } from './useBooking';

export const locationMessages: Record<string, string> = {
  insecure: '请使用 HTTPS 或 localhost 打开页面后定位。',
  denied: '浏览器未允许使用当前位置。',
  unsupported: '当前浏览器不支持定位。',
  inaccurate: '定位精度不足，误差需在 200 米以内。',
  stale: '定位已过期，请重新定位。',
  timeout: '定位超时，请检查系统定位开关。',
  unavailable: '暂时无法获得有效定位。',
};

export const locationTtl = 60_000;

export function validCoordinates(lng: number, lat: number) {
  return (
    Number.isFinite(lng) &&
    Number.isFinite(lat) &&
    Math.abs(lng) <= 180 &&
    Math.abs(lat) <= 90 &&
    (lng !== 0 || lat !== 0)
  );
}

export function validPlace(place: PlaceItem) {
  return (
    [place?.name, place?.lng, place?.lat].every((v) => typeof v === 'string' && !!v.trim()) &&
    validCoordinates(Number(place.lng), Number(place.lat))
  );
}

export function locationProblem(accuracy?: number, timestamp?: number, now = Date.now()) {
  if (accuracy == null || !Number.isFinite(accuracy) || accuracy < 0 || accuracy > 200)
    return locationMessages.inaccurate;
  if (!timestamp || !Number.isFinite(timestamp) || timestamp > now + 5000 || now - timestamp > locationTtl)
    return locationMessages.stale;
  return '';
}

export function checkStops(start: PlaceItem, end: PlaceItem) {
  for (const stop of [start, end]) {
    if (!validPlace(stop)) throw Error('请检查上车点和目的地坐标');
    if (stop.locatedAt != null) {
      const problem = locationProblem(stop.accuracy, stop.locatedAt);
      if (problem) throw Error(problem + '也可以手动选点。');
    }
  }
  if (
    Number(start.lng).toFixed(6) === Number(end.lng).toFixed(6) &&
    Number(start.lat).toFixed(6) === Number(end.lat).toFixed(6)
  )
    throw Error('请选择不同的上车点和目的地');
}

export function isAmapRoute(route: RouteInfo) {
  return (
    route?.provider === 'AMAP' &&
    !!route.routeId?.trim() &&
    Number.isFinite(route.distanceMeters) &&
    route.distanceMeters >= 100 &&
    route.distanceMeters <= 200_000 &&
    Number.isFinite(route.durationSeconds) &&
    route.durationSeconds > 0 &&
    Array.isArray(route.polyline) &&
    route.polyline.every((p) => Array.isArray(p) && validCoordinates(p[0], p[1]))
  );
}

// 同名门店用详细地址区分。
export function stopLabel(place: PlaceItem) {
  const name = place.name.trim();
  const address = place.address?.trim();
  if (!address || name.includes(address)) return name;
  const full = address.includes(name) ? address : name + '　' + address;
  return Array.from(full).slice(0, 120).join('');
}
