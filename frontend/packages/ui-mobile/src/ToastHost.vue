<script setup lang="ts">
import { useToastState } from './toast';

const state = useToastState();
</script>

<template>
  <Teleport to="body">
    <div class="rh-toast-host" role="status" aria-live="polite">
      <TransitionGroup name="rh-toast">
        <div v-for="item in state.items" :key="item.id" class="rh-toast" :class="`rh-toast--${item.type}`">
          {{ item.message }}
        </div>
      </TransitionGroup>
    </div>
  </Teleport>
</template>

<style scoped>
.rh-toast-host {
  position: fixed;
  left: 0;
  right: 0;
  top: 8%;
  z-index: 1200;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  pointer-events: none;
  padding: 0 var(--rh-space-6);
}
.rh-toast {
  max-width: 320px;
  padding: 10px 16px;
  border-radius: var(--rh-radius-m);
  background: var(--rh-text-1);
  color: #fff;
  font-size: var(--rh-font-body);
  line-height: 1.4;
  text-align: center;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.18);
}
.rh-toast--error {
  background: var(--rh-danger);
}
.rh-toast--success {
  background: var(--rh-success);
}
.rh-toast-enter-active,
.rh-toast-leave-active {
  transition: all 0.2s ease;
}
.rh-toast-enter-from,
.rh-toast-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}
</style>
