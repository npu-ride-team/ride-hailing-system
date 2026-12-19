<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { MapCanvas } from '@rh/map';
import { RhAmount, RhButton, RhIcon, RhStops, toast } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { get, humanize } from '@rh/api';
import type { TrackView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';
import { describeLocateFailure } from '../../utils/locate';

/**
 * 司机端导航页（接驾 / 行程）。
 *
 * <p>接单后默认进入 pickup 模式：从手机当前位置规划到乘客上车点的导航路线；
 * 接到乘客后切到 onboard 模式，继续导航到目的地。位置变化超过阈值时自动重算。</p>
 */
const props = defineProps<{ mode: 'pickup' | 'onboard' }>();

const router = useRouter();
const workbench = useWorkbench();
const position = usePosition();

interface RouteResult {
  distanceMeters: number;
  durationSeconds: number;
  polyline: [number, number][];
}

const track = ref<TrackView | null>(null);
const trackLoading = ref(false);
const route = ref<RouteResult | null>(null);
const routeLoading = ref(false);
const routeError = ref('');
let routeAttempt = 0;
let lastRouteOrigin: { lng: number; lat: number } | null = null;

const order = computed(() => workbench.order);

const target = computed(() => {
  if (!order.value) return null;
  if (props.mode === 'onboard' && order.value.destLng != null && order.value.destLat != null) {
    return { lng: Number(order.value.destLng), lat: Number(order.value.destLat), label: '目的地' };
  }
  if (order.value.originLng != null && order.value.originLat != null) {
    return { lng: Number(order.value.originLng), lat: Number(order.value.originLat), label: '乘客上车点' };
  }
  return null;
});

const title = computed(() => {
  if (props.mode === 'onboard') return '前往目的地';
  return order.value?.status === 4 ? '已到达乘客上车点' : '前往乘客上车点';
});

const polyline = computed<[number, number][]>(() => route.value?.polyline ?? []);

const markers = computed(() => {
  const list: { id: string; lng: number; lat: number; label?: string; kind?: string }[] = [
    { id: 'self', lng: position.current.lng, lat: position.current.lat, label: '我的位置', kind: 'driver' },
  ];
  if (order.value?.originLng != null) {
    list.push({
      id: 'pickup',
      lng: Number(order.value.originLng),
      lat: Number(order.value.originLat),
      label: '上车点',
      kind: 'pickup',
    });
  }
  if (order.value?.destLng != null) {
    list.push({
      id: 'dest',
      lng: Number(order.value.destLng),
      lat: Number(order.value.destLat),
      label: '终点',
      kind: 'dest',
    });
  }
  return list;
});

/** 手机高德地图 URI 导航（司机可一键跳到本机地图 App 逐向导航）。 */
const navigationUrl = computed(() => {
  const dest = target.value;
  if (!dest) return '';
  const from = `${position.current.lng.toFixed(6)},${position.current.lat.toFixed(6)},${encodeURIComponent('我的当前位置')}`;
  const to = `${dest.lng.toFixed(6)},${dest.lat.toFixed(6)},${encodeURIComponent(dest.label)}`;
  return `https://uri.amap.com/navigation?from=${from}&to=${to}&mode=car&policy=1&coordinate=gaode&callnative=0`;
});

function movedMeters(a: { lng: number; lat: number }, b: { lng: number; lat: number }): number {
  const midLat = ((a.lat + b.lat) / 2) * Math.PI / 180;
  const dx = (b.lng - a.lng) * 111_320 * Math.cos(midLat);
  const dy = (b.lat - a.lat) * 110_540;
  return Math.hypot(dx, dy);
}

async function loadRoute(force = false) {
  const dest = target.value;
  if (!dest) {
    ++routeAttempt;
    routeLoading.value = false;
    route.value = null;
    lastRouteOrigin = null;
    return;
  }
  const origin = { ...position.current };
  if (!force && lastRouteOrigin && movedMeters(lastRouteOrigin, origin) < 80) {
    return;
  }
  const attempt = ++routeAttempt;
  lastRouteOrigin = origin;
  routeLoading.value = true;
  routeError.value = '';
  try {
    const result = await get<RouteResult>('/api/route', {
      originLng: origin.lng,
      originLat: origin.lat,
      destLng: dest.lng,
      destLat: dest.lat,
    });
    if (attempt === routeAttempt) {
      route.value = result;
    }
  } catch (error) {
    if (attempt === routeAttempt) {
      routeError.value = humanize(error);
      route.value = null;
    }
  } finally {
    if (attempt === routeAttempt) {
      routeLoading.value = false;
    }
  }
}

async function loadTrack() {
  if (!order.value) return;
  trackLoading.value = true;
  try {
    track.value = await get<TrackView>(`/api/point/track/${order.value.orderId}`);
  } catch {
    track.value = null;
  } finally {
    trackLoading.value = false;
  }
}

async function relocate() {
  const result = await position.tryGps();
  if (result.ok) {
    toast('已定位到当前位置', 'success');
    await loadRoute(true);
  } else {
    toast(describeLocateFailure(result.reason), 'error', 4500);
  }
}

onMounted(async () => {
  await workbench.refresh();
  if (!order.value) {
    toast('当前没有进行中的订单', 'info');
    void router.replace('/workbench');
    return;
  }
  // 进入导航页时再取一次手机当前位置（已授权时静默刷新；失败仍可用当前定位继续导航）
  if (position.mode !== 'gps') {
    await position.tryGps();
  }
  await Promise.all([loadRoute(true), loadTrack()]);
});

// 到达终点后，工作台立即释放运力，订单也会因对方取消而消失。
watch(order, (next, previous) => {
  if (previous && !next) void router.replace('/workbench');
});
watch(target, () => void loadRoute(true));
watch(
  () => position.current,
  () => {
    if (target.value) void loadRoute();
  },
  { deep: true },
);

async function onPrimary() {
  const action = workbench.primaryAction;
  if (!action || action.disabled) return;
  await workbench.performAction(action.action);
  await loadTrack();
  if (!order.value || workbench.phase === 'SETTLE' || workbench.phase === 'DONE') {
    void router.replace('/workbench');
    return;
  }
  if (props.mode === 'pickup' && workbench.phase === 'TRIP') {
    // 乘客已上车：切到去目的地的导航
    void router.replace('/trip/onboard');
    return;
  }
  await loadRoute(true);
}
</script>

<template>
  <div class="page road-view">
    <MapCanvas
      class="map"
      :center="[position.current.lng, position.current.lat]"
      :markers="markers"
      :polyline="polyline"
      :zoom="15"
    />

    <section class="controls">
      <header class="row">
        <div>
          <p class="muted">{{ order?.orderId }} · v{{ order?.version }}</p>
          <h2 class="title nav-title"><RhIcon name="navigate" :size="17" /> {{ title }}</h2>
        </div>
        <RhAmount :fen="order?.estimatedAmountFen" size="large" />
      </header>

      <div class="nav-card" aria-live="polite">
        <div class="nav-stats">
          <div>
            <p class="muted">{{ props.mode === 'onboard' ? '距目的地' : '距上车点' }}</p>
            <strong>{{ route ? formatDistance(route.distanceMeters) : routeLoading ? '规划中…' : '—' }}</strong>
          </div>
          <div>
            <p class="muted">预计用时</p>
            <strong>{{ route && !routeLoading ? formatDuration(route.durationSeconds) : '—' }}</strong>
          </div>
          <button type="button" class="relocate" :disabled="routeLoading" @click="relocate">
            <RhIcon name="locate" :size="15" /> 重新定位
          </button>
        </div>
        <p v-if="routeError" class="muted route-error">导航路线暂不可用：{{ routeError }}</p>
        <p v-else-if="routeLoading" class="muted">正在从当前位置规划导航路线…</p>
        <p v-else-if="!route" class="muted">暂时无法规划导航，请稍后重试。</p>
        <a v-if="navigationUrl" class="external" :href="navigationUrl" target="_blank" rel="noopener">
          <RhIcon name="navigate" :size="15" /> 在高德地图中打开导航
        </a>
      </div>

      <RhStops>
        <template #origin>{{ order?.originAddress || '上车点' }}</template>
        <template #destination>{{ order?.destAddress || '目的地' }}</template>
      </RhStops>

      <div class="track">
        <span>轨迹点 {{ track?.totalPoints ?? 0 }}</span>
        <span>实测 {{ formatDistance(track?.distanceMeters) }}</span>
        <span>{{ formatDuration(track?.durationSeconds) }}</span>
        <span v-if="track?.sampled" class="muted">已抽稀</span>
      </div>

      <div class="actions">
        <RhButton
          :loading="workbench.actionPending"
          :disabled="!workbench.primaryAction || workbench.primaryAction.disabled"
          @click="onPrimary"
        >
          {{ workbench.primaryAction?.label ?? '当前无可执行操作' }}
        </RhButton>
        <RhButton type="ghost" @click="router.push('/workbench')">返回工作台</RhButton>
      </div>

      <p v-if="trackLoading" class="muted">轨迹加载中…</p>
    </section>
  </div>
</template>

<style scoped>
.nav-title {
  display: flex;
  align-items: center;
  gap: 6px;
}
.nav-card {
  display: grid;
  gap: 10px;
  padding: 12px 14px;
  background: var(--rh-bg-page);
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
}
.nav-stats {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 18px;
}
.nav-stats > div {
  display: grid;
  gap: 4px;
}
.nav-stats strong {
  font-size: 19px;
  font-variant-numeric: tabular-nums;
}
.nav-stats .relocate {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 32px;
  color: var(--rh-primary-press);
  font-size: 13px;
}
.relocate:disabled {
  opacity: 0.6;
  cursor: default;
}
.route-error {
  color: var(--rh-warning);
}
.external {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--rh-primary-press);
  text-decoration: none;
}
.track {
  flex-wrap: wrap;
  display: flex;
  gap: var(--rh-space-3);
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
}
.actions {
  margin-top: auto;
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
}
</style>
