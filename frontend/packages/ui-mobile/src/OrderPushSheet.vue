<script setup lang="ts">
import { computed } from 'vue';
import { fenToYuan, formatDistance } from '@rh/tokens';
import { serviceTypeLabels, type DispatchTask } from '@rh/api';
import RhStops from './RhStops.vue';
import RhButton from './RhButton.vue';
import RhCountdown from './RhCountdown.vue';

/** 派单抽屉：司机端最关键的 30 秒。信息必须"一眼可判断"，按钮必须"一拇指可点到"。 */
const props = defineProps<{ task: DispatchTask | null; visible: boolean; accepting?: boolean }>();
const emit = defineEmits<{ accept: []; reject: []; expired: [] }>();

const amount = computed(() => (props.task?.estimatedAmountFen ? fenToYuan(props.task.estimatedAmountFen) : '—'));
const tripDistance = computed(() => formatDistance(props.task?.distanceMeters));
</script>

<template>
  <Teleport to="body">
    <Transition name="push">
      <div v-if="visible && task" class="push-root">
        <div class="push-mask" />
        <div class="push-card" role="dialog" aria-modal="true" aria-label="新订单">
          <div class="push-head">
            <div>
              <p class="push-head__eyebrow">新订单 · 第 {{ task.round }} 轮
                <span v-if="task.serviceType"> · 按{{ serviceTypeLabels[task.serviceType] || task.serviceType }}计费</span>
              </p>
              <p class="push-head__amount">
                <span class="push-head__symbol">¥</span>{{ amount }}
              </p>
            </div>
            <RhCountdown
              :expires-at="task.expiresAt"
              :total-seconds="30"
              @end="emit('expired')"
            />
          </div>

          <RhStops>
            <template #origin>
              <div class="stop"><small>上车点</small>{{ task.origin?.address || '乘客上车点' }}</div>
            </template>
            <template #destination>
              <div class="stop"><small>目的地</small>{{ task.dest?.address || '乘客目的地' }}</div>
            </template>
          </RhStops>

          <div class="push-meta">
            <span>行程约 {{ tripDistance }}</span>
            <span v-if="task.durationSeconds">预计 {{ Math.round(task.durationSeconds / 60) }} 分钟</span>
          </div>

          <div class="push-actions">
            <RhButton type="ghost" :disabled="accepting" :block="false" @click="emit('reject')">拒单</RhButton>
            <RhButton :loading="accepting" @click="emit('accept')">立即接单</RhButton>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.push-root {
  position: fixed;
  inset: 0;
  z-index: 1000;
  display: flex;
  align-items: flex-end;
  justify-content: center;
}
.push-mask {
  position: absolute;
  inset: 0;
  background: var(--rh-bg-mask);
}
.push-card {
  position: relative;
  width: min(100%, 470px);
  max-height: 98%;
  overflow: auto;
  background: #fff;
  border-radius: 24px 24px 0 0;
  padding: var(--rh-space-4) var(--rh-space-4) calc(var(--rh-space-4) + var(--rh-safe-bottom));
  box-shadow: var(--rh-shadow-sheet);
}
.push-head {
  display: flex;
  align-items: flex-start;
  padding-bottom: 16px;
  margin-bottom: 16px;
  border-bottom: 1px dashed var(--rh-line);
  justify-content: space-between;
}
.push-head__eyebrow {
  margin: 0;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-3);
}
.push-head__amount {
  margin: 2px 0 0;
  font-size: 36px;
  font-family: var(--rh-number);
  font-weight: 800;
  color: var(--rh-text-1);
  line-height: 1.1;
}
.push-head__symbol {
  font-size: 18px;
  margin-right: 2px;
}
.stop { padding: 10px 0; font-weight: 600; }
.stop small { display: block; font-size: 12px; font-weight: 400; color: var(--rh-text-2); }
.push-meta {
  display: flex;
  gap: var(--rh-space-4);
  margin: var(--rh-space-3) 0 var(--rh-space-4);
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
}
.push-actions {
  display: grid;
  grid-template-columns: 96px 1fr;
  gap: var(--rh-space-3);
}
.push-enter-active,
.push-leave-active {
  transition: opacity 0.2s ease;
}
.push-enter-active .push-card,
.push-leave-active .push-card {
  transition: transform 0.26s cubic-bezier(0.22, 0.61, 0.36, 1);
}
.push-enter-from,
.push-leave-to {
  opacity: 0;
}
.push-enter-from .push-card,
.push-leave-to .push-card {
  transform: translateY(100%);
}
@media (min-width: 600px) {
  .push-root { align-items: center; }
  .push-card { padding: 26px; border-radius: 16px; }
}
</style>
