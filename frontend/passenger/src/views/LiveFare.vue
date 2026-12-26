<script setup lang="ts">
import { useLiveFare } from '../useLiveFare';
const props = defineProps<{ id: number }>();
const { reading, failed } = useLiveFare(() => props.id);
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
