<script setup lang="ts">
import { computed } from 'vue';

/** 订单/任务状态标签。颜色语义：进行中=朱砂红、成功=绿、危险=红、中性=灰。 */
const props = defineProps<{ status: number | string; text?: string }>();

const label = computed(() => {
  if (props.text) return props.text;
  const map: Record<string, string> = {
    CREATED: '待接单',
    PUSHED: '待接单',
    ACCEPTED: '已接单',
    REJECTED: '已拒单',
    EXPIRED: '已超时',
    CANCELLED: '已取消',
    OFFLINE: '已收车',
    ONLINE: '接单中',
    BUSY: '服务中',
  };
  return map[String(props.status)] ?? String(props.status);
});

const tone = computed(() => {
  const key = String(props.status);
  if (['ACCEPTED', 'ONLINE', 'BUSY', 2, 3, 4, 5].includes(key as never)) return 'primary';
  if (['PUSHED', 'CREATED', 1].includes(key as never)) return 'warning';
  if (['CANCELLED', 'REJECTED', 'EXPIRED', 9].includes(key as never)) return 'muted';
  if ([8, 'PAID'].includes(key as never)) return 'success';
  return 'muted';
});
</script>

<template>
  <span class="rh-tag" :class="`rh-tag--${tone}`">{{ label }}</span>
</template>

<style scoped>
.rh-tag {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 6px;
  font-size: var(--rh-font-tiny);
  font-weight: 500;
}
.rh-tag--primary {
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
}
.rh-tag--warning {
  background: #fff7e6;
  color: var(--rh-warning);
}
.rh-tag--success {
  background: #e8f9f1;
  color: var(--rh-success);
}
.rh-tag--muted {
  background: var(--rh-bg-page);
  color: var(--rh-text-3);
}
</style>
