export type Point = { lng: number; lat: number };
type Pair = [number, number];

function valid(p: Pair) {
  return (
    Array.isArray(p) && Number.isFinite(p[0]) && Math.abs(p[0]) <= 180 && Number.isFinite(p[1]) && Math.abs(p[1]) <= 90
  );
}

function meters(a: Pair, b: Pair) {
  const rad = Math.PI / 180;
  const h =
    Math.sin(((b[1] - a[1]) * rad) / 2) ** 2 +
    Math.cos(a[1] * rad) * Math.cos(b[1] * rad) * Math.sin(((b[0] - a[0]) * rad) / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(Math.min(1, h)));
}

/** 按 GCJ-02 折线累计里程定位模拟车辆，首尾对齐订单坐标。 */
export function buildTripPath(start: Point, end: Point, polyline: Pair[]) {
  const from: Pair = [start.lng, start.lat];
  const to: Pair = [end.lng, end.lat];
  if (!valid(from) || !valid(to)) throw new RangeError('行程起终点坐标无效');

  const route = Array.isArray(polyline) ? polyline.filter(valid) : [];
  const first = route[0],
    last = route[route.length - 1];
  const hasRoute = route.some((p) => p[0] !== first[0] || p[1] !== first[1]);
  if (hasRoute && meters(from, last) + meters(to, first) < meters(from, first) + meters(to, last)) {
    route.reverse();
  }

  const points: Pair[] = [from];
  const distances = [0];
  function append(p: Pair) {
    const distance = meters(points[points.length - 1], p);
    if (distance === 0) return;
    distances.push(distances[distances.length - 1] + distance);
    points.push([p[0], p[1]]);
  }
  if (hasRoute) route.forEach(append);
  append(to);
  // 地图服务缺少道路明细时也可能只返回起终点。
  const direct = points.length <= 2;
  const lengthMeters = distances[distances.length - 1];

  function pointAt(fraction: number): Point {
    if (!(fraction > 0)) return { lng: from[0], lat: from[1] };
    if (fraction >= 1 || !lengthMeters) return { lng: to[0], lat: to[1] };
    const target = fraction * lengthMeters;
    let lo = 0,
      hi = points.length - 1;
    while (hi - lo > 1) {
      const mid = Math.floor((lo + hi) / 2);
      if (distances[mid] < target) lo = mid;
      else hi = mid;
    }
    const t = (target - distances[lo]) / (distances[hi] - distances[lo]);
    const [lng, lat] = points[lo];
    return { lng: lng + (points[hi][0] - lng) * t, lat: lat + (points[hi][1] - lat) * t };
  }

  return { lengthMeters, pointAt, points, direct };
}
