<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { amapConfigured, MapCanvas } from '@rh/map';
import { RhAmount, RhButton, RhIcon, RhStops } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { get, humanize } from '@rh/api';
import type { TrackView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';
import { integrated } from '../../stores/session';
import TripMeter from '../c-workbench/TripMeter.vue';
import DevicePosition from '../c-workbench/DevicePosition.vue';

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
let trackAttempt = 0;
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
  const list: { id: string; lng: number; lat: number; label?: string; kind?: string }[] = [];
  if (position.current) list.push({
    id: 'self', lng: position.current.lng, lat: position.current.lat,
    label: '我的位置', kind: 'driver',
  });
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
  if (!dest || !position.current) return '';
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

// 路线服务拒绝不足 10 米的请求。仅提示司机核对，不能代替服务端到达校验。
const nearTarget = computed(() => Boolean(
  target.value && position.located && position.current && movedMeters(position.current, target.value) <= 11
));

async function loadRoute(force = false) {
  const dest = target.value;
  if (!dest || !position.current || nearTarget.value || !amapConfigured()) {
    ++routeAttempt;
    routeLoading.value = false;
    route.value = null;
    routeError.value = '';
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
  const attempt = ++trackAttempt;
  trackLoading.value = true;
  try {
    const response = await get<TrackView>(`/api/point/track/${order.value.orderId}`);
    if (attempt === trackAttempt) track.value = response;
  } catch {
    if (attempt === trackAttempt) track.value = null;
  } finally {
    if (attempt === trackAttempt) trackLoading.value = false;
  }
}

// 工作台和导航读取同一个服务端状态，直接打开子路由也要等首轮同步完成。
watch([order, () => workbench.loading], ([current, loading], [previous]) => {
  if (loading || !workbench.workStatus || workbench.lastError) return;
  if (!current || current.originLng == null || (previous && previous.orderId !== current.orderId)) {
    void router.replace('/workbench');
    return;
  }
  const mode = current.status === 5 ? 'onboard' : 'pickup';
  if (props.mode !== mode) {
    void router.replace('/trip/' + mode);
    return;
  }
  void loadTrack();
}, { immediate: true });
watch(() => [target.value?.lng, target.value?.lat].join(','), () => void loadRoute(true), { immediate: true });
watch([() => position.current, () => position.located], () => void loadRoute());

function onPrimary() {
  const action = workbench.primaryAction;
  if (action && !action.disabled) void workbench.performAction(action.action);
}
</script>

<template>
  <div class="page road-view">
    <MapCanvas
      v-if="position.current || target"
      class="map"
      :center="position.current ? [position.current.lng, position.current.lat] : target ? [target.lng, target.lat] : undefined"
      :markers="markers"
      :polyline="polyline"
      :zoom="15"
    />
    <div v-else class="map inactive-map">正在读取行程位置…</div>

    <section class="controls">
      <header class="row">
        <div>
          <p class="muted">订单 #{{ order?.orderId }}</p>
          <h2 class="title nav-title"><RhIcon name="navigate" :size="17" /> {{ title }}</h2>
        </div>
        <span class="muted">预估 <RhAmount :fen="order?.estimatedAmountFen" size="large" /></span>
      </header>

      <a v-if="integrated && order" :href="'/journey.html?id=' + order.orderId">乘客资料与联系</a>
      <TripMeter v-if="order && order.status === 5" :key="order.orderId" :order-id="order.orderId" />
      <div class="nav-card" aria-live="polite">
        <div v-if="route" class="nav-stats">
          <div>
            <p class="muted">{{ props.mode === 'onboard' ? '距目的地' : '距上车点' }}</p>
            <strong>{{ route ? formatDistance(route.distanceMeters) : routeLoading ? '规划中…' : '—' }}</strong>
          </div>
          <div>
            <p class="muted">预计用时</p>
            <strong>{{ route && !routeLoading ? formatDuration(route.durationSeconds) : '—' }}</strong>
          </div>
        </div>
        <p v-if="nearTarget" class="muted near-target">定位显示已在{{ target?.label }}附近，请核对实际位置。</p>
        <p v-else-if="routeError" class="muted route-error">导航路线暂不可用。{{ routeError }}</p>
        <p v-else-if="routeLoading" class="muted">正在从当前位置规划导航路线…</p>
        <p v-else-if="!position.located" class="muted">定位后可打开导航。</p>
        <p v-else-if="!route" class="muted">内置路线暂不可用，可在高德地图中导航。</p>
        <a v-if="navigationUrl" class="external" :href="navigationUrl" target="_blank" rel="noopener noreferrer">
          <RhIcon name="navigate" :size="15" /> 在高德地图中打开导航
        </a>
      </div>

      <RhStops>
        <template #origin>{{ order?.originAddress || '上车点' }}</template>
        <template #destination>{{ order?.destAddress || '目的地' }}</template>
      </RhStops>

      <div class="track">
        <span>轨迹点 {{ track?.totalPoints ?? 0 }}</span>
        <span>轨迹距离 {{ formatDistance(track?.distanceMeters) }}</span>
        <span>{{ formatDuration(track?.durationSeconds) }}</span>
        <span v-if="track?.sampled" class="muted">已抽稀</span>
      </div>

      <div class="actions">
        <DevicePosition @update="loadTrack" />
        <RhButton
          id="driver-primary"
          :loading="workbench.actionPending"
          :disabled="!workbench.primaryAction || workbench.primaryAction.disabled || position.sending"
          @click="onPrimary"
        >
          {{ workbench.primaryAction?.label ?? '当前无可执行操作' }}
        </RhButton>
        <button v-if="order && order.status < 5" class="cancel" :disabled="workbench.actionPending || position.sending" @click="workbench.cancelCurrent()">取消订单</button>
        <RhButton v-if="!integrated" type="ghost" @click="router.push('/workbench')">返回工作台</RhButton>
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
.cancel { color: var(--rh-text-2); padding: 8px 0; font-size: 13px; }
.actions {
  margin-top: auto;
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
}
</style>
