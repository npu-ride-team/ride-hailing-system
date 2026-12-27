<script setup lang="ts">
import { displayStop } from '@rh/tokens';
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { MapCanvas, amapConfigured } from '@rh/map';
import { RhButton, RhIcon, RhStops, toast } from '@rh/ui-mobile';
import { ApiError, http, humanize, type ApiEnvelope, type TrackView } from '@rh/api';
import {
  awaitingResult,
  canCancel,
  cancelPath,
  tripStates,
  canPay,
  historyUrl,
  paymentHint,
  type Order,
} from '../useBooking';
import DriverCard from './DriverCard.vue';
import LiveFare from './LiveFare.vue';
import TrackDiagram from './TrackDiagram.vue';

// C 的行程进度和车辆跟踪适配统一订单查询。轨迹仅展示定位记录，费用以 D 的账单为准。
const route = useRoute();
const orderId = computed(() => String(route.params.orderId));
const order = ref<Order | null>(null);
const track = ref<TrackView | null>(null);
const loading = ref(false);
const cancelling = ref(false);
const error = ref('');
const trackError = ref('');
const index = ref<number | null>(null);
const mapConfigured = amapConfigured();
const mapUnavailable = ref(!mapConfigured);
const headers = () => ({ Authorization: 'Bearer ' + (sessionStorage.getItem('ride.token') || '') });
let epoch = 0;
let timer: number | undefined;

const states: Record<string, string> = {
  ...tripStates,
  FINISHED: '等待结算',
  PAYMENT_REQUESTED: '待支付',
  PAID: '已支付',
};
const PAYMENT_KEY = 'PAYMENT';
const trackSteps: { key: string; label: string }[] = [
  { key: 'WAITING', label: tripStates.WAITING },
  { key: 'ACCEPTED', label: tripStates.ACCEPTED },
  { key: 'PICKING_UP', label: tripStates.PICKING_UP },
  { key: 'ARRIVED', label: tripStates.ARRIVED },
  { key: 'IN_PROGRESS', label: tripStates.IN_PROGRESS },
  { key: 'FINISHED', label: '等待结算' },
  { key: PAYMENT_KEY, label: '支付' },
];

function paymentStepLabel(current: Order | null): string {
  const status = current?.status || '';
  if (status === 'PAID') return '已支付';
  if (status === 'PAYMENT_REQUESTED') {
    if (current?.payment_status === 'SUCCESS') return '支付同步中';
    if (current && awaitingResult(current)) return '支付核对中';
    return '待支付';
  }
  return '支付';
}

// Payment request and paid share one final node. Only PAID checks it; cancelled trips check nothing.
function trackProgress(current: Order | null) {
  const status = current?.status || '';
  let position = -1;
  if (current && status !== 'CANCELLED') {
    if (status === 'PAID') position = trackSteps.length;
    else if (status === 'PAYMENT_REQUESTED') position = trackSteps.length - 1;
    else {
      for (let i = 0; i < trackSteps.length; ++i) {
        if (trackSteps[i].key === status) position = i;
      }
    }
  }
  return trackSteps.map((step, i) => ({
    key: step.key,
    label: step.key === PAYMENT_KEY ? paymentStepLabel(current) : step.label,
    done: position > i,
    current: position === i,
  }));
}

function replayFrame(value: number | null, length: number): number {
  const last = Math.max(0, length - 1);
  return value == null ? last : Math.max(0, Math.min(value, last));
}

const progress = computed(() => trackProgress(order.value));
const cancelled = computed(() => order.value?.status === 'CANCELLED');
const showSteps = computed(() => !!order.value && !cancelled.value);
const statusTitle = computed(() => {
  const current = order.value;
  if (!current) return '';
  if (current.status === 'CANCELLED') return '行程已取消';
  return paymentHint(current) || states[current.status] || current.status;
});
const points = computed(() => track.value?.points ?? []);
const frame = computed(() => replayFrame(index.value, points.value.length));
const driverPoint = computed(() => points.value[frame.value]);
const polyline = computed<[number, number][]>(() =>
  points.value.slice(0, frame.value + 1).map((p) => [Number(p.lng), Number(p.lat)]),
);
const markers = computed(() => {
  const list: { id: string; lng: number; lat: number; label: string; kind: string }[] = [];
  const o = order.value;
  if (o && o.origin_lng != null && o.origin_lat != null)
    list.push({ id: 'pickup', lng: o.origin_lng, lat: o.origin_lat, label: '上车点', kind: 'pickup' });
  if (o && o.dest_lng != null && o.dest_lat != null)
    list.push({ id: 'dest', lng: o.dest_lng, lat: o.dest_lat, label: '目的地', kind: 'dest' });
  if (driverPoint.value)
    list.push({
      id: 'driver',
      lng: Number(driverPoint.value.lng),
      lat: Number(driverPoint.value.lat),
      label: '司机上报',
      kind: 'driver',
    });
  return list;
});
const center = computed<[number, number]>(() => {
  const marker = markers.value.at(-1);
  return marker ? [marker.lng, marker.lat] : [108.940174, 34.341568];
});

function stopPolling() {
  if (timer !== undefined) window.clearInterval(timer);
  timer = undefined;
}
function handleError(e: unknown) {
  error.value = humanize(e);
  if (!(e instanceof ApiError) || ![401, 403, 404].includes(e.httpStatus)) return;
  stopPolling();
  order.value = track.value = null;
  index.value = null;
  if (e.httpStatus === 401) {
    sessionStorage.removeItem('ride.token');
    location.replace('/login.html?reason=expired');
  }
}

async function refresh() {
  if (loading.value || cancelling.value) return;
  const seq = ++epoch;
  const id = orderId.value;
  loading.value = true;
  try {
    const { data } = await http.get<Order>('/api/orders/' + id, { headers: headers() });
    if (seq !== epoch) return;
    if (!data || String(data.id) !== id) throw Error('订单信息与当前页面不一致，请刷新重试');
    const previousId = order.value?.id;
    const previousDriver = order.value?.driver_id;
    order.value = data;
    error.value = trackError.value = '';
    if (String(previousId ?? '') !== String(data.id) || String(previousDriver ?? '') !== String(data.driver_id ?? '')) {
      track.value = null;
      trackError.value = '';
      index.value = null;
    }
    if (canPay(data) && !awaitingResult(data)) {
      stopPolling();
      location.replace('/finance.html?orderId=' + data.id);
      return;
    }
    if (['PAID', 'CANCELLED'].includes(data.status)) stopPolling();
    if (!data.driver_id) {
      track.value = null;
      index.value = null;
      return;
    }
    try {
      const result = await http.get<ApiEnvelope<TrackView>>('/api/point/track/' + id, { headers: headers() });
      if (seq !== epoch) return;
      if (result.data.code !== '0' || String(result.data.data?.orderId) !== id) throw Error('轨迹数据暂不可用');
      track.value = result.data.data;
      if ((result.data.data?.points?.length ?? 0) <= 1) index.value = null;
    } catch (e) {
      if (seq !== epoch) return;
      if (e instanceof ApiError && [401, 403].includes(e.httpStatus)) handleError(e);
      track.value = null;
      index.value = null;
      trackError.value = '轨迹暂时无法读取，可刷新重试。';
    }
  } catch (e) {
    if (seq === epoch) handleError(e);
  } finally {
    if (seq === epoch) loading.value = false;
  }
}

function cancelConfirmMessage(target: Order): string {
  return '确认取消订单 #' + target.id + '？取消后无法恢复。';
}

async function cancelOrder() {
  const target = order.value;
  if (!target || !canCancel(target.status) || cancelling.value) return;
  if (!window.confirm(cancelConfirmMessage(target))) return;
  if (cancelling.value) return;
  const latest = order.value;
  if (!latest || latest.id !== target.id || latest.version !== target.version || !canCancel(latest.status)) return;
  const seq = ++epoch;
  loading.value = false;
  cancelling.value = true;
  try {
    await http.post('/api/' + cancelPath(latest), {}, { headers: headers() });
    if (seq === epoch) toast('订单已取消', 'success');
  } catch (e) {
    if (seq === epoch) toast(humanize(e), 'error');
  } finally {
    if (seq === epoch) {
      cancelling.value = false;
      await refresh();
    }
  }
}

function restart() {
  ++epoch;
  stopPolling();
  loading.value = cancelling.value = false;
  order.value = track.value = index.value = null;
  error.value = trackError.value = '';
  if (!sessionStorage.getItem('ride.token')) {
    location.replace('/login.html');
    return;
  }
  timer = window.setInterval(() => {
    if (!document.hidden) void refresh();
  }, 3500);
  void refresh();
}

function seek(event: Event) {
  index.value = Number((event.target as HTMLInputElement).value);
}
function resetToLatest() {
  index.value = null;
}
function onReplayToggle(event: Event) {
  const target = event.target as HTMLDetailsElement | null;
  if (target && !target.open) index.value = null;
}
function onMapError() {
  mapUnavailable.value = true;
}

watch(orderId, restart);
onMounted(restart);
onBeforeUnmount(() => {
  ++epoch;
  stopPolling();
});
</script>

<template>
  <main class="track-page">
    <section class="track-sheet">
      <header class="topbar">
        <router-link class="back" to="/"><RhIcon name="chevron" :size="16" /> 返回叫车</router-link>
        <strong>行程进度</strong>
        <a class="order-no" :href="historyUrl(orderId)">订单 #{{ orderId }}</a>
      </header>
      <div v-if="error" class="alert" role="alert"
        >{{ error }} <button type="button" @click="restart">重试</button></div
      >
      <div v-if="order" class="content">
        <div class="status-row">
          <h1 id="track-status">{{ statusTitle }}</h1>
          <b v-if="!cancelled" class="amount-badge"
            >{{ order.bill_id ? '账单' : '预估' }} ¥{{ Number(order.amount).toFixed(2) }}</b
          >
        </div>
        <DriverCard v-if="order.driver_id" :order="order" />
        <ol v-if="showSteps" class="steps" aria-label="行程步骤">
          <li
            v-for="(step, i) in progress"
            :key="step.key"
            :data-step="step.key"
            :class="{ done: step.done, current: step.current, payment: step.key === 'PAYMENT' }"
            :aria-current="step.current ? 'step' : undefined"
          >
            <span class="dot">
              <RhIcon v-if="step.done" name="check" :size="13" />
            </span>
            <span class="step-label">{{ step.label }}</span>
          </li>
        </ol>
        <RhStops>
          <template #origin>{{ displayStop(order.origin_name) }}</template>
          <template #destination>{{ displayStop(order.destination_name) }}</template>
        </RhStops>
        <div class="meta">
          <span v-if="trackError" class="track-error" role="alert">{{ trackError }}</span>
          <span v-else-if="track">已记录 {{ track.totalPoints }} 个轨迹点{{ track.sampled ? '（已抽样）' : '' }}</span>
          <span v-if="driverPoint">上报于 {{ new Date(driverPoint.collectedAt).toLocaleString('zh-CN') }}</span>
          <span v-else-if="!cancelled && order.driver_id && !trackError">尚无司机定位记录</span>
        </div>
        <div v-if="markers.length" class="map-wrap">
          <TrackDiagram v-if="mapUnavailable" :markers="markers" :path="polyline" />
          <MapCanvas
            v-else
            class="map"
            :center="center"
            :markers="markers"
            :polyline="polyline"
            :zoom="15"
            overview="trace"
            @error="onMapError"
          />
          <span v-if="mapUnavailable" class="map-note" role="status"> 底图暂不可用，示意图仅显示已记录的位置。 </span>
        </div>
        <details v-if="points.length > 1" id="track-replay" class="replay" @toggle="onReplayToggle">
          <summary>
            轨迹回看
            <span class="replay-count">{{ frame + 1 }}/{{ points.length }}</span>
          </summary>
          <div class="replay-controls">
            <input
              id="track-position"
              type="range"
              min="0"
              :max="points.length - 1"
              :value="frame"
              aria-label="轨迹回看位置"
              @input="seek"
            />
            <button type="button" class="replay-latest" @click="resetToLatest">最新</button>
          </div>
        </details>
        <div class="actions">
          <LiveFare v-if="order.status === 'IN_PROGRESS'" :id="order.id" />
          <a v-if="canPay(order)" class="pay-order" :href="'/finance.html?orderId=' + order.id">
            {{ awaitingResult(order) ? '查询支付结果' : '核对账单并支付' }}
          </a>
          <a v-if="order.bill_id" class="appeal" :href="'/journey.html?id=' + orderId + '#reportPanel'"
            >对账单有异议？查看计费依据并反馈</a
          >
          <RhButton
            v-if="canCancel(order.status)"
            class="cancel-order"
            type="danger"
            size="normal"
            :loading="cancelling"
            @click="cancelOrder"
            >取消订单</RhButton
          >
          <RhButton class="refresh-track" type="ghost" size="normal" :loading="loading" @click="refresh">
            <RhIcon name="refresh" :size="16" /> 刷新进度
          </RhButton>
        </div>
      </div>
      <div v-else-if="!error" class="empty">正在加载订单…</div>
    </section>
  </main>
</template>

<style scoped>
.track-page {
  min-height: 100%;
  padding: 24px;
  background: #f7f1e8;
  color: var(--rh-text-1);
}
.track-sheet {
  max-width: 960px;
  margin: 0 auto;
  overflow: hidden;
  background: #fffdf9;
  border: 1px solid #efdacd;
  border-radius: 22px;
  box-shadow: 0 12px 32px rgba(90, 50, 30, 0.1);
}
.topbar,
.back,
.status-row,
.meta,
.actions,
.replay-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.topbar {
  padding: 16px 24px;
  background: #fff8f1;
  border-bottom: 1px solid #f1e1d7;
  font-size: 15px;
}
.topbar strong {
  font-size: 17px;
  letter-spacing: 0.5px;
  color: var(--rh-text-1);
}
.order-no {
  margin-left: auto;
  color: var(--rh-text-2);
  font-size: 13px;
  text-decoration: none;
}
.back {
  color: var(--rh-primary-press);
  font-size: 13px;
  font-weight: 600;
  text-decoration: none;
  gap: 4px;
}
.back svg {
  transform: rotate(180deg);
}
.content {
  padding: 22px 24px 24px;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
#track-status {
  margin: 0;
  font-size: 24px;
  font-weight: 750;
  line-height: 1.3;
  color: var(--rh-text-1);
  letter-spacing: 0.2px;
}
.status-row {
  justify-content: space-between;
  gap: 8px 14px;
}
.amount-badge {
  display: inline-flex;
  align-items: center;
  padding: 6px 13px;
  background: var(--rh-primary-weak);
  border: 1px solid #f3d2c3;
  border-radius: 999px;
  color: var(--rh-primary-press);
  font-family: var(--rh-number);
  font-size: 15px;
  font-weight: 700;
  white-space: nowrap;
}
.steps {
  list-style: none;
  margin: 2px 0 0;
  padding: 2px 0 0;
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 0;
}
.steps li {
  position: relative;
  display: grid;
  justify-items: center;
  align-content: start;
  gap: 7px;
  padding: 2px 3px 0;
  text-align: center;
  color: var(--rh-text-3);
  font-size: 12px;
  line-height: 1.35;
  transition: color 0.2s ease;
}
.steps li::before {
  content: '';
  position: absolute;
  top: 13px;
  left: -50%;
  right: 50%;
  height: 2px;
  background: #eeddd2;
  z-index: 0;
}
.steps li:first-child::before {
  display: none;
}
.steps li.done::before,
.steps li.current::before {
  background: var(--rh-primary);
}
.steps .dot {
  position: relative;
  z-index: 1;
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  margin: 0 auto;
  border: 2px solid #e8d5c7;
  border-radius: 50%;
  background: #fffdf9;
  color: #fff;
  box-sizing: border-box;
  transition:
    background 0.2s ease,
    border-color 0.2s ease;
}
.steps .done {
  color: var(--rh-text-2);
}
.steps .done .dot {
  background: var(--rh-primary);
  border-color: var(--rh-primary);
}
.steps .current {
  color: var(--rh-primary-press);
  font-weight: 700;
}
.steps .current .dot {
  background: var(--rh-primary-weak);
  border-color: var(--rh-primary);
  box-shadow: 0 0 0 4px rgba(201, 76, 54, 0.13);
}
.steps .current .dot::after {
  content: '';
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--rh-primary);
}
.step-label {
  overflow-wrap: anywhere;
}
.meta {
  gap: 4px 14px;
  color: var(--rh-text-3);
  font-size: 13px;
  line-height: 1.5;
}
.track-error {
  color: var(--rh-warning);
}
.map-wrap {
  overflow: hidden;
  background: #eef2ef;
  border: 1px solid #f0dfd4;
  border-radius: 16px;
}
.map-wrap .map {
  width: 100%;
  height: 340px;
  border-radius: 0;
  display: block;
}
.map-note {
  display: block;
  padding: 8px 12px;
  background: #fff8f1;
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.5;
}
.replay {
  padding: 0 14px;
  background: #fff8f2;
  border: 1px solid #f0dccf;
  border-radius: 12px;
  color: var(--rh-text-2);
  font-size: 13px;
}
.replay summary {
  padding: 11px 0;
  color: var(--rh-primary-press);
  font-weight: 600;
  cursor: pointer;
  user-select: none;
}
.replay-count {
  margin-left: 6px;
  color: var(--rh-text-3);
  font-family: var(--rh-number);
  font-weight: 500;
}
.replay-controls {
  gap: 12px;
  padding: 2px 0 12px;
  flex-wrap: nowrap;
}
.replay-controls input {
  flex: 1;
  min-width: 0;
  accent-color: var(--rh-primary);
}
.replay-latest {
  padding: 6px 14px;
  background: #fff;
  border: 1px solid #e9c5b7;
  border-radius: 999px;
  color: var(--rh-primary-press);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.actions {
  gap: 10px;
  padding-top: 2px;
}
.actions button {
  flex: 1;
  min-width: 120px;
}
.pay-order {
  width: 100%;
  box-sizing: border-box;
  padding: 15px 16px;
  background: var(--rh-primary);
  color: #fff;
  border-radius: 12px;
  box-shadow: 0 6px 14px rgba(201, 76, 54, 0.22);
  font-weight: 700;
  text-align: center;
  text-decoration: none;
  transition: background 0.15s ease;
}
.pay-order:hover {
  background: var(--rh-primary-press);
}
.alert,
.empty {
  padding: 16px 24px;
  color: var(--rh-text-2);
}
.alert {
  color: var(--rh-danger);
}
.alert button {
  margin-left: 6px;
  padding: 4px 12px;
  background: #fff;
  border: 1px solid #e4b8a7;
  border-radius: 999px;
  color: var(--rh-primary-press);
  font-size: 13px;
  cursor: pointer;
}
@media (max-width: 760px) {
  .track-page {
    padding: 0;
    background: #fffdf9;
  }
  .track-sheet {
    max-width: none;
    border: 0;
    border-radius: 0;
    box-shadow: none;
    background: #fffdf9;
  }
  .topbar {
    padding: 13px 16px;
  }
  .content {
    padding: 16px 14px 22px;
    gap: 14px;
  }
  #track-status {
    font-size: 21px;
  }
  .steps {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 10px 2px;
  }
  .steps li {
    display: grid;
    justify-items: center;
    align-content: start;
    gap: 4px;
    min-width: 0;
    padding: 4px 1px;
    text-align: center;
    font-size: 12px;
    line-height: 1.3;
  }
  .steps li::before {
    display: none;
  }
  .steps .dot {
    width: 22px;
    height: 22px;
    margin: 0 auto;
  }
  .map-wrap .map {
    height: 270px;
  }
  .actions button {
    padding: 0 8px;
    font-size: 14px;
  }
}
</style>
