<script setup lang="ts">
import { computed } from 'vue';

const props = defineProps<{
  markers: { lng: number; lat: number; label: string; kind: string }[];
  path: [number, number][];
  planned?: boolean;
}>();

// 只将本单坐标等比例投影到图纸，不生成道路或尚未上报的路径。
const drawing = computed(() => {
  const points = [...props.path, ...props.markers.map((p) => [p.lng, p.lat])];
  const x = points.map((p) => p[0]);
  const y = points.map((p) => p[1]);
  const lon = (Math.max(...x) + Math.min(...x)) / 2;
  const lat = (Math.max(...y) + Math.min(...y)) / 2;
  const k = Math.cos((lat * Math.PI) / 180);
  const scale = Math.min(
    520 / Math.max(1e-6, (Math.max(...x) - Math.min(...x)) * k),
    208 / Math.max(1e-6, Math.max(...y) - Math.min(...y)),
  );
  const pos = (lng: number, latitude: number) => [320 + (lng - lon) * scale * k, 154 - (latitude - lat) * scale];
  return {
    line: props.path.map((p) => pos(p[0], p[1]).join(',')).join(' '),
    marks: props.markers.map((p) => ({ ...p, transform: 'translate(' + pos(p.lng, p.lat).join(' ') + ')' })),
  };
});
</script>

<template>
  <figure>
    <svg viewBox="0 0 640 300" role="img" aria-label="订单轨迹示意图">
      <defs>
        <pattern id="track-grid" patternUnits="userSpaceOnUse" width="30" height="30">
          <path d="M30 0H0V30" fill="none" stroke="#dae3df" />
        </pattern>
      </defs>
      <rect width="640" height="300" fill="url(#track-grid)" />
      <polyline
        v-if="path.length > 1"
        :points="drawing.line"
        :stroke="planned ? '#c94c36' : '#32628b'"
        stroke-width="5"
        stroke-linejoin="round"
        fill="none"
      />
      <g v-for="m in drawing.marks" :key="m.kind" :transform="m.transform">
        <circle
          :r="m.kind === 'driver' ? 7 : 13"
          :fill="m.kind === 'driver' ? '#32628b' : m.kind === 'pickup' ? '#107357' : '#c94c36'"
          stroke="#fff"
          stroke-width="2"
        />
        <text text-anchor="middle" :y="m.kind === 'driver' ? 33 : -21" font-size="17" fill="#202b35">
          {{ m.label }}
        </text>
      </g>
    </svg>
    <figcaption v-if="planned">{{ path.length > 1 ? '路线根据高德规划结果绘制' : '已标出所选起终点' }}</figcaption>
    <figcaption v-else>{{ path.length ? '轨迹根据司机上报的位置绘制' : '暂无定位记录，仅显示起终点' }}</figcaption>
  </figure>
</template>

<style scoped>
figure {
  margin: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
  align-items: center;
  background: #edf3f0;
  border-radius: 10px;
  overflow: hidden;
}
svg {
  display: block;
  width: 100%;
  max-height: min(320px, 100%);
}
figcaption {
  font-size: 12px;
  color: var(--rh-text-2);
  padding: 10px 14px;
}
</style>
