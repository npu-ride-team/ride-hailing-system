import { http } from '@rh/api';
import { computed, reactive, ref, shallowRef } from 'vue';
import { get, humanize, type OrderBrief, type TrackView } from '@rh/api';
import { buildTripPath, remainingLine, type Point } from '../services/tripPath';

const sessionKey = 'rh.demo.activeTrip';
const progressKey = 'rh.demo.progress';
type Route = { polyline: [number, number][] };
type Stage = 'idle' | 'loading' | 'running' | 'paused' | 'arrived' | 'failed';

/** 仅本机演示入口创建。只推送位置，订单状态始终由用户在工作台上操作。 */
export function createTripSimulation(
  takeOver: () => Point | null,
  send: (orderId: string, point: Point) => Promise<boolean>,
) {
  const stage = ref<Stage>('idle');
  const path = shallowRef<ReturnType<typeof buildTripPath>>();
  const speed = ref(1);
  const fraction = ref(0);
  const previous = ref(0);
  const progress = computed(() => previous.value + (1 - previous.value) * fraction.value);
  const error = ref('');
  const active = computed(() => stage.value !== 'idle');
  const arrived = computed(() => stage.value === 'arrived');
  const remaining = computed(() => (path.value?.lengthMeters ?? 0) * (1 - fraction.value));
  const line = computed(() => path.value?.points ?? []);
  const direct = computed(() => path.value?.direct ?? false);
  let trip: OrderBrief | undefined;
  let timer: number | undefined;
  let uploading = false;

  function clear() {
    window.clearTimeout(timer);
    trip = undefined;
    uploading = false;
    path.value = undefined;
    stage.value = 'idle';
    speed.value = 1;
    previous.value = fraction.value = 0;
    error.value = '';
    sessionStorage.removeItem(sessionKey);
    sessionStorage.removeItem(progressKey);
  }

  function schedule() {
    if (stage.value === 'running' && !uploading) {
      timer = window.setTimeout(advance, 500 / speed.value);
    }
  }

  // 每次得到服务端确认后才推进，暂停时最多完成已经发出的一个点。
  async function advance() {
    const order = trip;
    if (!order || !path.value || stage.value !== 'running' || uploading) return;
    uploading = true;
    const steps = Math.max(1, Math.min(80, Math.floor(path.value.lengthMeters / 10)));
    const next = Math.min(1, (Math.round(fraction.value * steps) + 1) / steps);
    const accepted = await send(order.orderId, path.value.pointAt(next));
    if (trip !== order) return;
    uploading = false;
    if (!accepted) {
      stage.value = 'paused';
      return;
    }
    fraction.value = next;
    sessionStorage.setItem(progressKey, String(progress.value));
    if (next === 1) stage.value = 'arrived';
    else schedule();
  }

  function pause() {
    if (stage.value !== 'running') return;
    window.clearTimeout(timer);
    stage.value = 'paused';
  }

  function resume() {
    if (stage.value !== 'paused') return;
    stage.value = 'running';
    schedule();
  }

  async function start(order: OrderBrief, restoring = false) {
    if (order.status !== 5 || (active.value && stage.value !== 'failed')) return;
    const fromDevice = takeOver();
    trip = order;
    stage.value = 'loading';
    error.value = '';
    if (!restoring) sessionStorage.removeItem(progressKey);
    sessionStorage.setItem(sessionKey, order.orderId);
    try {
      if (order.destLng == null || order.destLat == null) throw Error('订单缺少目的地坐标。');
      const end = { lng: Number(order.destLng), lat: Number(order.destLat) };
      // 新端口和刷新后使用这一单最后的上报点，避免从上车点重新跑一遍。
      let start = fromDevice;
      if (!start) {
        const track = await get<TrackView>('/api/point/track/' + order.orderId);
        if (trip !== order) return;
        const last = track.points[track.points.length - 1];
        if (last) start = { lng: Number(last.lng), lat: Number(last.lat) };
        else if (order.originLng != null && order.originLat != null && !restoring) {
          start = { lng: Number(order.originLng), lat: Number(order.originLat) };
        } else throw Error('暂时无法读取本单最后位置，请重试。');
      }
      let route = buildTripPath(start, end, []);
      if (route.lengthMeters >= 10) {
        const saved = Number(sessionStorage.getItem(progressKey)) || 0;
        const booked = await get<Route>('/api/travel/plan/' + order.orderId).catch(() => null);
        const result = booked
          ? { polyline: remainingLine(start, booked.polyline, saved) }
          : await get<Route>('/api/route', {
              originLng: start.lng,
              originLat: start.lat,
              destLng: end.lng,
              destLat: end.lat,
            }).catch(() => null);
        if (trip !== order) return;
        if (result?.polyline) route = buildTripPath(start, end, result.polyline);
      }
      await http.put('/api/personal/orders/' + order.orderId + '/simulation');
      if (trip !== order) return;
      path.value = route;
      if (restoring) {
        const saved = Number(sessionStorage.getItem(progressKey));
        previous.value = saved > 0 && saved < 1 ? saved : 0;
        fraction.value = route.lengthMeters < 1 ? 1 : 0;
        stage.value = fraction.value === 1 ? 'arrived' : 'paused';
      } else {
        stage.value = 'running';
        schedule();
      }
      return start;
    } catch (err) {
      if (trip !== order) return;
      error.value = humanize(err);
      stage.value = 'failed';
    }
  }

  return reactive({
    stage,
    speed,
    active,
    arrived,
    progress,
    remaining,
    line,
    direct,
    error,
    start,
    pause,
    resume,
    clear,
    matches: (orderId?: string) => !!orderId && trip?.orderId === orderId,
    saved: (id: string) => sessionStorage.getItem(sessionKey) === id,
    endpoint: () => (arrived.value ? path.value?.pointAt(1) : undefined),
  });
}
