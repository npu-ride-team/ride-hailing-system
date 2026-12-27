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
    /** Optional reported trace layer, drawn only from valid saved points. */
    tracePath?: [number, number][];
    fitView?: boolean;
    /** 乘客全览一次纳入所有标记和折线，避免连续缩放动画相互覆盖。 */
    overview?: 'plan' | 'trace';
  }>(),
  {
    center: () => [116.397428, 39.90923],
    zoom: 14,
    markers: () => [],
    polyline: () => [],
    tracePath: () => [],
    fitView: true,
  },
);

const emit = defineEmits<{ ready: []; error: [string] }>();

const container = ref<HTMLDivElement | null>(null);
const failed = ref(false);
const errorText = ref('');

let map: any = null;
let AMap: any = null;
let markerMap = new Map<string, any>();
let polylineObj: any = null;
let traceLineObj: any = null;
let resizeObserver: ResizeObserver | undefined;
let pendingFit = 0;
let lastBounds = '';

function coordinateOf(value: unknown): number | null {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  if (typeof value === 'string' && value.trim() !== '') {
    const number = Number(value);
    return Number.isFinite(number) ? number : null;
  }
  return null;
}

function validTracePath(): [number, number][] {
  const source = Array.isArray(props.tracePath) ? props.tracePath : [];
  const points: [number, number][] = [];
  for (const point of source) {
    if (!Array.isArray(point)) continue;
    const lng = coordinateOf(point[0]);
    const lat = coordinateOf(point[1]);
    if (lng === null || lat === null || (lng === 0 && lat === 0)) continue;
    if (Math.abs(lng) > 180 || Math.abs(lat) > 90) continue;
    points.push([lng, lat]);
  }
  return points;
}

function fitOverview() {
  if (!props.overview || !props.fitView || !map || pendingFit) return;
  pendingFit = window.requestAnimationFrame(() => {
    pendingFit = 0;
    const el = container.value;
    if (!el || !map || !el.clientWidth || !el.clientHeight) return;
    const overlays = [...markerMap.values()];
    if (polylineObj) overlays.push(polylineObj);
    if (traceLineObj) overlays.push(traceLineObj);
    if (overlays.length < 2) {
      lastBounds = '';
      map.setZoomAndCenter(props.zoom, props.center, true);
      return;
    }
    // 只在范围或容器变化时调整，避免订单轮询每次都把乘客拖动后的地图拉回去。
    const lng = props.markers.map((p) => p.lng);
    const lat = props.markers.map((p) => p.lat);
    for (const point of props.polyline) {
      lng.push(point[0]);
      lat.push(point[1]);
    }
    if (traceLineObj) {
      for (const point of validTracePath()) {
        lng.push(point[0]);
        lat.push(point[1]);
      }
    }
    const bounds = [
      el.clientWidth,
      el.clientHeight,
      Math.min(...lng),
      Math.max(...lng),
      Math.min(...lat),
      Math.max(...lat),
    ].join(',');
    if (bounds === lastBounds) return;
    const margin = Math.min(80, Math.floor(Math.min(el.clientWidth, el.clientHeight) * 0.26));
    map.setFitView(overlays, true, [margin, margin, margin, margin], 16);
    lastBounds = bounds;
  });
}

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
    renderTrace();
    if (props.overview) {
      const afterLoad = () => {
        map?.off('complete', afterLoad);
        lastBounds = '';
        fitOverview();
      };
      map.on('complete', afterLoad);
      resizeObserver = new ResizeObserver(fitOverview);
      resizeObserver.observe(container.value);
      fitOverview();
    }
    emit('ready');
  } catch (error) {
    failed.value = true;
    errorText.value = error instanceof Error ? error.message : '地图加载失败';
    emit('error', errorText.value);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  if (pendingFit) window.cancelAnimationFrame(pendingFit);
  traceLineObj?.setMap(null);
  polylineObj?.setMap(null);
  map?.destroy?.();
  map = null;
  markerMap = new Map();
  polylineObj = null;
  traceLineObj = null;
});

watch(
  () => props.center,
  (center) => {
    if (props.overview) fitOverview();
    else if (map && center) map.setCenter(center);
  },
);

watch(
  () => props.markers,
  () => renderMarkers(),
  { deep: true },
);

watch(
  () => [props.polyline, props.overview],
  () => renderPolyline(),
  { deep: true },
);
watch(
  () => props.tracePath,
  () => renderTrace(),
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

  if (props.overview) fitOverview();
  else if (props.fitView && props.markers.length > 1) {
    map.setFitView(undefined, false, [60, 60, 60, 60]);
  }
}

function renderPolyline() {
  if (!map || !AMap) return;
  if (props.polyline.length < (props.overview ? 2 : 1)) {
    polylineObj?.setMap(null);
    polylineObj = null;
    if (props.overview) fitOverview();
    return;
  }
  const strokeColor =
    props.overview === 'trace'
      ? '#32628b'
      : getComputedStyle(container.value!).getPropertyValue('--rh-primary').trim() || '#c94c36';
  if (!polylineObj) {
    polylineObj = new AMap.Polyline({
      path: props.polyline,
      strokeColor,
      strokeWeight: 6,
      strokeOpacity: 0.9,
      borderWeight: 2,
      lineJoin: 'round',
      showDir: true,
    });
    polylineObj.setMap(map);
  } else {
    if (props.overview) polylineObj.setOptions({ strokeColor });
    polylineObj.setPath(props.polyline);
  }
  if (props.overview) fitOverview();
  else if (props.fitView)
    map.setFitView(traceLineObj ? [polylineObj, traceLineObj] : [polylineObj], false, [60, 60, 80, 60]);
}

function fitWithTrace() {
  const lines: any[] = [];
  if (polylineObj) lines.push(polylineObj);
  if (traceLineObj) lines.push(traceLineObj);
  if (lines.length) map.setFitView(lines, false, [60, 60, 80, 60]);
  else if (props.markers.length > 1) map.setFitView(undefined, false, [60, 60, 60, 60]);
}

function renderTrace() {
  if (!map || !AMap) return;
  const points = validTracePath();
  if (points.length < 2) {
    // Without two valid reported points, draw nothing and leave the default view untouched.
    if (!traceLineObj) return;
    traceLineObj.setMap(null);
    traceLineObj = null;
    if (props.overview) fitOverview();
    else if (props.fitView) fitWithTrace();
    return;
  }
  if (!traceLineObj) {
    traceLineObj = new AMap.Polyline({
      path: points,
      strokeColor: '#32628b',
      strokeWeight: 5,
      strokeOpacity: 0.95,
      borderWeight: 2,
      lineJoin: 'round',
      showDir: true,
    });
    traceLineObj.setMap(map);
  } else {
    traceLineObj.setPath(points);
  }
  if (props.overview) fitOverview();
  else if (props.fitView) fitWithTrace();
}
</script>

<template>
  <div class="rh-map">
    <div ref="container" class="rh-map__canvas" />
    <div v-if="failed" class="rh-map__fallback">
      <slot name="fallback" :message="errorText">
        <div class="rh-map__notice" :title="errorText" role="status">
          <svg
            width="16"
            height="16"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.8"
            stroke-linecap="round"
            stroke-linejoin="round"
            aria-hidden="true"
          >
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
  .rh-map__fallback {
    background-position-x: 81%;
  }
}
.rh-map__notice {
  display: flex;
  gap: 6px;
  align-items: center;
  padding: 7px 10px;
  font-size: 12px;
  box-shadow: var(--rh-shadow-card);
  border-radius: var(--rh-radius-s);
  background: rgba(255, 255, 255, 0.92);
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
