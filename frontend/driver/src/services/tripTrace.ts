import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { get, type OrderBrief, type TrackView } from '@rh/api';

export type TracePoint = [number, number];

function validOrderId(order: OrderBrief | null | undefined): string {
  const id = String(order?.orderId ?? '');
  const status = Number(order?.status);
  return /^[1-9]\d{0,18}$/.test(id) && status >= 2 && status <= 5 ? id : '';
}

function coordinateOf(value: unknown): number | null {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  if (typeof value === 'string' && value.trim() !== '') {
    const number = Number(value);
    return Number.isFinite(number) ? number : null;
  }
  return null;
}

/** Only saved reported points are used; never add endpoints or derive from navigation. */
export function tracePointsOf(track: TrackView | null | undefined, orderId: string): TracePoint[] {
  if (!track || orderId === '' || String(track.orderId ?? '') !== orderId || !Array.isArray(track.points)) return [];
  const points: TracePoint[] = [];
  for (const point of track.points) {
    const lng = coordinateOf(point?.lng);
    const lat = coordinateOf(point?.lat);
    if (lng === null || lat === null || (lng === 0 && lat === 0)) continue;
    if (Math.abs(lng) > 180 || Math.abs(lat) > 90) continue;
    points.push([lng, lat]);
  }
  return points;
}

/** Active-order trace state: updates with workbench, clears stale stats on order switch and deduplicates reads. */
export function useTripTrace(order: () => OrderBrief | null | undefined) {
  const rawTrack = ref<TrackView | null>(null);
  const track = computed<TrackView | null>(() => {
    const id = validOrderId(order());
    const current = rawTrack.value;
    return id && current && String(current.orderId ?? '') === id ? current : null;
  });
  const trackLoading = ref(false);
  const tracePath = computed<TracePoint[]>(() => {
    const id = validOrderId(order());
    return id ? tracePointsOf(track.value, id) : [];
  });

  let revision = 0;
  let inFlight: Promise<void> | null = null;
  let inFlightId = '';

  async function loadTrack(): Promise<void> {
    const id = validOrderId(order());
    if (!id) {
      if (rawTrack.value !== null || trackLoading.value || inFlight) {
        ++revision;
        inFlight = null;
        inFlightId = '';
        rawTrack.value = null;
        trackLoading.value = false;
      }
      return;
    }
    if (rawTrack.value && String(rawTrack.value.orderId ?? '') !== id) rawTrack.value = null;
    if (inFlight && inFlightId === id) return inFlight;
    const ticket = ++revision;
    trackLoading.value = true;
    const task = (async () => {
      try {
        const response = await get<TrackView>('/api/point/track/' + id);
        if (ticket !== revision || validOrderId(order()) !== id) return;
        if (!response || String(response.orderId ?? '') !== id || !Array.isArray(response.points)) {
          rawTrack.value = null;
          return;
        }
        rawTrack.value = response;
      } catch {
        if (ticket === revision && validOrderId(order()) === id) rawTrack.value = null;
      } finally {
        if (ticket === revision) {
          trackLoading.value = false;
          inFlight = null;
          inFlightId = '';
        }
      }
    })();
    inFlight = task;
    inFlightId = id;
    return task;
  }

  watch(
    [order, () => order()?.status, () => order()?.version],
    () => {
      void loadTrack();
    },
    { immediate: true },
  );
  onBeforeUnmount(() => {
    ++revision;
    inFlight = null;
    inFlightId = '';
  });

  return { track, trackLoading, tracePath, loadTrack };
}
