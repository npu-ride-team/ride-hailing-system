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
const headers = () => ({ Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') });
let epoch = 0;
let timer: number | undefined;

const states: Record<string, string> = {
  ...tripStates,
  FINISHED: '等待结算',
  PAYMENT_REQUESTED: '待支付',
  PAID: '已支付',
};
const steps = Object.keys(states);
const stepIndex = computed(() => steps.indexOf(order.value?.status || ''));
const cancelled = computed(() => order.value?.status === 'CANCELLED');
const points = computed(() => track.value?.points ?? []);
const frame = computed(() => Math.min(index.value ?? Infinity, points.value.length - 1));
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
  window.clearInterval(timer);
  timer = undefined;
}
function handleError(e: unknown) {
  error.value = humanize(e);
  if (!(e instanceof ApiError) || ![401, 403, 404].includes(e.httpStatus)) return;
  stopPolling();
  order.value = track.value = null;
  if (e.httpStatus === 401) {
    sessionStorage.removeItem('ride.token');
    location.replace('/login.html?reason=expired');
  }
}

async function refresh() {
  if (loading.value || cancelling.value) return;
  const seq = ++epoch;
  loading.value = true;
  try {
    const id = orderId.value;
    const { data } = await http.get<Order>('/api/orders/' + id, { headers: headers() });
    if (seq !== epoch) return;
    order.value = data;
    error.value = trackError.value = '';
    if (canPay(data)) {
      stopPolling();
      location.replace('/finance.html?orderId=' + data.id);
      return;
    }
    if (['PAID', 'CANCELLED'].includes(data.status)) stopPolling();
    if (!data.driver_id) {
      track.value = null;
      return;
    }
    try {
      const result = await http.get<ApiEnvelope<TrackView>>('/api/point/track/' + id, { headers: headers() });
      if (seq !== epoch) return;
      if (result.data.code !== '0' || String(result.data.data?.orderId) !== id) throw Error('轨迹数据暂不可用');
      track.value = result.data.data;
    } catch (e) {
      if (seq !== epoch) return;
      if (e instanceof ApiError && [401, 403].includes(e.httpStatus)) handleError(e);
      track.value = null;
      trackError.value = '轨迹暂时无法读取，可刷新重试。';
    }
  } catch (e) {
    if (seq === epoch) handleError(e);
  } finally {
    if (seq === epoch) loading.value = false;
  }
}

async function cancelOrder() {
  if (!order.value || !canCancel(order.value.status) || cancelling.value) return;
  const seq = ++epoch;
  loading.value = false;
  cancelling.value = true;
  try {
    await http.post('/api/' + cancelPath(order.value), {}, { headers: headers() });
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
watch(orderId, restart);
onMounted(restart);
onBeforeUnmount(() => {
  ++epoch;
  stopPolling();
});
</script>

<template>
  <main class="track-page">
    <section class="card">
      <header class="topbar">
        <router-link class="back" to="/"><RhIcon name="chevron" :size="16" /> 返回叫车</router-link>
        <strong>行程进度</strong>
        <a class="order-no" :href="historyUrl(orderId)">订单 #{{ orderId }}</a>
      </header>
      <div v-if="error" class="alert" role="alert">{{ error }} <button @click="restart">重试</button></div>
      <div v-if="order" class="content">
        <div class="status-row">
          <h1 id="track-status">{{ cancelled ? '行程已取消' : paymentHint(order) || states[order.status] }}</h1>
          <b v-if="!cancelled">{{ order.bill_id ? '账单' : '预估' }} ¥{{ Number(order.amount).toFixed(2) }}</b>
        </div>
        <ol v-if="!cancelled" class="steps">
          <li
            v-for="(key, i) in steps"
            :key="key"
            :class="{ done: i < stepIndex, current: i === stepIndex }"
            :aria-current="i === stepIndex ? 'step' : undefined"
          >
            <span class="dot"><RhIcon v-if="i < stepIndex" name="check" :size="13" /></span>{{ states[key] }}
          </li>
        </ol>
        <RhStops>
          <template #origin>{{ displayStop(order.origin_name) }}</template>
          <template #destination>{{ displayStop(order.destination_name) }}</template>
        </RhStops>
        <div class="meta">
          <a v-if="order.driver_id" :href="'/journey.html?id=' + order.id"
            >{{ order.driver_display || '司机 #' + order.driver_id }} {{ order.plate_no }}　行程详情与联系</a
          >
          <span v-if="trackError" role="alert">{{ trackError }}</span>
          <span v-else-if="track">已记录 {{ track.totalPoints }} 个轨迹点{{ track.sampled ? '（已抽样）' : '' }}</span>
          <span v-if="driverPoint">上报于 {{ new Date(driverPoint.collectedAt).toLocaleString('zh-CN') }}</span>
          <span v-else-if="!cancelled && !trackError">尚无司机定位记录</span>
        </div>
        <template v-if="markers.length">
          <TrackDiagram v-if="mapUnavailable" :markers="markers" :path="polyline" />
          <MapCanvas
            v-else
            class="map"
            :center="center"
            :markers="markers"
            :polyline="polyline"
            :zoom="15"
            overview="trace"
            @error="mapUnavailable = true"
          />
          <span v-if="mapUnavailable" class="meta"> 底图暂不可用，示意图仅显示已记录的位置。 </span>
        </template>
        <label v-if="points.length > 1" class="replay">
          轨迹回看
          <input
            id="track-position"
            type="range"
            min="0"
            :max="points.length - 1"
            :value="frame"
            @input="index = Number(($event.target as HTMLInputElement).value)"
          />
          {{ frame + 1 }}/{{ points.length }}
          <button @click="index = null">最新</button>
        </label>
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
            type="danger"
            size="normal"
            :loading="cancelling"
            @click="cancelOrder"
            >取消订单</RhButton
          >
          <RhButton type="ghost" size="normal" :loading="loading" @click="refresh">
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
  padding: 24px;
}
.card {
  max-width: 900px;
  margin: 0 auto;
  overflow: hidden;
  background: white;
  border: 1px solid var(--rh-line);
  border-radius: 18px;
}
.topbar,
.back,
.status-row,
.meta,
.steps,
.steps li,
.actions,
.replay {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.topbar {
  padding: 18px 24px;
  border-bottom: 1px solid var(--rh-line);
  font-size: 14px;
}
.order-no {
  margin-left: auto;
}
.back,
.meta,
.order-no,
.steps,
.replay {
  color: var(--rh-text-2);
  font-size: 13px;
}
.back svg {
  transform: rotate(180deg);
}
.content {
  padding: 22px 24px;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
h1 {
  margin: 0;
  font-size: 20px;
}
.status-row {
  justify-content: space-between;
}
.steps {
  list-style: none;
  margin: 0;
  padding: 0;
  gap: 12px;
}
.steps li {
  gap: 5px;
}
.dot {
  display: grid;
  place-items: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  border: 1px solid var(--rh-line);
}
.done .dot {
  color: white;
  background: var(--rh-success);
}
.current .dot {
  background: var(--rh-primary-weak);
  border-color: var(--rh-primary);
}
.current,
.replay button {
  color: var(--rh-primary-press);
  font-weight: 600;
}
.actions button,
.replay input {
  flex: 1;
  min-width: 0;
}
.replay input {
  accent-color: var(--rh-primary);
}
.pay-order {
  width: 100%;
  background: var(--rh-primary);
  color: white;
  text-align: center;
  padding: 14px;
  border-radius: 10px;
  text-decoration: none;
}
.alert,
.empty {
  padding: 16px 24px;
  color: var(--rh-text-2);
}
.alert {
  color: var(--rh-danger);
}
.map {
  height: 340px;
  border-radius: 10px;
}
@media (max-width: 760px) {
  .track-page {
    padding: 0;
  }
  .content {
    padding: 14px;
  }
  .card {
    border: 0;
    border-radius: 0;
  }
  .map {
    height: 260px;
  }
  .actions button {
    padding: 0 8px;
    font-size: 14px;
  }
}
</style>
