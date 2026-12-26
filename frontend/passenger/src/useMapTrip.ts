import { computed, nextTick, onUnmounted, ref, watch } from 'vue';
import { http, get, humanize } from '@rh/api';
import type { LocateResult } from '@rh/map';
import type { PlaceItem, RouteInfo } from './useBooking';
import {
  checkStops,
  isAmapRoute,
  locationMessages,
  locationProblem,
  locationTtl,
  validCoordinates,
  validPlace,
} from './places';

const emptyStart = (): PlaceItem => ({ name: '', address: '', lat: '', lng: '' });

export function useMapTrip(locate: () => Promise<LocateResult>) {
  const via = ref<PlaceItem[]>([]);
  const viaCity = ref('');
  const adding = ref(false);
  const routeMode = ref('0');
  const origin = ref<PlaceItem>(emptyStart());
  const destination = ref<PlaceItem | null>(null);
  const hasOrigin = computed(() => validPlace(origin.value));
  // 地图初始视野仅用于居中，不能作为上车点、路线或报价依据。
  const center = computed<[number, number]>(() => {
    const p = hasOrigin.value ? origin.value : destination.value;
    return p ? [Number(p.lng), Number(p.lat)] : [108.940174, 34.341568];
  });
  const routeInfo = ref<RouteInfo | null>(null);
  const locating = ref(false);
  const routing = ref(false);
  const locationHint = ref('');
  const routeHint = ref('');
  const editingOrigin = ref(false);
  const keyword = ref('');
  const searchInput = ref<HTMLInputElement>();
  const results = ref<PlaceItem[]>([]);
  const searching = ref(false);
  const searchHint = ref('');
  const sheetVisible = ref(false);
  let routeAttempt = 0;
  let searchAttempt = 0;
  let locateAttempt = 0;
  let expires: number | undefined;

  function clearPlan() {
    ++routeAttempt;
    routeInfo.value = null;
    routing.value = false;
    routeHint.value = '';
  }

  function expireLocation() {
    const fix = origin.value.locatedAt != null ? origin.value : destination.value;
    if (!fix?.locatedAt) return;
    if (fix === origin.value) origin.value = emptyStart();
    else destination.value = null;
    locationHint.value = locationMessages.stale;
    clearPlan();
  }

  async function planRoute() {
    clearPlan();
    const attempt = routeAttempt;
    const dest = destination.value;
    if (!dest || !hasOrigin.value) return;
    routing.value = true;
    try {
      checkStops(origin.value, dest);
      const stops = [origin.value, ...via.value, dest];
      const legs = await Promise.all(
        stops.slice(1).map((dest, i) => {
          const origin = { value: stops[i] };
          checkStops(origin.value, dest);
          return get<RouteInfo>('/api/route', {
            originLng: Number(origin.value.lng),
            originLat: Number(origin.value.lat),
            destLng: Number(dest.lng),
            destLat: Number(dest.lat),
            ...(routeMode.value === '0' ? {} : { strategy: routeMode.value }),
          });
        }),
      );
      if (attempt !== routeAttempt) return;
      const route =
        legs.length === 1
          ? legs[0]
          : (
              await http.get<{ data: RouteInfo }>('/api/travel/via', {
                params: { city: viaCity.value, legs: legs.map((l) => l.routeId).join(',') },
                headers: { Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') },
              })
            ).data.data;
      if (attempt !== routeAttempt) return;
      if (!isAmapRoute(route)) throw Error('未取得有效高德路线，请检查地图服务并选择相距 0.1 至 200 公里的地点。');
      routeInfo.value = route;
    } catch (error) {
      if (attempt === routeAttempt) routeHint.value = humanize(error);
    } finally {
      if (attempt === routeAttempt) routing.value = false;
    }
  }

  function cancelLocate() {
    ++locateAttempt;
    locating.value = false;
  }

  async function relocate() {
    const attempt = ++locateAttempt;
    locating.value = true;
    locationHint.value = '';
    // 新请求失败时不沿用上一次自动定位。保留乘客自己搜索选择的地点。
    if (origin.value.locatedAt != null) {
      origin.value = emptyStart();
      clearPlan();
    }
    try {
      const result = await locate();
      if (attempt !== locateAttempt) return;
      if (!result.ok) {
        locationHint.value = locationMessages[result.reason] || locationMessages.unavailable;
        return;
      }
      const { lng, lat, accuracy, timestamp } = result;
      const issue = locationProblem(accuracy, timestamp);
      if (issue || !timestamp || !validCoordinates(lng, lat)) {
        locationHint.value = issue || locationMessages.unavailable;
        return;
      }
      if (destination.value?.locatedAt != null) destination.value = null;
      origin.value = {
        lng: String(lng),
        lat: String(lat),
        name: '我的位置',
        address: '',
        locatedAt: timestamp,
        accuracy,
      };
      window.clearTimeout(expires);
      expires = window.setTimeout(expireLocation, Math.max(0, timestamp + locationTtl - Date.now()));
      void planRoute();
    } catch {
      if (attempt === locateAttempt) locationHint.value = locationMessages.unavailable;
    } finally {
      if (attempt === locateAttempt) locating.value = false;
    }
  }

  function clearResults() {
    ++searchAttempt;
    searching.value = false;
    results.value = [];
    searchHint.value = '';
  }
  watch(keyword, clearResults, { flush: 'sync' });
  watch(sheetVisible, (open) => {
    if (!open) clearResults();
  });

  async function openSearch(start: boolean, waypoint = false) {
    adding.value = waypoint;
    editingOrigin.value = start;
    clearResults();
    keyword.value = '';
    sheetVisible.value = true;
    await nextTick();
    searchInput.value?.focus();
  }

  async function search(cityName?: string) {
    const query = keyword.value.trim();
    if (!query || searching.value) return;
    clearResults();
    const attempt = searchAttempt;
    searching.value = true;
    try {
      const places = await get<PlaceItem[]>('/api/address/search', {
        keyword: query,
        cityCode: cityName || undefined,
        ...(hasOrigin.value ? { lng: center.value[0], lat: center.value[1] } : {}),
        limit: 20,
      });
      if (attempt !== searchAttempt) return;
      results.value = places.filter(validPlace);
      if (!results.value.length) searchHint.value = '没有找到有效地点，请换个关键词。';
    } catch (error) {
      if (attempt === searchAttempt) searchHint.value = humanize(error);
    } finally {
      if (attempt === searchAttempt) searching.value = false;
    }
  }

  function pick(place: PlaceItem) {
    if (adding.value && sheetVisible.value) {
      if (via.value.length < 3) via.value.push(place);
      adding.value = false;
      sheetVisible.value = false;
      void planRoute();
      return;
    }
    const start = editingOrigin.value ? place : origin.value;
    const end = editingOrigin.value ? destination.value : place;
    if (validPlace(start) && end) {
      try {
        checkStops(start, end);
      } catch (e) {
        searchHint.value = humanize(e);
        return;
      }
    }
    if (editingOrigin.value) {
      cancelLocate();
      locationHint.value = '';
      origin.value = place;
    } else destination.value = place;
    sheetVisible.value = false;
    void planRoute();
  }

  function swapStops() {
    const dest = destination.value;
    if (!dest || !hasOrigin.value) return;
    cancelLocate();
    destination.value = origin.value;
    origin.value = dest;
    locationHint.value = '';
    void planRoute();
  }

  function clearDestination() {
    via.value = [];
    destination.value = null;
    clearPlan();
  }

  function resetMap() {
    cancelLocate();
    window.clearTimeout(expires);
    clearResults();
    sheetVisible.value = false;
    locationHint.value = '';
    origin.value = emptyStart();
    clearDestination();
  }

  onUnmounted(resetMap);

  return {
    via,
    viaCity,
    adding,
    origin,
    destination,
    hasOrigin,
    center,
    routeInfo,
    routing,
    locating,
    locationHint,
    routeHint,
    editingOrigin,
    keyword,
    searchInput,
    results,
    searching,
    searchHint,
    sheetVisible,
    routeMode,
    resetMap,
    relocate,
    openSearch,
    search,
    pick,
    swapStops,
    planRoute,
    clearDestination,
  };
}
