<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { MapCanvas, locate } from '@rh/map';
import { RhButton, RhIcon, RhSheet, RhStops, toast } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { get, post, humanize } from '@rh/api';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';
import carImage from '../../../d/src/brand/car.webp';
import { useSession } from '../stores/session';

/**
 * 乘客端首页（C 的地图能力：定位 → 地址搜索 → 路线规划 → 呼叫车辆）。
 * 呼叫车辆走统一后端的乘客下单入口，随后进入行程进度/车辆跟踪页（C04）。
 */
interface PlaceItem {
  name: string;
  address: string;
  lng: string;
  lat: string;
  adcode?: string;
}

interface RouteInfo {
  routeId: string;
  distanceMeters: number;
  durationSeconds: number;
  polyline: [number, number][];
}

interface CityOption {
  cityCode: string;
  name: string;
  opened?: boolean;
  centerLng?: number;
  centerLat?: number;
}

interface HailResult {
  orderId: string;
  dispatch?: { status?: number; body?: { message?: string } };
}

const router = useRouter();
const session = useSession();
const ordering = ref(false);

const origin = ref<PlaceItem>({ lng: '108.940174', lat: '34.341568', name: '西安默认位置', address: '' });
const center = computed<[number, number]>(() => [Number(origin.value.lng), Number(origin.value.lat)]);
const destination = ref<PlaceItem | null>(null);
const editingOrigin = ref(false);
const keyword = ref('');
const searchInput = ref<HTMLInputElement>();
const results = ref<PlaceItem[]>([]);
const searching = ref(false);
const sheetVisible = ref(false);
const routeInfo = ref<RouteInfo | null>(null);
const routing = ref(false);
const locating = ref(false);
const portalEnabled = import.meta.env.VITE_D_PORTAL === 'true';
let routeAttempt = 0;
let searchAttempt = 0;
let locateAttempt = 0;

const markers = computed(() => {
  const points = [{ id: 'start', lng: center.value[0], lat: center.value[1], label: origin.value.name, kind: 'pickup' }];
  const dest = destination.value;
  if (dest) points.push({ id: 'end', lng: Number(dest.lng), lat: Number(dest.lat), label: dest.name, kind: 'dest' });
  return points;
});

onMounted(() => relocate(true));

async function relocate(silent = false) {
  const attempt = ++locateAttempt;
  locating.value = true;
  try {
    const located = await locate();
    if (attempt !== locateAttempt) return;
    if (located.ok) {
      origin.value = { lng: String(located.lng), lat: String(located.lat), name: '我的位置', address: '' };
      void planRoute();
      if (!silent) toast('已定位到当前位置', 'success');
    } else if (!silent) {
      const reasons = {
        insecure: '请通过 HTTPS 或 localhost 打开页面后定位',
        denied: '请在浏览器中允许定位，或手动选择上车点',
        timeout: '定位超时，请确认系统位置服务已开启',
        unsupported: '当前浏览器不支持定位，请手动选择上车点',
        unavailable: '定位失败，请手动选择上车点',
      };
      toast(reasons[located.reason], 'error', 4500);
    }
  } finally {
    if (attempt === locateAttempt) locating.value = false;
  }
}

async function openSearch(start: boolean) {
  editingOrigin.value = start;
  ++searchAttempt;
  results.value = [];
  keyword.value = '';
  searching.value = false;
  sheetVisible.value = true;
  await nextTick();
  searchInput.value?.focus();
}

async function search() {
  const query = keyword.value.trim();
  if (!query || searching.value) return;
  const attempt = ++searchAttempt;
  searching.value = true;
  results.value = [];
  try {
    const places = await get<PlaceItem[]>('/api/address/search', {
      keyword: query,
      lng: center.value[0],
      lat: center.value[1],
      limit: 20,
    });
    if (attempt !== searchAttempt) return;
    results.value = places;
    if (!places.length) toast('没有找到相关地点，换个关键词试试', 'info');
  } catch (error) {
    if (attempt === searchAttempt) toast(humanize(error), 'error');
  } finally {
    if (attempt === searchAttempt) searching.value = false;
  }
}

// 手动选点后，晚到的定位或路线响应不能覆盖新路线。
function setStart(place: PlaceItem) {
  ++locateAttempt;
  locating.value = false;
  origin.value = place;
}

function pick(place: PlaceItem) {
  if (editingOrigin.value) setStart(place);
  else destination.value = place;
  sheetVisible.value = false;
  void planRoute();
}

function swapStops() {
  const dest = destination.value;
  if (!dest) return;
  destination.value = origin.value;
  setStart(dest);
  void planRoute();
}

async function planRoute() {
  const attempt = ++routeAttempt;
  const dest = destination.value;
  routeInfo.value = null;
  routing.value = Boolean(dest);
  if (!dest) return;
  try {
    const route = await get<RouteInfo>('/api/route', {
      originLng: center.value[0],
      originLat: center.value[1],
      destLng: Number(dest.lng),
      destLat: Number(dest.lat),
    });
    if (attempt === routeAttempt) routeInfo.value = route;
  } catch (error) {
    if (attempt === routeAttempt) toast(humanize(error), 'error');
  } finally {
    if (attempt === routeAttempt) routing.value = false;
  }
}

function clearDestination() {
  destination.value = null;
  void planRoute();
}

function signOut() {
  session.signOut();
  toast('已退出登录', 'info');
}

/** 选择离出发地最近的已开通城市（取不到城市中心时退化为第一个已开通城市）。 */
async function nearestCity(): Promise<CityOption | null> {
  const cities = await get<CityOption[]>('/api/cities');
  const opened = cities.filter((city) => city.opened !== false);
  if (!opened.length) return null;
  const lng = Number(origin.value.lng);
  const lat = Number(origin.value.lat);
  let best = opened[0];
  let bestDistance = Number.POSITIVE_INFINITY;
  for (const city of opened) {
    if (city.centerLng == null || city.centerLat == null) continue;
    const distance = (city.centerLng - lng) ** 2 + (city.centerLat - lat) ** 2;
    if (distance < bestDistance) {
      bestDistance = distance;
      best = city;
    }
  }
  return best;
}

async function hailRide() {
  if (!routeInfo.value || !destination.value || ordering.value) return;
  if (!session.isLoggedIn) {
    void router.push({ path: '/login', query: { redirect: '/' } });
    return;
  }
  ordering.value = true;
  try {
    const city = await nearestCity().catch(() => null);
    if (!city) {
      toast('当前没有可用的运营城市', 'error');
      return;
    }
    const result = await post<HailResult>('/api/passenger/orders', {
      cityCode: city.cityCode,
      originLng: Number(origin.value.lng),
      originLat: Number(origin.value.lat),
      originAddress: origin.value.name || origin.value.address || '上车点',
      destLng: Number(destination.value.lng),
      destLat: Number(destination.value.lat),
      destAddress: destination.value.name || destination.value.address || '目的地',
      distanceMeters: routeInfo.value.distanceMeters,
      durationSeconds: routeInfo.value.durationSeconds,
    });
    const dispatchStatus = result.dispatch?.status;
    if (dispatchStatus && dispatchStatus !== 200) {
      toast(result.dispatch?.body?.message ?? '当前暂无可用司机，已为您保留订单', 'info', 4000);
    } else {
      toast('已呼叫车辆，等待司机接单', 'success');
    }
    void router.push(`/order/${result.orderId}`);
  } catch (error) {
    toast(humanize(error), 'error');
  } finally {
    ordering.value = false;
  }
}
</script>

<template>
  <main class="passenger">
    <section class="journey">
      <header class="topbar">
        <span class="xj-brand">行间</span>
        <span class="terminal">乘客端</span>
        <strong>路线规划</strong>
        <span class="account">
          <template v-if="session.isLoggedIn">
            乘客 {{ session.identity?.userId }}
            <button class="text-link" type="button" @click="signOut">退出</button>
          </template>
          <router-link v-else class="text-link" :to="{ path: '/login', query: { redirect: '/' } }">乘客登录</router-link>
        </span>
        <FinanceEntry class="finance" terminal="passenger" :route-id="routeInfo?.routeId">车费与支付</FinanceEntry>
      </header>

      <div class="plan">
        <div class="row">
          <h1><RhIcon name="navigate" /> 现在出发</h1>
          <button class="locate" :disabled="locating" @click="relocate()">
            <RhIcon name="locate" :size="16" /> {{ locating ? '定位中' : '重新定位' }}
          </button>
        </div>
        <RhStops>
          <template #origin>
            <button class="stop" @click="openSearch(true)">
              {{ origin.name }} <small>上车点</small>
            </button>
          </template>
          <template #destination>
            <button class="stop" @click="openSearch(false)">
              {{ destination?.name || '想去哪里？' }} <small>下车点</small>
            </button>
          </template>
          <template #action>
            <button class="swap" aria-label="交换起终点" :disabled="!destination" @click="swapStops">
              <RhIcon name="swap" :size="16" />
            </button>
          </template>
        </RhStops>

        <div class="ticket" aria-live="polite">
          <div class="row">
            <img :src="carImage" alt="" width="79" height="31" />
            <div>
              <b>驾车路线</b>
              <small>{{ routing ? '正在规划路线…' : routeInfo ? '预计行程' : destination ? '路线暂不可用' : '选好地点后查看距离和时间' }}</small>
            </div>
            <button v-if="destination" class="clear" @click="clearDestination">清除</button>
          </div>
          <div v-if="routeInfo" class="estimate">
            <span><RhIcon name="route" /> {{ formatDistance(routeInfo.distanceMeters) }}</span>
            <span><RhIcon name="clock" /> 约 {{ formatDuration(routeInfo.durationSeconds) }}</span>
          </div>
        </div>

        <div class="actions">
          <RhButton v-if="routeInfo" :loading="ordering" @click="hailRide">
            {{ session.isLoggedIn ? '呼叫车辆' : '登录后呼叫车辆' }} <RhIcon name="arrow" />
          </RhButton>
          <RhButton v-else-if="destination && !routeInfo" :loading="routing" @click="planRoute">
            {{ routing ? '正在规划' : '重新规划路线' }}
          </RhButton>
          <RhButton v-else @click="openSearch(false)">
            {{ destination ? '更换目的地' : '选择目的地' }} <RhIcon name="arrow" />
          </RhButton>
          <FinanceEntry v-if="routeInfo && portalEnabled" class="quote" terminal="passenger" :route-id="routeInfo.routeId">
            查看车费 <RhIcon name="arrow" />
          </FinanceEntry>
        </div>
      </div>
      <MapCanvas class="map" :center="center" :markers="markers" :polyline="routeInfo?.polyline ?? []" :zoom="14" />
      <footer>
        <RhIcon name="map" :size="16" />
        <span v-if="routeInfo">路线编号　{{ routeInfo.routeId }}</span>
        <span v-else>可搜索地点设置上车点和下车点</span>
      </footer>
    </section>

    <RhSheet v-model="sheetVisible" :title="editingOrigin ? '选择上车点' : '选择目的地'">
      <form class="search-input" @submit.prevent="search">
        <input ref="searchInput" v-model="keyword" type="search" aria-label="搜索地点"
          placeholder="搜索地址、地标、小区" enterkeyhint="search" />
        <RhButton size="normal" :block="false" :loading="searching">搜索</RhButton>
      </form>
      <ul class="results">
        <li v-for="place in results" :key="place.name + place.lng + place.lat">
          <button class="result" @click="pick(place)">
            <RhIcon name="pin" />
            <span>{{ place.name }}<small>{{ place.address }}</small></span>
          </button>
        </li>
        <li v-if="!results.length" class="empty">
          <RhIcon name="search" /> {{ searching ? '正在搜索…' : '输入地点名称后搜索' }}
        </li>
      </ul>
    </RhSheet>
  </main>
</template>

<style scoped>
.passenger {
  min-height: 100%;
  display: grid;
  place-items: center;
  padding: 24px;
}
.journey {
  display: grid;
  width: min(100%, 1120px);
  grid-template-columns: minmax(346px, 39%) minmax(0, 1fr);
  grid-template-areas: 'header header' 'plan map' 'footer footer';
  background: white;
  border: 1px solid var(--rh-line);
  border-radius: 18px;
  overflow: hidden;
  box-shadow: var(--rh-shadow-card);
}
.topbar, footer, .row, h1, .locate, .estimate, .estimate span, .result, .empty, .quote {
  display: flex;
  align-items: center;
  gap: 8px;
}
.topbar {
  grid-area: header;
  gap: 24px;
  padding: 0 32px;
  height: 68px;
  border-bottom: 1px solid var(--rh-line);
  font-size: 14px;
}
.terminal {
  border-left: 1px solid var(--rh-line);
  padding-left: 16px;
  color: var(--rh-text-2);
  font-size: var(--rh-font-caption);
}
.topbar strong {
  display: grid;
  place-items: center;
  height: 100%;
  border-bottom: 3px solid var(--rh-primary);
  padding-top: 3px;
}
.topbar .finance {
  color: var(--rh-text-2);
  font-size: inherit;
}
.account {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--rh-text-2);
}
.text-link {
  color: var(--rh-primary-press);
  font-size: 13px;
  text-decoration: none;
}
.map {
  grid-area: map;
  min-height: 0;
}
.plan {
  grid-area: plan;
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 30px 32px;
  min-height: 470px;
}
h1 {
  margin: 0;
  font-size: 15px;
}
.plan button, .result {
  color: inherit;
}
.plan .locate, .plan .clear {
  margin-left: auto;
  color: var(--rh-text-2);
  font-size: 13px;
  min-height: 32px;
}
.plan .locate:hover, .plan .clear:hover, .result:hover {
  color: var(--rh-primary);
}
.stop, .result {
  width: 100%;
  padding: 9px 0;
  text-align: left;
  font-size: 15px;
  font-weight: 600;
}
small {
  display: block;
  font-weight: 400;
  margin-top: 3px;
  color: var(--rh-text-2);
  font-size: 12px;
}
.swap {
  display: grid;
  place-items: center;
  background: white;
  width: 36px;
  height: 36px;
  border: 1px solid var(--rh-line);
  border-radius: 50%;
}
.swap:disabled { opacity: .5; cursor: default; }
.ticket {
  padding: 14px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
  font-size: 14px;
}
.ticket .row { gap: 12px; }
.estimate {
  justify-content: space-around;
  gap: 0;
  padding-top: 13px;
  margin-top: 12px;
  border-top: 1px dashed var(--rh-text-4);
}
.estimate span {
  flex: 1;
  justify-content: center;
  font-weight: 600;
}
.estimate span + span { border-left: 1px solid var(--rh-line); }
.estimate svg { color: var(--rh-text-2); }
.actions { margin-top: auto; display: flex; flex-direction: column; gap: 10px; }
.actions button {
  color: white;
  font-weight: 600;
  font-size: 15px;
}
.actions .quote {
  width: 100%;
  justify-content: center;
  height: var(--rh-btn-h);
  background: var(--rh-primary);
  border-radius: var(--rh-btn-radius);
}
footer {
  grid-area: footer;
  border-top: 1px solid var(--rh-line);
  padding: 12px 32px;
  color: var(--rh-text-2);
  font-size: 12px;
  overflow-wrap: anywhere;
}
.search-input {
  display: flex;
  gap: 10px;
}
.search-input input {
  min-width: 0;
  flex: 1;
  height: 42px;
  border-radius: var(--rh-radius-s);
  background: var(--rh-bg-page);
  border: 1px solid var(--rh-line);
  padding: 0 12px;
  color: var(--rh-text-1);
}
.results {
  list-style: none;
  margin: 12px 0 0;
  padding: 0;
  max-height: 50vh;
  overflow-y: auto;
}
.result {
  padding: 14px 0;
  border-bottom: 1px solid var(--rh-line);
}
.empty {
  justify-content: center;
  padding: 32px 0;
  font-size: 13px;
  color: var(--rh-text-2);
}
@media (max-width: 760px) {
  .passenger { display: block; padding: 0; }
  .journey {
    grid-template-areas: 'header' 'map' 'plan' 'footer';
    grid-template-columns: minmax(0,1fr);
    grid-template-rows: auto minmax(185px,1fr) auto auto;
    min-height: 100vh;
    min-height: 100dvh;
    border: 0;
    border-radius: 0;
  }
  .topbar { height: 58px; gap: 16px; padding: 0 18px; font-size: 13px; }
  .terminal { display: none; }
  .map { min-height: 180px; }
  .plan { min-height: 0; padding: 14px 18px 18px; gap: 14px; }
  .ticket { padding: 10px; }
  .estimate { font-size: 13px; }
  footer { padding: 12px 18px calc(12px + var(--rh-safe-bottom)); }
}
</style>
