<script setup lang="ts">
import { computed, nextTick, onMounted, onBeforeUnmount, watch, ref } from 'vue';
import { MapCanvas, locate } from '@rh/map';
import { RhButton, RhIcon, RhSheet, RhStops, toast } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { ApiError, get, post, humanize, type CityView, type OrderBrief } from '@rh/api';
import { storeToRefs } from 'pinia';
import { useSession } from '../stores/session';
import { money, cancelRide, channels, pay, type Ride } from '../../../orders/orders';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';

const session = useSession();
const { identity } = storeToRefs(session);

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
const username = ref('');
const password = ref('');
const busy = ref(false);
const current = ref<Ride>();
const demo = ref<RouteInfo & { originLng: number; originLat: number; destLng: number; destLat: number }>();
const cities = ref<CityView[]>([]);
const city = ref('XIAN');
const channel = ref('ALIPAY');
const quote = ref<{ quoteId: string; amountFen: number; routeId: string }>();
const currentMap = computed(() => {
  const r = current.value;
  if (!r?.originLng || !r.destLng) return null;
  return [
    { id: 'start', lng: Number(r.originLng), lat: Number(r.originLat), label: r.originAddress || '上车点', kind: 'pickup' },
    { id: 'end', lng: Number(r.destLng), lat: Number(r.destLat), label: r.destAddress || '目的地', kind: 'dest' },
  ];
});
let timer: number;
let refreshId = 0;
watch([routeInfo, city], () => { quote.value = undefined; }, { flush: 'sync' });

async function recover() {
  const attempt = ++refreshId;
  if (!identity.value) return;
  const order = await get<OrderBrief | null>('/api/order/current');
  const detail = order ? await get<Ride>('/api/order/' + order.orderId + '/detail') : undefined;
  if (attempt !== refreshId || !identity.value) return;
  if (current.value && !detail) {
    clearDestination();
    toast('订单已结束，可在我的行程查看详情', 'info');
  }
  current.value = detail;
  if (detail) quote.value = undefined;
}

async function run(task: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  ++refreshId;
  try { await task(); }
  catch (error) {
    toast(humanize(error), 'error', 4000);
    if (error instanceof ApiError && error.httpStatus === 401 && identity.value) await leave();
    else if (identity.value) await recover().catch(() => {});
  } finally { busy.value = false; }
}

async function init() {
  await recover();
  demo.value = await get<NonNullable<typeof demo.value>>('/api/order/demo-route').catch(() => undefined);
  cities.value = (await get<CityView[]>('/api/cities')).filter(c => c.opened);
  selectNearestCity();
}
function selectNearestCity() {
  let nearest = cities.value[0];
  let min = Infinity;
  for (const item of cities.value) {
    if (item.centerLng == null || item.centerLat == null) continue;
    const distance = (item.centerLng - center.value[0]) ** 2 + (item.centerLat - center.value[1]) ** 2;
    if (distance < min) {
      min = distance;
      nearest = item;
    }
  }
  city.value = nearest?.cityCode ?? '';
}
watch(origin, selectNearestCity, { flush: 'sync' });

async function enter(register: boolean) {
  if (!/^[A-Za-z0-9_]{3,40}$/.test(username.value) || password.value.length < 8) {
    throw new Error('账号需 3 至 40 位字母、数字或下划线，密码至少 8 位');
  }
  await session.signIn(username.value, password.value, register);
  password.value = '';
  await init();
}
async function leave() {
  ++refreshId;
  await session.signOut();
  current.value = undefined;
  quote.value = undefined;
  demo.value = undefined;
  clearDestination();
}
function chooseDemo() {
  const r = demo.value;
  if (!r) return;
  ++routeAttempt;
  routing.value = false;
  setStart({ lng: String(r.originLng), lat: String(r.originLat), name: '西安演示起点', address: '' });
  destination.value = { lng: String(r.destLng), lat: String(r.destLat), name: '西安演示终点', address: '' };
  city.value = 'XIAN';
  routeInfo.value = { ...r, polyline: [[r.originLng, r.originLat], [r.destLng, r.destLat]] };
}
async function getQuote() {
  const route = routeInfo.value;
  const requestedCity = city.value;
  if (!route) return;
  const result = await post<NonNullable<typeof quote.value>>('/api/order/quote', {
    routeId: route.routeId, cityCode: requestedCity, carType: 'ECONOMY',
  });
  if (route === routeInfo.value && requestedCity === city.value) quote.value = result;
}
async function book() {
  const q = quote.value;
  if (!q || !destination.value || q.routeId !== routeInfo.value?.routeId) return;
  try {
    current.value = await post<Ride>('/api/order/add', {
      quoteId: q.quoteId, routeId: q.routeId, carType: 'ECONOMY',
      originAddress: origin.value.name, destAddress: destination.value.name,
    }, { 'Idempotency-Key': 'book-' + q.quoteId });
    quote.value = undefined;
  } catch (error) {
    if (error instanceof ApiError && error.httpStatus === 409) quote.value = undefined;
    throw error;
  }
}
async function dispatch() {
  if (current.value) current.value = await post<Ride>('/api/order/' + current.value.orderId + '/dispatch');
}
async function cancel() {
  if (current.value && await cancelRide(current.value)) await recover();
}
async function checkout() {
  if (!current.value) return;
  await pay(current.value, channel.value);
  current.value = undefined;
  clearDestination();
  toast('支付成功，可在我的行程查看凭证', 'success');
  await recover();
}
onMounted(() => {
  if (identity.value) void run(init);
  timer = window.setInterval(() => {
    if (current.value && !busy.value && !document.hidden) void run(recover);
  }, 4000);
});
onBeforeUnmount(() => { window.clearInterval(timer); ++refreshId; });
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
</script>

<template>
  <main class="passenger">
    <section class="journey">
      <header class="topbar">
        <span class="xj-brand">行间</span>
        <span class="terminal">乘客端</span>
        <strong>{{ current ? '当前订单' : '路线规划' }}</strong>
        <router-link v-if="!identity" to="/login">乘客登录</router-link>
        <router-link v-if="identity" to="/orders">我的行程</router-link>
        <button v-if="identity" :disabled="busy" @click="run(leave)">退出</button>
        <FinanceEntry class="finance" terminal="passenger" :token="identity?.token" :route-id="routeInfo?.routeId">车费与支付</FinanceEntry>
      </header>

      <div v-if="current" class="plan booking" aria-live="polite">
        <small>订单 #{{ current.orderId }}　{{ current.routeId?.startsWith('demo-') ? '西安演示路线' : '' }}</small>
        <h1>{{ current.statusName }}</h1>
        <RhStops>
          <template #origin>{{ current.originAddress }}</template>
          <template #destination>{{ current.destAddress }}</template>
        </RhStops>
        <div class="row">
          <span v-if="current.driverId">司机 #{{ current.driverId }}</span>
          <router-link :to="'/order/' + current.orderId">行程进度与车辆位置 ›</router-link>
        </div>
        <div class="ticket">
          <div class="row"><span>{{ current.status < 6 ? '预计车费' : '行程费用' }}</span><b>{{ money(current.amountFen) }}</b></div>
          <small v-if="current.routeId">按绑定路线结算 · {{ current.distanceMeters / 1000 }} 公里 · {{ current.durationMinutes }} 分钟</small>
        </div>
        <template v-if="current.status === 1 && current.dispatchStatus === 'FAILED' && current.routeId">
          <p>暂时没有司机接单。可在司机上线后重新派单。</p>
          <RhButton :loading="busy" @click="run(dispatch)">重新派单</RhButton>
        </template>
        <p v-else-if="current.status === 1 && current.dispatchStatus === 'REASSIGNING'">司机未响应，正在尝试联系其他司机…</p>
        <p v-else-if="current.status === 1">正在等待司机接单…</p>
        <template v-if="current.status === 7">
          <small v-if="!current.routeId">旧版演示订单，仅模拟付款，不计入钱包</small>
          <select v-else v-model="channel" aria-label="支付方式"><option v-for="(name,c) in channels" :key="c" :value="c">{{ name }}</option></select>
          <RhButton :loading="busy" @click="run(checkout)">模拟支付 {{ money(current.amountFen) }}</RhButton>
        </template>
        <div class="row">
          <button :disabled="busy" @click="run(recover)">刷新进度</button>
          <button v-if="current.canCancel" :disabled="busy" @click="run(cancel)">免费取消</button>
        </div>
      </div>
      <div v-else class="plan">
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
            <img src="../../../d/src/brand/car.webp" alt="" width="79" height="31" />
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

        <form v-if="!identity" class="booking" @submit.prevent="run(() => enter(false))">
          <input v-model.trim="username" autocomplete="username" placeholder="乘客账号 · 字母、数字或下划线" required minlength="3" maxlength="40" />
          <input v-model="password" type="password" autocomplete="current-password" placeholder="密码 · 至少 8 位" required minlength="8" maxlength="72" />
          <RhButton :loading="busy">登录叫车</RhButton>
          <button type="button" :disabled="busy" @click="run(() => enter(true))">注册乘客并进入</button>
        </form>
        <div v-else class="booking">
          <div class="row">
            <select v-model="city" aria-label="运营城市" :disabled="busy || routeInfo?.routeId === demo?.routeId && !!demo">
              <option v-for="c in cities" :key="c.cityCode" :value="c.cityCode">{{ c.name }} · 经济型</option>
            </select>
            <button v-if="demo && cities.some(c => c.cityCode === 'XIAN')" :disabled="busy" @click="chooseDemo">西安演示路线</button>
          </div>
          <button v-if="!cities.length" :disabled="busy" @click="run(init)">刷新运营城市</button>
          <small v-if="routeInfo">按所选路线的里程和时长结算</small>
          <RhButton v-if="quote" :loading="busy" @click="run(book)">确认叫车　{{ money(quote.amountFen) }}</RhButton>
          <RhButton v-else-if="routeInfo" :loading="busy" @click="run(getQuote)">预估车费</RhButton>
          <RhButton v-else-if="destination" :loading="routing" @click="planRoute">重新规划路线</RhButton>
          <RhButton v-else @click="openSearch(false)">选择目的地 <RhIcon name="arrow" /></RhButton>
        </div>
      </div>
      <div v-if="(current?.routeId || routeInfo?.routeId) === 'demo-xian-01'" class="map demo-map">
        <svg viewBox="0 0 600 360" role="img" aria-label="西安演示路线示意图">
          <defs>
            <pattern id="streets" width="102" height="78" patternUnits="userSpaceOnUse" patternTransform="rotate(-12)">
              <rect width="102" height="78" fill="#fffcf6"/>
              <rect x="3" y="3" width="96" height="72" rx="5" fill="#ebe9e2"/>
              <path d="M40 0v78M0 40h102" stroke="#f8f7f2" stroke-width="3"/>
            </pattern>
          </defs>
          <rect width="600" height="360" fill="url(#streets)"/>
          <path d="M-20 280Q200 134 355 194T630 134" fill="none" stroke="#c6e1e4" stroke-width="24"/>
          <path d="M118 76L230 52L255 163L355 142L383 272L492 249" fill="none" stroke="white" stroke-width="13" stroke-linejoin="round"/>
          <path d="M118 76L230 52L255 163L355 142L383 272L492 249" fill="none" stroke="var(--rh-primary)" stroke-width="6" stroke-linejoin="round"/>
          <g fill="#202b2b" stroke="white" stroke-width="4"><circle cx="118" cy="76" r="10"/><circle cx="492" cy="249" r="10" fill="var(--rh-primary)"/></g>
          <g text-anchor="middle" font-size="17" font-weight="600" fill="#242424"><text x="118" y="110">演示起点</text><text x="492" y="284">演示终点</text></g>
        </svg>
        <span>西安 · 演示路线示意图</span>
      </div>
      <MapCanvas v-else class="map" :center="currentMap ? [currentMap[0].lng, currentMap[0].lat] : center"
        :markers="currentMap || markers" :polyline="current && current.routeId !== routeInfo?.routeId ? [] : routeInfo?.polyline ?? []" :zoom="14" />
      <footer>
        <RhIcon name="map" :size="16" />
        <span v-if="current">订单进度每 4 秒更新</span>
        <span v-else-if="routeInfo">路线编号　{{ routeInfo.routeId }}</span>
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
.demo-map { position: relative; overflow: hidden; background: #ebe9e2; }
.demo-map svg { position: absolute; inset: 0; width: 100%; height: 100%; }
.demo-map span { position: absolute; left: 14px; bottom: 12px; background: #ffffffdf; padding: 6px 10px; font-size: 12px; border-radius: 6px; }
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
.booking { display: flex; flex-direction: column; gap: 14px; font-size: 14px; }
.booking input, .booking select { min-width: 0; font: inherit; color: inherit; background: white; border: 1px solid var(--rh-line); border-radius: 8px; padding: 11px; }
.booking b, .booking a, .topbar a { color: var(--rh-primary); text-decoration: none; }
.booking b { font-size: 20px; }
.booking small { color: var(--rh-text-2); line-height: 1.6; }
.booking p { margin: 0; line-height: 1.6; }
.topbar { flex-wrap: wrap; }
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
  .topbar { height: auto; min-height: 58px; gap: 12px; }
  .map { min-height: 180px; }
  .plan { min-height: 0; padding: 14px 18px 18px; gap: 14px; }
  .ticket { padding: 10px; }
  .estimate { font-size: 13px; }
  footer { padding: 12px 18px calc(12px + var(--rh-safe-bottom)); }
}
</style>
