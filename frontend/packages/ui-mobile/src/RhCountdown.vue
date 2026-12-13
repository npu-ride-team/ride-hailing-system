<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';

/**
 * 派单倒计时。以服务端返回的 expiresAt 为准，不信任本地时长，
 * 避免手机时间与服务器漂移导致"看起来还能接、其实已过期"。
 */
const props = defineProps<{ expiresAt: string; totalSeconds?: number }>();
const emit = defineEmits<{ end: [] }>();

const remaining = ref(0);
let timer: number | null = null;

const total = computed(() => props.totalSeconds ?? 30);
const percent = computed(() => Math.max(0, Math.min(100, (remaining.value / total.value) * 100)));

function tick() {
  const diff = Math.round((new Date(props.expiresAt).getTime() - Date.now()) / 1000);
  remaining.value = Math.max(0, diff);
  if (remaining.value <= 0) {
    stop();
    emit('end');
  }
}

function start() {
  stop();
  tick();
  timer = window.setInterval(tick, 500);
}

function stop() {
  if (timer !== null) {
    window.clearInterval(timer);
    timer = null;
  }
}

watch(() => props.expiresAt, start, { immediate: true });
onBeforeUnmount(stop);
</script>

<template>
  <div class="rh-countdown" :class="{ 'rh-countdown--urgent': remaining <= 10 }">
    <div class="rh-countdown__ring" :style="{ '--percent': `${percent}%` }">
      <span>{{ remaining }}</span>
      <small>秒</small>
    </div>
  </div>
</template>

<style scoped>
.rh-countdown__ring {
  width: 56px;
  height: 56px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  align-content: center;
  gap: 2px;
  background: conic-gradient(var(--rh-primary) var(--percent), var(--rh-primary-weak) 0);
  position: relative;
}
.rh-countdown__ring::before {
  content: '';
  position: absolute;
  inset: 4px;
  background: #fff;
  border-radius: 50%;
}
.rh-countdown__ring span {
  position: relative;
  font-size: 20px;
  font-family: var(--rh-number);
  font-weight: 700;
  color: var(--rh-primary);
  line-height: 1;
}
.rh-countdown__ring small {
  position: relative;
  font-size: 9px;
  color: var(--rh-text-3);
}
.rh-countdown--urgent .rh-countdown__ring {
  background: conic-gradient(var(--rh-danger) var(--percent), rgba(255, 49, 65, 0.15) 0);
  animation: rh-pulse 1s ease-in-out infinite;
}
.rh-countdown--urgent .rh-countdown__ring span {
  color: var(--rh-danger);
}
@keyframes rh-pulse {
  50% {
    transform: scale(1.06);
  }
}
</style>
