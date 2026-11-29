<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { MapCanvas } from '@rh/map';
import { RhAmount, RhButton, toast } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { get } from '@rh/api';
import type { TrackView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';

/** 接驾/行程详情：地图 + 轨迹 + 主操作。 */
const props = defineProps<{ mode: 'pickup' | 'onboard' }>();

const router = useRouter();
const workbench = useWorkbench();
const position = usePosition();

const track = ref<TrackView | null>(null);
const polyline = ref<[number, number][]>([]);
const trackLoading = ref(false);

const order = computed(() => workbench.order);
const title = computed(() => (props.mode === 'pickup' ? '前往乘客上车点' : '行程进行中'));
const target = computed(() => {
  if (!order.value) return null;
  if (props.mode === 'onboard' && order.value.destLng) {
    return { lng: Number(order.value.destLng), lat: Number(order.value.destLat) };
  }
  if (order.value.originLng) {
    return { lng: Number(order.value.originLng), lat: Number(order.value.originLat) };
  }
  return null;
});

const markers = computed(() => {
  const list = [
    { id: 'self', lng: position.current.lng, lat: position.current.lat, label: '我', kind: 'driver' },
  ];
  if (order.value?.originLng) {
    list.push({
      id: 'pickup',
      lng: Number(order.value.originLng),
      lat: Number(order.value.originLat),
      label: '上车点',
      kind: 'pickup',
    });
  }
  if (order.value?.destLng) {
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

onMounted(async () => {
  await workbench.refresh();
  if (!order.value) {
    toast('当前没有进行中的订单', 'info');
    void router.replace('/workbench');
    return;
  }
  await Promise.all([loadRoute(), loadTrack()]);
});

async function loadRoute() {
  if (!target.value) return;
  try {
    const route = await get<{ polyline: [number, number][] }>('/api/route', {
      originLng: position.current.lng,
      originLat: position.current.lat,
      destLng: target.value.lng,
      destLat: target.value.lat,
    });
    polyline.value = route.polyline;
  } catch {
    polyline.value = [];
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

async function onPrimary() {
  const action = workbench.primaryAction;
  if (!action || action.disabled) return;
  await workbench.performAction(action.action);
  await loadTrack();
  if (workbench.phase === 'SETTLE' || workbench.phase === 'DONE') {
    void router.replace('/workbench');
  }
}
</script>

<template>
  <div class="page">
    <MapCanvas
      class="map"
      :center="[position.current.lng, position.current.lat]"
      :markers="markers"
      :polyline="polyline"
      :zoom="15"
    />

    <section class="card">
      <header class="row">
        <div>
          <p class="muted">{{ order?.orderId }} · v{{ order?.version }}</p>
          <h2 class="title">{{ title }}</h2>
        </div>
        <RhAmount :fen="order?.estimatedAmountFen" size="large" />
      </header>

      <div class="route">
        <p class="route__line"><i class="dot dot--start" />{{ order?.originAddress || '上车点' }}</p>
        <p class="route__line"><i class="dot dot--end" />{{ order?.destAddress || '目的地' }}</p>
      </div>

      <div class="track">
        <span>轨迹点 {{ track?.totalPoints ?? 0 }}</span>
        <span>实测 {{ formatDistance(track?.distanceMeters) }}</span>
        <span>{{ formatDuration(track?.durationSeconds) }}</span>
        <span v-if="track?.sampled" class="muted">已抽稀</span>
      </div>

      <div class="actions">
        <RhButton
          :loading="workbench.actionPending"
          :disabled="workbench.primaryAction?.disabled"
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
.map {
  position: absolute;
  inset: 0;
}
.card {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  border-radius: var(--rh-sheet-radius) var(--rh-sheet-radius) 0 0;
  box-shadow: var(--rh-shadow-sheet);
  padding: var(--rh-space-4);
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-3);
}
.route {
  padding: var(--rh-space-2) var(--rh-space-3);
  background: var(--rh-bg-page);
  border-radius: var(--rh-radius-s);
}
.route__line {
  display: flex;
  align-items: center;
  gap: var(--rh-space-2);
  margin: 0;
  font-size: var(--rh-font-caption);
  line-height: 1.7;
}
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
.dot--start {
  background: var(--rh-success);
}
.dot--end {
  background: var(--rh-danger);
}
.track {
  display: flex;
  gap: var(--rh-space-3);
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
}
.actions {
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
}
</style>
