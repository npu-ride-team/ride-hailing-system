<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import { http } from '@rh/api';
const props = defineProps<{ id: number }>();
type Reading = { amount: number; distanceKm: number; durationMinutes: number; ruleVersion: number };
const reading = ref<Reading>();
const failed = ref(false);
async function update() {
  const id = props.id;
  if (document.hidden) return;
  try {
    const { data } = await http.get<Reading>('/api/orders/' + id + '/meter', {
      headers: { Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') },
    });
    if (id === props.id) {
      reading.value = data;
      failed.value = false;
    }
  } catch {
    if (id === props.id) failed.value = true;
  }
}
watch(
  () => props.id,
  () => {
    reading.value = undefined;
    void update();
  },
  { immediate: true },
);
const timer = setInterval(update, 5000);
onUnmounted(() => clearInterval(timer));
</script>
<template>
  <p class="live-fare" aria-live="polite">
    <template v-if="failed">计费同步中断，正在重试。最终金额以账单为准。</template>
    <template v-else-if="reading">
      <strong>累计 ¥{{ Number(reading.amount).toFixed(2) }}</strong>
      <span>{{ reading.distanceKm }} 公里</span>
      <span>{{ reading.durationMinutes }} 分钟</span>
      <span>规则 V{{ reading.ruleVersion }}</span>
    </template>
    <template v-else>正在获取计费记录…</template>
  </p>
</template>
<style scoped>
.live-fare {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 8px 0;
  font-size: 13px;
}
.live-fare strong {
  color: #973e2d;
}
</style>
