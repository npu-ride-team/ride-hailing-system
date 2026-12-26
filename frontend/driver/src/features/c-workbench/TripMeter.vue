<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { http } from '@rh/api';
import { usePosition } from '../../stores/position';

const props = defineProps<{ orderId: string }>();
const position = usePosition();
const reading = ref<{ distanceKm: number; durationSeconds: number; amount: number; ruleVersion: number }>();
let timer: number | undefined;
let pending = false;
const failed = ref(false);

async function refresh() {
  if (pending || document.hidden) return;
  pending = true;
  try {
    const response = await http.get('/api/orders/' + props.orderId + '/meter');
    reading.value = response.data;
    failed.value = false;
  } catch {
    failed.value = true;
  } finally {
    pending = false;
  }
}
watch(
  () => position.simulation?.stage,
  (stage) => {
    if (stage === 'paused' || stage === 'arrived') void refresh();
  },
);
onMounted(() => {
  void refresh();
  timer = window.setInterval(refresh, 5000);
  document.addEventListener('visibilitychange', refresh);
});
onBeforeUnmount(() => {
  window.clearInterval(timer);
  document.removeEventListener('visibilitychange', refresh);
});
</script>

<template>
  <section class="meter" aria-label="实时计费">
    <template v-if="reading">
      <span
        >已行驶 {{ reading.distanceKm.toFixed(2) }} 公里　{{ Math.floor(reading.durationSeconds / 60) }} 分
        {{ reading.durationSeconds % 60 }} 秒</span
      >
      <b>累计 ¥{{ reading.amount.toFixed(2) }}</b>
    </template>
    <span v-if="failed">计费数据更新失败，正在重试</span>
    <span v-else-if="!reading">正在读取行程计费…</span>
  </section>
</template>

<style scoped>
.meter {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: space-between;
  align-items: center;
  margin: 10px 0;
  padding: 12px;
  background: var(--rh-primary-weak);
  border-radius: var(--rh-radius-m);
  font-size: 14px;
}
.meter b {
  color: var(--rh-primary-press);
  font-variant-numeric: tabular-nums;
}
</style>
