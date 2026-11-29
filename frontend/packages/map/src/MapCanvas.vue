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
      continue;
    }
    const marker = new AMap.Marker({
      position,
      title: spec.label,
      offset: new AMap.Pixel(-13, -30),
      content: `<div style="display:flex;flex-direction:column;align-items:center">
        <div style="width:30px;height:30px;border-radius:50%;background:${spec.kind === 'driver' ? '#1677FF' : '#FF7A00'};
          border:3px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,.25)"></div>
        ${spec.label ? `<span style="margin-top:2px;font-size:11px;color:#141414;background:#fff;padding:1px 5px;border-radius:6px;box-shadow:0 1px 4px rgba(0,0,0,.12)">${spec.label}</span>` : ''}
      </div>`,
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
      strokeColor: '#FF7A00',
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
        <div class="rh-map__fallback-box">
          <strong>地图加载失败</strong>
          <p>{{ errorText }}</p>
          <p class="hint">可继续使用地址搜索完成选点，不影响下单。</p>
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
  overflow: hidden;
  background: #eef1f5;
}
.rh-map__canvas {
  width: 100%;
  height: 100%;
}
.rh-map__fallback {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  padding: var(--rh-space-6);
  background: repeating-linear-gradient(45deg, #f7f8fa, #f7f8fa 10px, #eef1f5 10px, #eef1f5 20px);
}
.rh-map__fallback-box {
  background: var(--rh-bg-card);
  border-radius: var(--rh-radius-m);
  padding: var(--rh-space-4);
  box-shadow: var(--rh-shadow-card);
  text-align: center;
  max-width: 280px;
}
.rh-map__fallback-box p {
  margin: var(--rh-space-2) 0 0;
  color: var(--rh-text-2);
  font-size: var(--rh-font-caption);
}
.rh-map__fallback-box .hint {
  color: var(--rh-text-3);
}
</style>
