<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { MapCanvas } from '@rh/map';
import { RhAmount, RhButton, RhIcon, RhStops, toast } from '@rh/ui-mobile';
import { ApiError, get, humanize } from '@rh/api';
import { cancelRide, type Ride } from '../../../orders/orders';
import type { TrackView } from '@rh/api';
import { useSession } from '../stores/session';

/**
 * 乘客端行程进度与车辆跟踪：轮询订单状态，司机接单后叠加轨迹与司机位置。
 * 状态展示与 A 的 OrderBrief.status 保持一一对应（1—9）。
 */
const route = useRoute();
const router = useRouter();
const session = useSession();

const orderId = computed(() => String(route.params.orderId ?? ''));
const order = ref<Ride | null>(null);
const track = ref<TrackView | null>(null);
const loading = ref(false);
const cancelling = ref(false);
const error = ref('');
let timer: number | null = null;

const STEPS = [
  { status: 1, label: '等待司机接单', hint: '正在为附近司机派单' },
  { status: 2, label: '司机已接单', hint: '司机将前往上车点' },
  { status: 3, label: '前往上车点', hint: '司机正在赶来' },
  { status: 4, label: '到达上车点', hint: '请尽快上车' },
  { status: 5, label: '行程中', hint: '正在前往目的地' },
  { status: 6, label: '到达目的地', hint: '请确认费用并支付' },
  { status: 7, label: '待支付', hint: '请完成支付' },
  { status: 8, label: '支付完成', hint: '感谢乘坐' },
];

const currentStatus = computed(() => order.value?.status ?? 0);
const cancelled = computed(() => currentStatus.value === 9);
const stepIndex = computed(() => STEPS.findIndex((step) => step.status === currentStatus.value));

const driverPoint = computed(() => {
  const points = track.value?.points ?? [];
  const last = points[points.length - 1];
  return last ? { lng: Number(last.lng), lat: Number(last.lat) } : null;
});

const center = computed<[number, number]>(() => {
  if (driverPoint.value) return [driverPoint.value.lng, driverPoint.value.lat];
  const lng = Number(order.value?.originLng);
  const lat = Number(order.value?.originLat);
  if (Number.isFinite(lng) && Number.isFinite(lat)) return [lng, lat];
  return [108.940174, 34.341568];
});

const markers = computed(() => {
  const list: { id: string; lng: number; lat: number; label?: string; kind?: string }[] = [];
  const originLng = Number(order.value?.originLng);
  const originLat = Number(order.value?.originLat);
  if (Number.isFinite(originLng) && Number.isFinite(originLat)) {
    list.push({ id: 'pickup', lng: originLng, lat: originLat, label: '上车点', kind: 'pickup' });
  }
  const destLng = Number(order.value?.destLng);
  const destLat = Number(order.value?.destLat);
  if (Number.isFinite(destLng) && Number.isFinite(destLat)) {
    list.push({ id: 'dest', lng: destLng, lat: destLat, label: '目的地', kind: 'dest' });
  }
  if (driverPoint.value) {
    list.push({ id: 'driver', lng: driverPoint.value.lng, lat: driverPoint.value.lat, label: '司机', kind: 'driver' });
  }
  return list;
});

const polyline = computed<[number, number][]>(() =>
  (track.value?.points ?? []).map((point) => [Number(point.lng), Number(point.lat)] as [number, number]),
);

async function refresh() {
  if (!orderId.value || loading.value) return;
  loading.value = true;
  try {
    const detail = await get<Ride>(`/api/order/${orderId.value}/detail`);
    order.value = detail;
    if (detail.status >= 8) stopPolling();
    error.value = '';
    if (detail.driverId) {
      try {
        track.value = await get<TrackView>(`/api/point/track/${orderId.value}`);
      } catch {
        // 轨迹暂不可用时不打断状态轮询
      }
    }
  } catch (e) {
    error.value = humanize(e);
    if (e instanceof ApiError && [401,403,404].includes(e.httpStatus)) {
      stopPolling();
      order.value = null;
      track.value = null;
      if (e.httpStatus === 401) {
        await session.signOut();
        void router.replace({ path: '/login', query: { redirect: route.fullPath } });
      }
    }
  } finally {
    loading.value = false;
  }
}

async function cancelOrder() {
  if (cancelling.value) return;
  cancelling.value = true;
  try {
    if (!order.value || !await cancelRide(order.value)) return;
    toast('订单已取消', 'success');
    await refresh();
  } catch (e) {
    toast(humanize(e), 'error');
    await refresh();
  } finally {
    cancelling.value = false;
  }
}

function stopPolling() {
  if (timer !== null) {
    window.clearInterval(timer);
    timer = null;
  }
}

onMounted(async () => {
  if (!session.isLoggedIn) {
    void router.replace({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }
  timer = window.setInterval(() => {
    if (!document.hidden && !cancelling.value) void refresh();
  }, 3000);
  await refresh();
});

onBeforeUnmount(stopPolling);
</script>

<template>
  <main class="track-page">
    <section class="card">
      <header class="topbar">
        <button class="back" type="button" @click="router.push('/')">
          <RhIcon name="chevron" :size="16" /> 返回叫车
        </button>
        <strong>行程进度</strong>
        <span class="order-no">订单 {{ orderId }}</span>
      </header>

      <div v-if="error" class="alert" role="alert">{{ error }}</div>

      <div v-if="order" class="content">
        <div class="status-row">
          <div>
            <p class="eyebrow">{{ cancelled ? '订单已取消' : '当前状态' }}</p>
            <h1>{{ cancelled ? '本次呼叫已取消，可重新叫车' : (STEPS[stepIndex]?.label ?? order.statusName ?? '行程中') }}</h1>
            <p class="muted">{{ cancelled ? '订单未产生行程。' : (STEPS[stepIndex]?.hint ?? '') }}</p>
          </div>
          <RhAmount :fen="cancelled ? 0 : order.amountFen" size="large" />
        </div>

        <ol v-if="!cancelled" class="steps">
          <li
            v-for="(step, index) in STEPS"
            :key="step.status"
            :class="{ done: index < stepIndex, current: index === stepIndex }"
          >
            <span class="dot"><RhIcon v-if="index < stepIndex" name="check" :size="13" /></span>
            <span>{{ step.label }}</span>
          </li>
        </ol>

        <RhStops>
          <template #origin>{{ order.originAddress || '上车点' }}</template>
          <template #destination>{{ order.destAddress || '目的地' }}</template>
        </RhStops>

        <div class="meta">
          <span v-if="order.driverId">司机编号 {{ order.driverId }}</span>
          <span v-else-if="!cancelled">正在联系附近司机…</span>
          <span v-if="driverPoint">司机位置 {{ driverPoint.lng.toFixed(5) }}, {{ driverPoint.lat.toFixed(5) }}</span>
          <span v-if="track">已记录 {{ track.totalPoints }} 个轨迹点</span>
        </div>

        <div class="actions">
          <RhButton v-if="order.status === 7" @click="router.push('/')">返回叫车页支付</RhButton>
          <RhButton v-if="order.dispatchStatus === 'FAILED'" @click="router.push('/')">暂无司机，返回重新派单</RhButton>
          <RhButton v-if="order.canCancel" type="danger" :loading="cancelling" @click="cancelOrder">取消订单</RhButton>
          <RhButton type="ghost" :loading="loading" @click="refresh">
            <RhIcon name="refresh" :size="16" /> 刷新进度
          </RhButton>
        </div>
      </div>
      <div v-else-if="!error" class="empty">正在加载订单…</div>

      <MapCanvas class="map" :center="center" :markers="markers" :polyline="polyline" :zoom="15" />
    </section>
  </main>
</template>

<style scoped>
.track-page { min-height: 100%; display: grid; place-items: center; padding: 24px; }
.card {
  width: min(100%, 920px);
  background: white;
  border: 1px solid var(--rh-line);
  border-radius: 18px;
  box-shadow: var(--rh-shadow-card);
  overflow: hidden;
}
.topbar {
  display: flex;
  align-items: center;
  gap: 16px;
  height: 62px;
  padding: 0 24px;
  border-bottom: 1px solid var(--rh-line);
  font-size: 14px;
}
.topbar strong {
  display: grid;
  place-items: center;
  height: 100%;
  border-bottom: 3px solid var(--rh-primary);
  padding-top: 3px;
}
.order-no { margin-left: auto; font-size: 12px; color: var(--rh-text-2); }
.back { display: inline-flex; align-items: center; gap: 4px; color: var(--rh-text-2); font-size: 13px; }
.back svg { transform: rotate(180deg); }
.content { padding: 22px 24px; display: flex; flex-direction: column; gap: 16px; }
.status-row { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; }
.eyebrow { margin: 0 0 6px; font-size: 12px; color: var(--rh-primary-press); letter-spacing: 0.04em; }
h1 { margin: 0; font-size: 20px; }
.muted { margin: 6px 0 0; font-size: 13px; color: var(--rh-text-2); }
.steps { list-style: none; margin: 0; padding: 0; display: flex; flex-wrap: wrap; gap: 10px 18px; font-size: 13px; color: var(--rh-text-2); }
.steps li { display: flex; align-items: center; gap: 6px; }
.steps .dot { width: 18px; height: 18px; border-radius: 50%; border: 1px solid var(--rh-line); display: grid; place-items: center; }
.steps li.done .dot { background: var(--rh-success); border-color: var(--rh-success); color: white; }
.steps li.current { color: var(--rh-text-1); font-weight: 600; }
.steps li.current .dot { border-color: var(--rh-primary); background: var(--rh-primary-weak); }
.meta { display: flex; flex-wrap: wrap; gap: 14px; font-size: 12px; color: var(--rh-text-2); }
.actions { display: flex; flex-direction: column; gap: 10px; }
.alert { margin: 18px 24px 0; padding: 10px 12px; border-radius: 10px; background: #fdf0ee; color: var(--rh-danger); font-size: 13px; }
.empty { padding: 40px 24px; text-align: center; color: var(--rh-text-2); font-size: 13px; }
.map { height: 360px; border-top: 1px solid var(--rh-line); }
@media (max-width: 760px) {
  .track-page { display: block; padding: 0; }
  .card { border: 0; border-radius: 0; min-height: 100vh; }
  .map { height: 260px; }
}
</style>
