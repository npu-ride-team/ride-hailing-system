<script setup lang="ts">
import { computed } from 'vue';
import { fenToYuan, formatDistance } from '@rh/tokens';
import type { DispatchTask } from '@rh/api';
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
        <div class="push-card">
          <div class="push-head">
            <div>
              <p class="push-head__eyebrow">新订单 · 第 {{ task.round }} 轮</p>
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

          <div class="push-route">
            <div class="push-route__row">
              <i class="dot dot--start" />
              <div>
                <p class="push-route__label">上车点</p>
                <p class="push-route__text">{{ task.origin?.address || '乘客上车点' }}</p>
              </div>
            </div>
            <div v-if="task.dest" class="push-route__row">
              <i class="dot dot--end" />
              <div>
                <p class="push-route__label">目的地</p>
                <p class="push-route__text">{{ task.dest.address || '乘客目的地' }}</p>
              </div>
            </div>
          </div>

          <div class="push-meta">
            <span>行程约 {{ tripDistance }}</span>
            <span v-if="task.durationSeconds">预计 {{ Math.round(task.durationSeconds / 60) }} 分钟</span>
          </div>

          <div class="push-actions">
            <RhButton type="ghost" :block="false" @click="emit('reject')">拒单</RhButton>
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
}
.push-mask {
  position: absolute;
  inset: 0;
  background: rgba(0, 0, 0, 0.35);
}
.push-card {
  position: relative;
  width: 100%;
  background: #fff;
  border-radius: 24px 24px 0 0;
  padding: var(--rh-space-4) var(--rh-space-4) calc(var(--rh-space-4) + var(--rh-safe-bottom));
  box-shadow: var(--rh-shadow-sheet);
}
.push-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}
.push-head__eyebrow {
  margin: 0;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-3);
}
.push-head__amount {
  margin: 2px 0 0;
  font-size: 34px;
  font-weight: 800;
  color: var(--rh-text-1);
  line-height: 1.1;
}
.push-head__symbol {
  font-size: 18px;
  margin-right: 2px;
}
.push-route {
  margin: var(--rh-space-4) 0 0;
  padding: var(--rh-space-3);
  background: var(--rh-bg-page);
  border-radius: var(--rh-radius-m);
}
.push-route__row {
  display: flex;
  gap: var(--rh-space-3);
  align-items: flex-start;
}
.push-route__row + .push-route__row {
  margin-top: var(--rh-space-3);
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  flex: none;
}
.dot--start {
  background: var(--rh-success);
}
.dot--end {
  background: var(--rh-danger);
}
.push-route__label {
  margin: 0;
  font-size: var(--rh-font-tiny);
  color: var(--rh-text-3);
}
.push-route__text {
  margin: 2px 0 0;
  font-size: var(--rh-font-body);
  color: var(--rh-text-1);
  line-height: 1.35;
}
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
</style>
