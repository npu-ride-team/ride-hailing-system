<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { loadAmap } from './loader';

/**
 * 地图容器。职责边界：
 * - 只负责"渲染中心点/标记/折线"，不做业务判断；
 * - 加载失败 emit('error') 并显示降级插槽，页面据此仍可完成选点（走服务端地址搜索）。
 */
const props = withDefaults(
  defineProps<{
    center?: [number, number];
    zoom?: number;
    markers?: { id: string; lng: number; lat: number; label?: string; kind?: string }[];
    polyline?: [number, number][];
    fitView?: boolean;
  }>(),
  { center: () => [116.397428, 39.90923], zoom: 14, markers: () => [], polyline: () => [], fitView: true },
);

const emit = defineEmits<{ ready: []; error: [string] }>();

const container = ref<HTMLDivElement | null>(null);
const failed = ref(false);
const errorText = ref('');

let map: any = null;
let AMap: any = null;
let markerMap = new Map<string, any>();
let polylineObj: any = null;

onMounted(async () => {
  try {
    AMap = await loadAmap();
    if (!container.value) return;
    map = new AMap.Map(container.value, {
      zoom: props.zoom,
      center: props.center,
      viewMode: '2D',
      resizeEnable: true,
      showLabel: true,
    });
    renderMarkers();
    renderPolyline();
    emit('ready');
  } catch (error) {
    failed.value = true;
    errorText.value = error instanceof Error ? error.message : '地图加载失败';
    emit('error', errorText.value);
  }
});

onBeforeUnmount(() => {
  map?.destroy?.();
  map = null;
  markerMap = new Map();
  polylineObj = null;
});

watch(
  () => props.center,
  (center) => {
    if (map && center) map.setCenter(center);
  },
);

watch(
  () => props.markers,
  () => renderMarkers(),
  { deep: true },
);

watch(
  () => props.polyline,
  () => renderPolyline(),
  { deep: true },
);

function renderMarkers() {
  if (!map || !AMap) return;
  const seen = new Set<string>();

  for (const spec of props.markers) {
    seen.add(spec.id);
    const position = [spec.lng, spec.lat];
    const existing = markerMap.get(spec.id);
    if (existing) {
      existing.setPosition(position);
      if (existing.getTitle?.() === spec.label) continue;
      existing.setMap(null);
    }
    const content = document.createElement('div');
    content.className = 'rh-marker';
    content.dataset.kind = spec.kind ?? '';
    if (spec.label) {
      const label = document.createElement('span');
      label.textContent = spec.label;
      content.append(label);
    }
    const marker = new AMap.Marker({
      position,
      title: spec.label,
      offset: new AMap.Pixel(-10, -10),
      content,
    });
    marker.setMap(map);
    markerMap.set(spec.id, marker);
  }

  for (const [id, marker] of markerMap) {
    if (!seen.has(id)) {
      marker.setMap(null);
      markerMap.delete(id);
    }
  }

  if (props.fitView && props.markers.length > 1) {
    map.setFitView(undefined, false, [60, 60, 60, 60]);
  }
}

function renderPolyline() {
  if (!map || !AMap) return;
  if (!props.polyline.length) {
    polylineObj?.setMap(null);
    polylineObj = null;
    return;
  }
  if (!polylineObj) {
    polylineObj = new AMap.Polyline({
      path: props.polyline,
      strokeColor: getComputedStyle(container.value!).getPropertyValue('--rh-primary').trim() || '#c94c36',
      strokeWeight: 6,
      strokeOpacity: 0.9,
      borderWeight: 2,
      lineJoin: 'round',
      showDir: true,
    });
    polylineObj.setMap(map);
  } else {
    polylineObj.setPath(props.polyline);
  }
  if (props.fitView) map.setFitView([polylineObj], false, [60, 60, 80, 60]);
}
</script>

<template>
  <div class="rh-map">
    <div ref="container" class="rh-map__canvas" />
    <div v-if="failed" class="rh-map__fallback">
      <slot name="fallback" :message="errorText">
        <div class="rh-map__notice" :title="errorText" role="status">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor"
            stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="m3 5 6-2 6 2 6-2v16l-6 2-6-2-6 2zm6-2v16m6-14v16" />
          </svg>
          地图暂不可用
        </div>
      </slot>
    </div>
  </div>
</template>

<style scoped>
.rh-map {
  position: relative;
  width: 100%;
  height: 100%;
  isolation: isolate;
  overflow: hidden;
  background: #dae5e1;
}
.rh-map__canvas {
  width: 100%;
  height: 100%;
}
.rh-map__fallback {
  position: absolute;
  inset: 0;
  background: 72% center / cover url('../../../d/src/brand/xian.webp');
  display: flex;
  justify-content: flex-end;
  align-items: flex-start;
  padding: 14px;
}
@media (max-width: 600px) {
  .rh-map__fallback { background-position-x: 81%; }
}
.rh-map__notice {
  display: flex;
  gap: 6px;
  align-items: center;
  padding: 7px 10px;
  font-size: 12px;
  box-shadow: var(--rh-shadow-card);
  border-radius: var(--rh-radius-s);
  background: rgba(255,255,255,0.92);
  color: var(--rh-text-2);
}
.rh-map :deep(.rh-marker) {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 20px;
  color: var(--rh-text-1);
}
.rh-map :deep(.rh-marker::before) {
  content: '';
  width: 14px;
  height: 14px;
  background: var(--rh-primary);
  border: 3px solid white;
  box-shadow: 0 2px 7px #202b3540;
  border-radius: 5px;
}
.rh-map :deep(.rh-marker[data-kind='pickup']::before),
.rh-map :deep(.rh-marker[data-kind='driver']::before) {
  background: var(--rh-success);
  border-radius: 50%;
}
.rh-map :deep(.rh-marker span) {
  padding: 3px 7px;
  background: white;
  border-radius: 5px;
  font-size: 12px;
  margin-top: 5px;
  white-space: nowrap;
  text-overflow: ellipsis;
  max-width: 140px;
  overflow: hidden;
  box-shadow: var(--rh-shadow-card);
}
</style>
