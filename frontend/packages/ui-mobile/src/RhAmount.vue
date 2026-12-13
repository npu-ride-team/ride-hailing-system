<script setup lang="ts">
import { computed } from 'vue';
import { fenToYuan } from '@rh/tokens';

/** 金额展示：只做"分 → 元"，不参与任何计算。 */
const props = withDefaults(
  defineProps<{ fen?: number | null; size?: 'large' | 'normal' | 'small'; muted?: boolean }>(),
  { fen: null, size: 'normal', muted: false },
);

const display = computed(() => (props.fen === null || props.fen === undefined ? '—' : fenToYuan(props.fen)));
</script>

<template>
  <span class="rh-amount" :class="[`rh-amount--${size}`, { 'rh-amount--muted': muted }]">
    <small>¥</small>{{ display }}
  </span>
</template>

<style scoped>
.rh-amount {
  font-weight: 700;
  font-family: var(--rh-number);
  white-space: nowrap;
  color: var(--rh-text-1);
  font-variant-numeric: tabular-nums;
}
.rh-amount small {
  font-size: 0.72em;
  margin-right: 1px;
  font-weight: 600;
}
.rh-amount--large {
  font-size: var(--rh-font-display);
}
.rh-amount--normal {
  font-size: var(--rh-font-subtitle);
}
.rh-amount--small {
  font-size: var(--rh-font-caption);
}
.rh-amount--muted {
  color: var(--rh-text-3);
}
</style>
