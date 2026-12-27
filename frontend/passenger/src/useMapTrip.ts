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

export const searchDebounceMs = 300;
export const entranceRadiusMeters = 3000;

// Large landmarks are previewed before picking a specific entrance.
const largeLandmarkPattern =
  /(?:大学|学院|校区|医院|园区|机场|火车站|高铁站|动车站|汽车站|客运站|产业园|科技园|软件园|工业园|动物园|植物园|游乐园|体育馆|博览中心|展览中心|会展中心|航站楼|候机楼)/;
// A name ending with a gate or pickup point is already specific.
const specificEntrancePattern =
  /(?:[东南西北正侧前后主校院楼城小][0-9]*门|号门|大门|门口|入口|出口|进站口|出站口|上车点|下车点|乘车点|落客点|下客点|出发层|到达层)$/;

function normalizePlaceName(name: string) {
  return (name || '').replace(/[\s（）(),，。.\-—]/g, '');
}

// Rough distance only filters entrances near the same landmark.
function distanceMeters(from: PlaceItem, to: PlaceItem) {
  const dx = (Number(to.lng) - Number(from.lng)) * 92;
  const dy = (Number(to.lat) - Number(from.lat)) * 111;
  return Math.hypot(dx, dy) * 1000;
}

export function isLandmarkPlace(place: PlaceItem): boolean {
  if (!place || typeof place.name !== 'string') return false;
  const name = normalizePlaceName(place.name);
  if (!name || !largeLandmarkPattern.test(name)) return false;
  return !specificEntrancePattern.test(name);
}

export function entranceKeyword(place: PlaceItem): string {
  return ((place?.name || '').trim() + ' 门').trim();
}

export function filterEntrances(place: PlaceItem, candidates: PlaceItem[]): PlaceItem[] {
  const result: PlaceItem[] = [];
  if (!validPlace(place) || !Array.isArray(candidates)) return result;
  const placeName = normalizePlaceName(place.name);
  if (!placeName) return result;
  const originKey = Number(place.lng).toFixed(5) + ',' + Number(place.lat).toFixed(5);
  const seenCoords = new Set<string>();
  const seenNames = new Set<string>();
  for (const candidate of candidates) {
    if (!validPlace(candidate)) continue;
    const name = normalizePlaceName(candidate.name);
    // Entrances must belong to the same named campus or area.
    if (!name.includes(placeName)) continue;
    if (!specificEntrancePattern.test(name)) continue;
    if (distanceMeters(place, candidate) > entranceRadiusMeters) continue;
    const coordKey = Number(candidate.lng).toFixed(5) + ',' + Number(candidate.lat).toFixed(5);
    if (coordKey === originKey) continue;
    if (seenCoords.has(coordKey) || seenNames.has(name)) continue;
    seenCoords.add(coordKey);
    seenNames.add(name);
    result.push(candidate);
  }
  return result;
}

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
  const composing = ref(false);
  const searchCityName = ref('');

  // Preview state; entrance responses use a separate attempt counter.
  const previewPlace = ref<PlaceItem | null>(null);
  const previewEntrances = ref<PlaceItem[]>([]);
  const previewLoading = ref(false);
  const previewHint = ref('');

  let routeAttempt = 0;
  let searchAttempt = 0;
  let entranceAttempt = 0;
  let locateAttempt = 0;
  let keywordTimer: number | undefined;
  let activeSearchKey = '';
  let settledSearchKey = '';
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

  function cancelKeywordTimer() {
    if (keywordTimer !== undefined) {
      window.clearTimeout(keywordTimer);
      keywordTimer = undefined;
    }
  }

  function clearResults() {
    cancelKeywordTimer();
    ++searchAttempt;
    activeSearchKey = '';
    settledSearchKey = '';
    searching.value = false;
    results.value = [];
    searchHint.value = '';
  }

  function closePreview() {
    ++entranceAttempt;
    previewPlace.value = null;
    previewEntrances.value = [];
    previewLoading.value = false;
    previewHint.value = '';
  }

  // Keyword changes invalidate pending timers and old responses.
  watch(
    keyword,
    () => {
      if (!sheetVisible.value) {
        clearResults();
        return;
      }
      if (previewPlace.value) closePreview();
      const query = keyword.value.trim();
      clearResults();
      if (query && !composing.value) scheduleSearch();
    },
    { flush: 'sync' },
  );
  watch(sheetVisible, (open) => {
    if (!open) {
      composing.value = false;
      closePreview();
      clearResults();
    }
  });

  function scheduleSearch() {
    cancelKeywordTimer();
    if (!sheetVisible.value || composing.value) return;
    const query = keyword.value.trim();
    if (!query) return;
    keywordTimer = window.setTimeout(() => {
      keywordTimer = undefined;
      if (!sheetVisible.value || composing.value || keyword.value.trim() !== query) return;
      void search(searchCityName.value || undefined);
    }, searchDebounceMs);
  }

  // Never send during IME composition; restart the timer when it ends.
  function composeStart() {
    composing.value = true;
    clearResults();
  }

  function composeEnd() {
    composing.value = false;
    if (sheetVisible.value) scheduleSearch();
  }

  async function openSearch(start: boolean, waypoint = false, cityName?: string) {
    adding.value = waypoint;
    editingOrigin.value = start;
    if (cityName !== undefined) searchCityName.value = cityName;
    composing.value = false;
    closePreview();
    clearResults();
    keyword.value = '';
    sheetVisible.value = true;
    await nextTick();
    searchInput.value?.focus();
  }

  async function search(cityName?: string) {
    cancelKeywordTimer();
    const query = keyword.value.trim();
    if (!query || composing.value) return;
    const city = cityName !== undefined ? cityName : searchCityName.value;
    searchCityName.value = city || '';
    const key = query + '\n' + (city || '');
    // Do not repeat an in-flight or already loaded query.
    if (searching.value && activeSearchKey === key) return;
    if (settledSearchKey === key) return;
    const attempt = ++searchAttempt;
    activeSearchKey = key;
    settledSearchKey = '';
    searching.value = true;
    results.value = [];
    searchHint.value = '';
    try {
      const places = await get<PlaceItem[]>('/api/address/search', {
        keyword: query,
        cityCode: city || undefined,
        ...(hasOrigin.value ? { lng: center.value[0], lat: center.value[1] } : {}),
        limit: 20,
      });
      if (attempt !== searchAttempt) return;
      results.value = (Array.isArray(places) ? places : []).filter(validPlace);
      activeSearchKey = '';
      settledSearchKey = key;
      if (!results.value.length) searchHint.value = '没有找到有效地点，请换个关键词。';
    } catch (error) {
      if (attempt === searchAttempt) {
        activeSearchKey = '';
        settledSearchKey = '';
        searchHint.value = humanize(error);
      }
    } finally {
      if (attempt === searchAttempt) searching.value = false;
    }
  }

  // Immediate search cancels pending debounce and never duplicates.
  function submitSearch(cityName?: string) {
    cancelKeywordTimer();
    if (composing.value) return Promise.resolve();
    return search(cityName);
  }

  async function openPreview(place: PlaceItem, cityName?: string) {
    const attempt = ++entranceAttempt;
    previewPlace.value = place;
    previewEntrances.value = [];
    previewHint.value = '';
    previewLoading.value = true;
    searchHint.value = '';
    if (!validPlace(place)) {
      previewLoading.value = false;
      previewHint.value = '地点坐标无效，请返回重新选择。';
      return;
    }
    try {
      const city = cityName !== undefined ? cityName : searchCityName.value;
      const places = await get<PlaceItem[]>('/api/address/search', {
        keyword: entranceKeyword(place),
        cityCode: city || undefined,
        lng: Number(place.lng),
        lat: Number(place.lat),
        limit: 20,
      });
      if (attempt !== entranceAttempt) return;
      previewEntrances.value = filterEntrances(place, Array.isArray(places) ? places : []);
      if (!previewEntrances.value.length) previewHint.value = '未找到该地标的实际出入口，可直接选择原地址。';
    } catch {
      if (attempt === entranceAttempt) {
        previewEntrances.value = [];
        previewHint.value = '出入口暂时查询失败，可直接选择原地址。';
      }
    } finally {
      if (attempt === entranceAttempt) previewLoading.value = false;
    }
  }

  // Ordinary places are picked directly; large landmarks open preview.
  function selectPlace(place: PlaceItem, cityName?: string) {
    if (isLandmarkPlace(place)) {
      void openPreview(place, cityName);
      return;
    }
    pick(place);
  }

  function pick(place: PlaceItem) {
    closePreview();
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
    composing.value = false;
    cancelLocate();
    closePreview();
    window.clearTimeout(expires);
    clearResults();
    sheetVisible.value = false;
    locationHint.value = '';
    origin.value = emptyStart();
    searchCityName.value = '';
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
    composing,
    previewPlace,
    previewEntrances,
    previewLoading,
    previewHint,
    resetMap,
    relocate,
    openSearch,
    search,
    scheduleSearch,
    composeStart,
    composeEnd,
    submitSearch,
    selectPlace,
    openPreview,
    closePreview,
    pick,
    swapStops,
    planRoute,
    clearDestination,
  };
}
