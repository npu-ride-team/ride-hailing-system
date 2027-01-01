<script setup lang="ts">
import { displayStop } from '@rh/tokens';
import { computed, ref, watch, onUnmounted, nextTick } from 'vue';
import { useRouter } from 'vue-router';
import { MapCanvas, locate, amapConfigured } from '@rh/map';
import { RhButton, RhIcon, RhSheet, RhStops } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import {
  useBooking,
  tripStates,
  vehicleNames,
  canCancel,
  awaitingResult,
  historyUrl,
  canPay,
  paymentHint,
} from '../useBooking';
import { useMapTrip } from '../useMapTrip';
import ReservationPanel from './ReservationPanel.vue';
import { beijingTime, reservationTimeIssue } from '../useReservations';
import LiveFare from './LiveFare.vue';
import FareChoices from './FareChoices.vue';
import type { SavedPlace } from '../useBooking';
import TrackDiagram from './TrackDiagram.vue';
import DriverCard from './DriverCard.vue';
import RoutePreferences from './RoutePreferences.vue';
import SafetyCard from './SafetyCard.vue';
import PlacePreview from './PlacePreview.vue';

const router = useRouter();
const integrated = import.meta.env.BASE_URL === '/passenger/';
const mapConfigured = amapConfigured();
const mapUnavailable = ref(!mapConfigured);

const {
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
  resetMap,
  routeMode,
  previewPlace,
  previewEntrances,
  previewLoading,
  previewHint,
  relocate,
  openSearch,
  search,
  composeStart,
  composeEnd,
  submitSearch,
  selectPlace,
  closePreview,
  pick,
  swapStops,
  planRoute,
  clearDestination,
} = useMapTrip(locate);
const {
  passenger,
  hasSession,
  busy,
  error,
  syncError,
  cities,
  city,
  vehicles,
  vehicle,
  fares,
  quote,
  current,
  unpaid,
  waitingPlan,
  request,
  usePin,
  due,
  reservations,
  pendingReservation,
  reservationBusy,
  reservationError,
  reservationLoading,
  reservationCheck,
  noMatch,
  checkReservation,
  cancelReservation,
  returnToReservations,
  scheduleList,
  dispatchHint,
  cancelledByOther,
  track,
  canBook,
  login,
  logout,
  restore,
  refresh,
  estimate,
  orderAction,
  reloadFares,
  changeCity,
  saved,
  savePlace,
  removePlace,
} = useBooking(routeInfo, origin, destination, integrated ? routeMode : undefined);
// 记住本次会话正在跟踪的行程。它结束或取消后，旧账单仍可手动打开。
const lastTripId = ref<number>();
watch(
  [passenger, current],
  ([user, order], [previous]) => {
    if (user?.id !== previous?.id) lastTripId.value = undefined;
    if (user && order) lastTripId.value = order.id;
  },
  { flush: 'sync' },
);
watch(
  () => (current.value?.status === 'ARRIVED' ? current.value.id : undefined),
  (id) => {
    if (id !== undefined) void router.replace('/track/' + id);
  },
);
// refresh 依次写入当前行程和未结订单，等同一批更新完成后再决定跳转目标。
watch(
  () => {
    if (current.value || !passenger.value) return;
    if (lastTripId.value === undefined && unpaid.value.length !== 1) return;
    const due =
      lastTripId.value === undefined ? unpaid.value[0] : unpaid.value.find((order) => order.id === lastTripId.value);
    return due && canPay(due) && !awaitingResult(due) ? due.id : undefined;
  },
  (id) => {
    if (id !== undefined) location.replace('/finance.html?orderId=' + id);
  },
);
const pin = ref(''),
  shareLink = ref(''),
  extraHint = ref('');
const cells = ref<{ lng: number; lat: number; idle: number }[]>([]);
const nearby = computed(() =>
  cells.value.filter(
    (c) => hasOrigin.value && Math.hypot((c.lng - center.value[0]) * 92, (c.lat - center.value[1]) * 111) < 5,
  ),
);
function chooseRoute(mode: string) {
  if (busy.value || routing.value || mode === routeMode.value) return;
  routeMode.value = mode;
  // planRoute clears the old route synchronously, which invalidates quotes.
  void planRoute();
}
function confirmCancel() {
  const order = current.value;
  if (busy.value || !order || !canCancel(order.status)) return;
  if (!window.confirm('确认取消订单 #' + order.id + '？取消后无法恢复。')) return;
  void orderAction('cancel');
}
async function safety(action: string) {
  const id = current.value?.id;
  if (!id) return;
  try {
    const data = await request<{ pin?: string; secret?: string }>('travel/' + id + '/' + action, {});
    if (current.value?.id !== id) return;
    if (action.startsWith('pin')) pin.value = data.pin || '';
    else shareLink.value = data.secret ? location.origin + '/safe.html#' + data.secret : '';
    extraHint.value = action.endsWith('revoke=true') ? '分享已撤销' : '';
  } catch (e) {
    extraHint.value = String(e);
  }
}
async function extras() {
  const code = city.value,
    uid = passenger.value?.id;
  if (!passenger.value) return;
  void scheduleList();
  if (!code) return;
  if (!current.value || current.value.status === 'WAITING') {
    const rows = await request<typeof cells.value>('travel/area?city=' + encodeURIComponent(code)).catch(() => []);
    if (city.value === code && passenger.value?.id === uid) cells.value = rows;
  }
}
watch(
  [city, passenger],
  () => {
    cells.value = [];
    viaCity.value = city.value;
    void extras();
  },
  { immediate: true },
);
watch(
  () => [current.value?.id, current.value?.status].join('/'),
  () => {
    pin.value = '';
    shareLink.value = '';
    extraHint.value = '';
    void safety('pin');
    void extras();
  },
  { immediate: true },
);
const extraTimer = setInterval(() => {
  if (!document.hidden) {
    clock.value = Date.now();
    void extras();
  }
}, 15000);
onUnmounted(() => clearInterval(extraTimer));
let requested = new URLSearchParams(location.search).get('destination')?.slice(0, 50);
watch([passenger, busy, city, current], async () => {
  if (!requested || !passenger.value || busy.value || !city.value || current.value) return;
  const query = requested;
  requested = undefined;
  history.replaceState(null, '', location.pathname);
  await openSearch(false, false, cityName.value);
  keyword.value = query;
  await search(cityName.value);
});
const pickupEstimate = computed(() => {
  const o = current.value,
    fix = lastFix.value;
  if (!fix || !o || !['ACCEPTED', 'PICKING_UP'].includes(o.status) || o.origin_lng == null || o.origin_lat == null)
    return '';
  const km = Math.hypot((Number(fix.lng) - o.origin_lng) * 92, (Number(fix.lat) - o.origin_lat) * 111);
  return (
    '距上车点直线约 ' +
    km.toFixed(1) +
    ' 公里，按时速 25 公里估计约 ' +
    Math.max(1, Math.ceil(km * 2.4)) +
    ' 分钟，未计路况'
  );
});
const searchCity = ref('');
const foundCities = computed(() =>
  cities.value.filter((c) => (c.code + c.name).toLowerCase().includes(searchCity.value.trim().toLowerCase())),
);
const cityPlaces = computed(() => saved.value.filter((p) => p.city_code === city.value));
const placeLabel = ref('家');
const saveEnd = ref(true);
function choosePlace(place: SavedPlace, start: boolean) {
  editingOrigin.value = start;
  pick({ name: displayStop(place.address), address: '', lng: String(place.lng), lat: String(place.lat) });
}
const targetPlace = new URLSearchParams(location.search).get('place');
let carried = false;
watch([saved, cities, busy, current], () => {
  if (!targetPlace || carried || busy.value || current.value || !cities.value.length) return;
  const place = saved.value.find((p) => String(p.id) === targetPlace);
  if (!place || !cities.value.some((c) => c.code === place.city_code)) return;
  carried = true;
  if (city.value !== place.city_code) {
    city.value = place.city_code;
    changeCity();
  }
  void nextTick(() => choosePlace(place, false));
  history.replaceState(history.state, '', location.pathname);
});
function storePlace() {
  if (cityPlaces.value.some((p) => p.label === placeLabel.value.trim()) && !confirm('替换同名地址？')) return;
  void savePlace(placeLabel.value, saveEnd.value);
}
const lastFix = computed(() => track.value?.points.at(-1));
const trace = computed<[number, number][]>(() => track.value?.points.map((p) => [Number(p.lng), Number(p.lat)]) ?? []);
function splitStop(text?: string): [string, string] {
  const value = displayStop(text).trim();
  // 兼容历史订单中旧版的站名和地址分隔符。
  const parts = /^(.*?)　(.+)$/.exec(value);
  return parts ? [parts[1], parts[2]] : [value, ''];
}
const originParts = computed(() => splitStop(current.value?.origin_name));
const destinationParts = computed(() => splitStop(current.value?.destination_name));
const planned = computed(() => !current.value || current.value.status === 'WAITING');
const mapLine = computed(() =>
  planned.value ? ((current.value ? waitingPlan.value : routeInfo.value)?.polyline ?? []) : trace.value,
);
const bookReady = computed(() => canBook.value && !!routeInfo.value && !locating.value);
const compared = computed(() => Object.keys(fares.value).length > 1);
const username = ref('');
const password = ref('');
const loginOpen = ref(false);
async function signIn() {
  await login(username.value, password.value);
  password.value = '';
  if (passenger.value) loginOpen.value = false;
}
const money = (amount: number) => '¥' + Number(amount).toFixed(2);
const mapCenter = computed<[number, number]>(() => {
  const o = current.value;
  const area = cities.value.find((c) => c.code === city.value);
  if (!o && !hasOrigin.value && area?.lng && area?.lat) return [area.lng, area.lat];
  return o && o.origin_lng != null && o.origin_lat != null ? [o.origin_lng, o.origin_lat] : center.value;
});
const cityName = computed(() => cities.value.find((c) => c.code === city.value)?.name);

const markers = computed(() => {
  const o = current.value;
  if (o) {
    if (o.origin_lng == null || o.origin_lat == null || o.dest_lng == null || o.dest_lat == null) return [];
    const stops = [
      {
        id: 'start',
        lng: o.origin_lng,
        lat: o.origin_lat,
        label: '上车点　' + displayStop(o.origin_name),
        kind: 'pickup',
      },
      {
        id: 'end',
        lng: o.dest_lng,
        lat: o.dest_lat,
        label: '下车点　' + displayStop(o.destination_name),
        kind: 'dest',
      },
    ];
    const fix = lastFix.value;
    if (fix)
      stops.push({ id: 'driver', lng: Number(fix.lng), lat: Number(fix.lat), label: '司机上报位置', kind: 'driver' });
    return stops;
  }
  const points = hasOrigin.value
    ? [
        {
          id: 'start',
          lng: center.value[0],
          lat: center.value[1],
          label: '上车点　' + origin.value.name,
          kind: 'pickup',
        },
      ]
    : [];
  const dest = destination.value;
  if (dest)
    points.push({
      id: 'end',
      lng: Number(dest.lng),
      lat: Number(dest.lat),
      label: '下车点　' + dest.name,
      kind: 'dest',
    });
  via.value.forEach((p, i) =>
    points.push({ id: 'via' + i, lng: +p.lng, lat: +p.lat, label: '途经 ' + p.name, kind: 'dest' }),
  );
  nearby.value.forEach((p, i) =>
    points.push({ id: 'near' + i, lng: p.lng, lat: p.lat, label: p.idle + ' 辆空闲车（区域）', kind: 'driver' }),
  );
  return points;
});
const diagramMarkers = computed(() =>
  markers.value.map((point) => ({
    ...point,
    label:
      point.id.startsWith('near') || point.id.startsWith('via')
        ? point.label
        : point.kind === 'pickup'
          ? '上车点'
          : point.kind === 'dest'
            ? '目的地'
            : '司机上报',
  })),
);

watch(city, (next, previous) => {
  if (previous && previous !== next) resetMap();
});
watch(
  () => current.value?.id,
  (id) => {
    if (id) resetMap();
  },
);
let triedLocate = false;
watch(
  [passenger, busy, current],
  () => {
    if (!passenger.value) {
      triedLocate = false;
      return;
    }
    if (!triedLocate && !current.value && !busy.value && !hasOrigin.value && !locating.value) {
      triedLocate = true;
      void relocate();
    }
  },
  { immediate: true },
);
const clock = ref(Date.now());
const scheduling = ref(false);
const scheduleLocked = computed(() => busy.value || reservationBusy.value || !!reservationCheck.value);
const timeIssue = computed(() => (due.value ? reservationTimeIssue(due.value, clock.value) : ''));
const isScheduling = computed(() => scheduling.value || !!due.value);
function chooseTime(minutes: number) {
  clock.value = Date.now();
  due.value = minutes ? beijingTime((Math.ceil(clock.value / 60000) + minutes) * 60000) : '';
  if (!minutes) scheduling.value = false;
}
watch(passenger, () => {
  scheduling.value = false;
});
watch([reservationError, () => pendingReservation.value?.quote_id], async ([issue, key], [previous, oldKey]) => {
  if ((issue && issue !== previous) || (key && key !== oldKey && due.value === '' && scheduling.value)) {
    await nextTick();
    document.getElementById('reservation-panel')?.scrollIntoView({ block: 'nearest' });
  }
});
watch(due, (value, prior) => {
  if (!value && prior && !quote.value) scheduling.value = false;
});
</script>

<template>
  <main class="passenger" :class="{ integrated }">
    <section class="journey">
      <header v-if="!integrated" class="topbar">
        <span class="xj-brand">行间</span>
        <span class="terminal">乘客端</span>
        <strong>{{ current ? '当前行程' : '路线规划' }}</strong>
        <a v-if="passenger" class="history" href="/history.html">我的订单</a>
        <a v-if="passenger" href="/finance.html">我的钱包</a>
      </header>

      <div class="plan">
        <div v-if="!integrated" class="row identity">
          <template v-if="passenger">
            <a href="/account.html">{{ passenger.nickname || passenger.username }}</a>
            <button class="clear" :disabled="busy" @click="logout">退出登录</button>
          </template>
          <template v-else-if="hasSession">
            <button :disabled="busy" @click="restore">{{ busy ? '正在恢复登录…' : '重新连接' }}</button>
            <button class="clear" :disabled="busy" @click="logout">退出登录</button>
          </template>
          <template v-else>
            <button @click="loginOpen = !loginOpen">{{ loginOpen ? '收起登录' : '乘客登录' }}</button>
            <a href="/login.html">注册账号</a>
          </template>
        </div>
        <a v-else-if="!hasSession" href="/login.html">重新登录</a>
        <form v-if="!integrated && loginOpen && !hasSession" id="passenger-login" @submit.prevent="signIn">
          <input
            v-model.trim="username"
            required
            name="username"
            aria-label="用户名"
            placeholder="用户名"
            autocomplete="username"
          />
          <input
            v-model="password"
            required
            name="password"
            type="password"
            aria-label="密码"
            placeholder="密码"
            autocomplete="current-password"
          />
          <RhButton size="normal" :loading="busy">登录</RhButton>
        </form>
        <p v-if="error" role="alert">{{ error }}</p>
        <div v-if="syncError" role="alert">
          {{ syncError }} <button :disabled="busy" @click="refresh">刷新订单</button>
        </div>
        <div v-if="cancelledByOther" class="ticket row" role="status">
          <a :href="historyUrl(cancelledByOther)">订单 #{{ cancelledByOther }} 已取消，查看详情</a>
          <button class="clear" @click="cancelledByOther = null">知道了</button>
        </div>
        <section v-if="current" id="active-order" class="ticket" aria-live="polite">
          <div class="row">
            <b>{{ tripStates[current.status] }}</b>
            <a :href="historyUrl(current.id)">订单 #{{ current.id }}</a>
          </div>
          <DriverCard v-if="current.driver_id" :order="current" />
          <RhStops class="trip-stops">
            <template #origin>
              <span class="stop-text">
                <b>{{ originParts[0] }}</b>
                <small v-if="originParts[1]">{{ originParts[1] }}</small>
              </span>
            </template>
            <template #destination>
              <span class="stop-text">
                <b>{{ destinationParts[0] }}</b>
                <small v-if="destinationParts[1]">{{ destinationParts[1] }}</small>
              </span>
            </template>
          </RhStops>
          <dl class="trip-info">
            <div v-if="current.city">
              <dt>城市</dt>
              <dd>{{ current.city }}</dd>
            </div>
            <div v-if="current.vehicle_type">
              <dt>服务</dt>
              <dd>{{ vehicleNames[current.vehicle_type] || current.vehicle_type }}</dd>
            </div>
            <div>
              <dt>里程</dt>
              <dd>{{ current.distance_km }} 公里</dd>
            </div>
            <div>
              <dt>预估</dt>
              <dd>{{ money(current.amount) }}</dd>
            </div>
          </dl>
          <p v-if="current.status === 'WAITING' && dispatchHint">{{ dispatchHint }}</p>
          <div v-if="pin" class="extra"
            >乘车码 <strong>{{ pin }}</strong
            >　上车后再告知司机 <button @click="safety('pin?reset=true')">换码</button></div
          >
          <details class="extra" v-if="current.status === 'IN_PROGRESS' || canCancel(current.status)">
            <summary>行程安全中心</summary>
            <p>仅分享城市与进度，1 小时后或行程结束即失效。本机链接需在本机打开。</p>
            <button @click="safety('share?revoke=false')">生成新链接</button>
            <button @click="safety('share?revoke=true')">撤销分享</button>
            <input v-if="shareLink" readonly :value="shareLink" @click="($event.target as HTMLInputElement).select()" />
            <p>{{ extraHint }}</p>
            <SafetyCard :order="current" />
            <a href="/account.html#emergency">紧急联系人</a>
          </details>
          <p v-if="pickupEstimate">{{ pickupEstimate }}</p>
          <LiveFare v-if="current.status === 'IN_PROGRESS'" :id="current.id" />
          <a
            v-if="current.driver_id"
            id="report-trip"
            class="report-link"
            :href="'/journey.html?id=' + current.id + '#reportPanel'"
            >上报异常 →</a
          >
          <p v-if="lastFix">司机最近上报 {{ new Date(lastFix.collectedAt).toLocaleTimeString('zh-CN') }}</p>
          <router-link id="track-trip" :to="'/track/' + current.id">查看进度与车辆轨迹 →</router-link>
          <div class="row" v-if="canCancel(current.status)">
            <RhButton
              v-if="current.status === 'WAITING' && current.origin_lng != null"
              id="redispatch-trip"
              size="normal"
              :disabled="busy"
              @click="orderAction('redispatch')"
              >重新匹配</RhButton
            >
            <RhButton id="cancel-trip" type="ghost" size="normal" :disabled="busy" @click="confirmCancel"
              >取消订单</RhButton
            >
          </div>
        </section>
        <div v-for="o in unpaid" :key="o.id" class="ticket row">
          <div>
            <a :href="historyUrl(o.id)">订单 #{{ o.id }}</a>
            <small>{{ displayStop(o.origin_name) }} → {{ displayStop(o.destination_name) }}</small>
            <small v-if="paymentHint(o)">{{ paymentHint(o) }}</small>
          </div>
          <a v-if="canPay(o)" class="pay-order" :href="'/finance.html?orderId=' + o.id"
            >{{ awaitingResult(o) ? '查询结果' : '去支付' }} {{ money(o.amount) }}</a
          >
          <router-link v-else :to="'/track/' + o.id">查看进度</router-link>
        </div>
        <ReservationPanel
          v-if="passenger && (reservations.length || reservationError || reservationCheck)"
          :rows="reservations"
          :error="reservationError"
          :busy="reservationBusy || (busy && !reservationCheck)"
          :loading="reservationLoading"
          :needs-check="!!reservationCheck"
          :no-match="noMatch"
          @check="checkReservation"
          @cancel="cancelReservation"
          @back="returnToReservations"
          @refresh="scheduleList"
        />
        <template v-if="!current">
          <details v-if="passenger" class="shortcuts">
            <summary>城市和常用地址</summary>
            <input v-model="searchCity" type="search" placeholder="输入城市名称或编码" aria-label="搜索开通城市" />
            <div class="row" v-if="searchCity">
              <button
                v-for="c in foundCities"
                :key="c.code"
                :disabled="busy"
                @click="
                  city = c.code;
                  changeCity();
                  searchCity = '';
                "
                >{{ c.name }}</button
              >
              <small v-if="!foundCities.length">暂无匹配的已开通城市</small>
            </div>
            <div v-for="p in cityPlaces" :key="p.id">
              <small>{{ p.label }}　{{ displayStop(p.address) }}</small>
              <div class="row">
                <button @click="choosePlace(p, true)">设为起点</button>
                <button @click="choosePlace(p, false)">设为终点</button>
                <button :disabled="busy" @click="removePlace(p.id)">移除</button>
              </div>
            </div>
            <form class="row" @submit.prevent="storePlace">
              <input
                v-model="placeLabel"
                aria-label="常用地址名称"
                required
                maxlength="18"
                placeholder="家、学校或公司"
              />
              <select v-model="saveEnd" aria-label="保存哪个地点"
                ><option :value="false">上车点</option
                ><option :value="true">目的地</option></select
              >
              <button :disabled="busy || (saveEnd ? !destination : !hasOrigin)">保存地址</button>
            </form>
          </details>
          <div v-if="passenger" class="row fares">
            <select id="fare-city" v-model="city" aria-label="出发城市" :disabled="busy" @change="changeCity">
              <option v-for="c in cities" :key="c.code" :value="c.code">{{ c.name }}</option>
            </select>
            <select
              v-if="!compared"
              id="fare-vehicle"
              v-model="vehicle"
              aria-label="首选车型"
              :disabled="busy || !vehicle"
            >
              <option v-if="!vehicles.length" value="">暂无可用车型</option>
              <option v-for="v in vehicles" :key="v" :value="v">{{ vehicleNames[v] }}</option>
            </select>
          </div>
          <div class="row">
            <h1><RhIcon name="navigate" /> {{ isScheduling ? '预约出发' : '现在出发' }}</h1>
            <button id="locate-pickup" class="locate" :disabled="locating || busy" @click="relocate()">
              <RhIcon name="locate" :size="16" /> {{ locating ? '定位中' : '重新定位' }}
            </button>
          </div>
          <RhStops>
            <template #origin>
              <button id="map-origin" class="stop" :disabled="busy" @click="openSearch(true, false, cityName)">
                {{ origin.name || '选择上车点' }}
                <small>{{
                  origin.accuracy != null
                    ? '定位精度约 ' + Math.ceil(origin.accuracy) + ' 米'
                    : origin.address || '上车点'
                }}</small>
              </button>
            </template>
            <template #destination>
              <button id="map-destination" class="stop" :disabled="busy" @click="openSearch(false, false, cityName)">
                {{ destination?.name || '想去哪里？' }} <small>{{ destination?.address || '下车点' }}</small>
              </button>
            </template>
            <template #action>
              <button
                class="swap"
                aria-label="交换起终点"
                :disabled="busy || !hasOrigin || !destination"
                @click="swapStops"
              >
                <RhIcon name="swap" :size="16" />
              </button>
            </template>
          </RhStops>
          <RoutePreferences
            v-if="integrated && passenger"
            :mode="routeMode"
            :disabled="busy || routing"
            :origin="origin"
            :destination="destination"
            :via="via"
            :city="city"
            :vehicle="vehicle"
            :route="routeInfo"
            :quote="quote"
            @select="chooseRoute"
          />
          <p v-if="locationHint" id="location-hint" class="map-hint" role="status">
            {{ locationHint }}请搜索并选择上车点，或重新定位。
          </p>
          <p v-if="routeHint" class="map-hint" role="alert">{{ routeHint }}</p>

          <div v-if="passenger && hasOrigin" class="extra">
            附近约 5 公里内空闲车辆 {{ nearby.reduce((n, c) => n + c.idle, 0) }} 辆（区域估算）
            <div v-for="(v, i) in via" :key="i"
              >途经 {{ i + 1 }}　{{ v.name }}
              <button
                :disabled="busy"
                @click="
                  via.splice(i, 1);
                  planRoute();
                "
                >移除</button
              ></div
            >
            <button v-if="destination && via.length < 3" :disabled="busy" @click="openSearch(false, true, cityName)"
              >＋ 添加途经点</button
            >
          </div>
          <div v-if="quote" class="extra">
            <label><input type="checkbox" v-model="usePin" :disabled="scheduleLocked" /> 上车核对四位乘车码</label>
            <details
              id="schedule-options"
              :open="scheduling"
              @toggle="scheduling = ($event.target as HTMLDetailsElement).open"
            >
              <summary>{{ due ? '预约发单 ' + due.replace('T', ' ') : '预约叫车' }}</summary>
              <p id="schedule-hint">北京时间，提前 1 分钟至 24 小时预约。到时开始匹配司机，预估价上涨时不发单。</p>
              <p v-if="pendingReservation" class="time-error">已有待发单预约，请先取消原预约。</p>
              <div v-else class="quick-times">
                <button
                  type="button"
                  v-for="minutes in [10, 30, 60]"
                  :key="minutes"
                  :disabled="scheduleLocked"
                  @click="chooseTime(minutes)"
                >
                  {{ minutes === 60 ? '1 小时后' : minutes + ' 分钟后' }}
                </button>
              </div>
              <input
                v-if="!pendingReservation"
                id="reservation-time"
                type="datetime-local"
                v-model="due"
                :disabled="scheduleLocked"
                aria-label="预约发单时间（北京时间）"
                aria-describedby="schedule-hint schedule-error"
                :aria-invalid="!!timeIssue"
                @input="clock = Date.now()"
              />
              <p id="schedule-error" role="status" class="time-error">{{ timeIssue }}</p>
              <button type="button" class="immediate" @click="chooseTime(0)" :disabled="scheduleLocked"
                >改为立即叫车</button
              >
            </details>
          </div>
          <div class="ticket" aria-live="polite">
            <div class="row">
              <img src="../../../d/src/brand/car.webp" alt="" width="79" height="31" />
              <div>
                <b>高德驾车路线</b>
                <small>{{
                  routing
                    ? '正在规划路线…'
                    : routeInfo
                      ? '预计行程'
                      : destination && hasOrigin
                        ? '路线暂不可用'
                        : '选好地点后查看距离和时间'
                }}</small>
              </div>
              <button v-if="destination" class="clear" :disabled="busy" @click="clearDestination">清除</button>
            </div>
            <div v-if="routeInfo" class="estimate">
              <span><RhIcon name="route" /> {{ formatDistance(routeInfo.distanceMeters) }}</span>
              <span><RhIcon name="clock" /> 约 {{ formatDuration(routeInfo.durationSeconds) }}</span>
            </div>
          </div>

          <FareChoices v-if="compared" v-model="vehicle" :fares="fares" :disabled="!bookReady" @retry="estimate" />
          <p v-else-if="fares[vehicle]?.issue" role="alert">{{ fares[vehicle].issue }}</p>
          <div v-else-if="quote" class="row amount" aria-live="polite">
            <strong>预估 {{ money(quote.amount) }}</strong>
            <small>有效至 {{ new Date(quote.expires_at).toLocaleTimeString('zh-CN', { hour12: false }) }}</small>
          </div>
          <small v-if="quote?.details" class="breakdown">
            <span>起步 {{ money(quote.details.base) }}（含 {{ quote.details.includedKm }} 公里）</span>
            <span>里程 {{ money(quote.details.mileage) }}</span>
            <span>时长 {{ money(quote.details.time) }}</span>
            <span>规则 V{{ quote.details.ruleVersion }}</span>
          </small>
          <div class="actions">
            <template v-if="routeInfo">
              <RhButton v-if="!hasSession && !integrated" @click="loginOpen = true">登录后预估车费</RhButton>
              <RhButton v-else-if="!passenger" :loading="busy" @click="restore">恢复登录</RhButton>
              <RhButton v-else-if="!vehicle" :loading="busy" @click="reloadFares">重新获取车型</RhButton>
              <RhButton v-else-if="!quote" id="quote-trip" :disabled="!bookReady" @click="estimate">
                {{ fares[vehicle] ? '重新预估' : vehicles.length > 1 ? '查看各车型预估价' : '预估车费' }}
              </RhButton>
              <RhButton
                v-else
                id="book-trip"
                :disabled="
                  !bookReady || scheduleLocked || !!timeIssue || (isScheduling && (!due || !!pendingReservation))
                "
                @click="orderAction('book')"
              >
                {{
                  reservationCheck ? '请先核对预约' : isScheduling ? (due ? '确认预约' : '请选择时间') : '确认叫车'
                }}　{{ vehicleNames[quote.carType] }} {{ money(quote.amount) }}
              </RhButton>
            </template>
            <RhButton v-else-if="!hasOrigin" :disabled="busy" @click="openSearch(true, false, cityName)"
              >搜索上车点 <RhIcon name="arrow"
            /></RhButton>
            <RhButton v-else-if="destination && !routeInfo" :loading="routing" @click="planRoute">
              {{ routing ? '正在规划' : '重新规划路线' }}
            </RhButton>
            <RhButton v-else @click="openSearch(false, false, cityName)">
              {{ destination ? '更换目的地' : '选择目的地' }} <RhIcon name="arrow" />
            </RhButton>
          </div>
        </template>
      </div>
      <TrackDiagram
        v-if="mapUnavailable && markers.length"
        class="map"
        :markers="diagramMarkers"
        :path="mapLine"
        :planned="planned"
      />
      <div v-else-if="mapUnavailable" class="map missing-map">
        <RhIcon name="map" :size="34" />
        <strong>{{ mapConfigured ? '高德底图加载失败' : '尚未配置高德底图' }}</strong>
        <span>可搜索地点，使用服务端返回的路线。</span>
      </div>
      <MapCanvas
        v-else
        class="map"
        :center="mapCenter"
        :markers="markers"
        :polyline="mapLine"
        :zoom="14"
        :overview="planned ? 'plan' : 'trace'"
        @error="mapUnavailable = true"
        @ready="mapUnavailable = false"
      />
      <footer>
        <RhIcon name="map" :size="16" />
        <span v-if="mapUnavailable" id="map-config-hint" role="status">
          {{
            current
              ? '底图暂不可用，可在「我的订单」查看最新进度。'
              : '底图暂不可用。可尝试搜索上车点和目的地，核对地址与路线后再叫车。'
          }}
        </span>
        <span v-else-if="current && waitingPlan && mapLine.length > 1">图中为叫车时的规划路线，等待司机接单。</span>
        <span v-else-if="current && trace.length > 1">蓝线为司机上报的行驶轨迹。</span>
        <span v-else-if="current">订单状态自动更新，可在「我的订单」查看详情。</span>
        <span v-else-if="routeInfo">请确认上车点和目的地后叫车。</span>
        <span v-else>可搜索地点设置上车点和下车点</span>
      </footer>
    </section>

    <RhSheet v-model="sheetVisible" :title="adding ? '添加途经点' : editingOrigin ? '选择上车点' : '选择目的地'">
      <PlacePreview
        v-if="previewPlace"
        :place="previewPlace"
        :entrances="previewEntrances"
        :loading="previewLoading"
        :hint="previewHint"
        @select="pick"
        @back="closePreview"
      />
      <template v-else>
        <form class="search-input" @submit.prevent="submitSearch(cityName)">
          <input
            ref="searchInput"
            v-model="keyword"
            type="search"
            aria-label="搜索地点"
            placeholder="搜索地址、地标、小区"
            enterkeyhint="search"
            @compositionstart="composeStart()"
            @compositionend="composeEnd()"
          />
          <RhButton size="normal" :block="false" :loading="searching">搜索</RhButton>
        </form>
        <p v-if="searchHint" role="alert">{{ searchHint }}</p>
        <ul class="results">
          <li v-for="place in results" :key="place.name + place.lng + place.lat">
            <button class="result" @click="selectPlace(place, cityName)">
              <RhIcon name="pin" />
              <span
                >{{ place.name }}<small>{{ place.address }}</small></span
              >
            </button>
          </li>
          <li v-if="!results.length && !searchHint" class="empty">
            <RhIcon name="search" /> {{ searching ? '正在搜索…' : '输入地点名称后自动搜索，也可按回车或点搜索。' }}
          </li>
        </ul>
      </template>
    </RhSheet>
  </main>
</template>

<style scoped>
.extra {
  background: #f6f5f1;
  padding: 10px 14px;
  border-radius: 12px;
  font-size: 14px;
  line-height: 1.8;
  overflow-wrap: anywhere;
}
.extra button,
.extra summary {
  cursor: pointer;
  color: #ad402c;
  font-weight: 600;
}
#schedule-options {
  margin-top: 6px;
  border-top: 1px solid var(--rh-line);
  padding-top: 6px;
}
#schedule-options summary,
#schedule-options button {
  min-height: 34px;
  line-height: 34px;
  color: #993620;
}
#schedule-options p {
  font-size: 13px;
  color: var(--rh-text-2);
  margin: 0;
  line-height: 1.6;
}
#schedule-options .time-error {
  color: #9c341e;
}
.quick-times {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 10px 0 8px;
  gap: 6px;
}
.quick-times button,
#reservation-time {
  font-size: 13px;
  border: 1px solid #ded8d3;
  border-radius: 8px;
  background: white;
  padding: 0;
}
#reservation-time {
  min-width: 0;
  max-width: 100%;
  box-sizing: border-box;
  font-size: 15px;
  min-height: 42px;
  padding: 6px 10px;
}
#schedule-options .immediate {
  margin-top: 4px;
}
#schedule-options button:disabled {
  opacity: 0.6;
  cursor: default;
}
.extra strong {
  font-size: 22px;
  letter-spacing: 4px;
}
.extra input:not([type='checkbox']) {
  display: block;
  width: 100%;
  padding: 6px;
  background: white;
}
.passenger {
  min-height: 100%;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  place-items: center;
  padding: 24px;
}
.integrated {
  min-height: calc(100dvh - var(--ride-nav-height, 70px));
}
.integrated .journey {
  grid-template-areas: 'plan map' 'footer footer';
}
.missing-map {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  gap: 10px;
  background: var(--rh-bg-page);
  color: var(--rh-text-2);
  font-size: 14px;
}
.missing-map strong {
  color: var(--rh-text-1);
}
.map-hint {
  font-size: 13px;
  margin: 0;
  color: var(--rh-text-2);
}
#track-trip {
  display: inline-block;
  margin: 0 0 12px;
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
.topbar,
footer,
.row,
h1,
.locate,
.estimate,
.estimate span,
.result,
.empty {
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
.plan button:not(.rh-btn),
.result {
  color: inherit;
}
.plan .locate,
.plan .clear {
  margin-left: auto;
  color: var(--rh-text-2);
  font-size: 13px;
  min-height: 32px;
}
.plan .locate:hover,
.plan .clear:hover,
.result:hover {
  color: var(--rh-primary);
}
.stop,
.result {
  overflow-wrap: anywhere;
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
.swap:disabled {
  opacity: 0.5;
  cursor: default;
}
.ticket {
  padding: 14px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
  font-size: 14px;
}
.ticket .row {
  gap: 12px;
}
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
.estimate span + span {
  border-left: 1px solid var(--rh-line);
}
.estimate svg {
  color: var(--rh-text-2);
}
.actions {
  margin-top: auto;
}
.actions button {
  color: white;
  font-weight: 600;
  font-size: 15px;
}
.identity,
.amount,
.ticket.row,
#active-order .row {
  justify-content: space-between;
  overflow-wrap: anywhere;
}
.identity,
.passenger a {
  color: var(--rh-primary-press);
  font-size: 14px;
}
.history,
.pay-order {
  margin-left: auto;
  white-space: nowrap;
}
#passenger-login {
  display: grid;
  gap: 10px;
}
#passenger-login input,
.fares select {
  flex: 1;
  min-width: 0;
  height: 42px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-s);
  background: white;
  color: var(--rh-text-1);
  padding: 0 10px;
}
[role='alert'] {
  font-size: 14px;
  color: var(--rh-danger);
  margin: 0;
}
#active-order {
  overflow-wrap: anywhere;
}
#active-order .row button {
  flex: 1;
  padding: 0 8px;
}
.trip-stops {
  margin: 0;
}
.stop-text {
  display: grid;
  gap: 2px;
  padding: 8px 0;
  min-width: 0;
}
.stop-text b {
  font-weight: 600;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.stop-text small {
  margin-top: 0;
  font-size: 12px;
  color: var(--rh-text-2);
}
.trip-info {
  display: grid;
  gap: 8px;
  margin: 0;
  padding: 12px 0;
  border-top: 1px dashed var(--rh-text-4);
  border-bottom: 1px dashed var(--rh-text-4);
}
.trip-info > div {
  display: grid;
  grid-template-columns: 44px minmax(0, 1fr);
  gap: 10px;
  align-items: baseline;
  font-size: 14px;
}
.trip-info dt {
  color: var(--rh-text-2);
  font-size: 13px;
}
.trip-info dd {
  margin: 0;
  font-weight: 600;
  overflow-wrap: anywhere;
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
  .passenger {
    display: block;
    padding: 0;
  }
  .journey {
    grid-template-areas: 'header' 'map' 'plan' 'footer';
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto minmax(185px, 1fr) auto auto;
    min-height: 100vh;
    min-height: 100dvh;
    border: 0;
    border-radius: 0;
  }
  .topbar {
    height: 58px;
    gap: 16px;
    padding: 0 18px;
    font-size: 13px;
  }
  .terminal {
    display: none;
  }
  .integrated .journey {
    grid-template-areas: 'map' 'plan' 'footer';
    grid-template-rows: clamp(178px, 58vw, 280px) auto auto;
    min-height: 0;
  }
  .integrated .map {
    min-height: 0;
  }
  .map {
    min-height: 180px;
  }
  .plan {
    min-height: 0;
    padding: 14px 18px 18px;
    gap: 14px;
  }
  .ticket {
    padding: 10px;
  }
  .estimate {
    font-size: 13px;
  }
  footer {
    padding: 12px 18px calc(12px + var(--rh-safe-bottom));
  }
}
.shortcuts {
  padding: 8px 0;
  font-size: 13px;
}
.shortcuts summary {
  cursor: pointer;
  color: #5a676c;
}
.shortcuts .row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  margin: 8px 0;
  gap: 7px;
}
.shortcuts input,
.shortcuts select,
.shortcuts button {
  padding: 8px;
  border: 1px solid #dddfde;
  border-radius: 7px;
  color: #233d4a;
  background: white;
  font: inherit;
}
.shortcuts input {
  width: 100%;
  margin: 6px 0;
}
.shortcuts form input {
  min-width: 65px;
  width: 30%;
  flex: 1;
}
.shortcuts button {
  color: #ab3e28;
  cursor: pointer;
}
.shortcuts button:disabled {
  opacity: 0.55;
}
.breakdown {
  display: flex;
  flex-wrap: wrap;
  gap: 3px 12px;
  margin: 6px 0;
  color: #5b6970;
}
</style>
