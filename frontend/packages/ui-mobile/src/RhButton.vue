<script setup lang="ts">
/** 主/次/危险按钮：使用行间统一尺寸和按压态。 */
withDefaults(
  defineProps<{
    type?: 'primary' | 'secondary' | 'ghost' | 'danger';
    size?: 'large' | 'normal' | 'small';
    block?: boolean;
    loading?: boolean;
    disabled?: boolean;
  }>(),
  { type: 'primary', size: 'large', block: true, loading: false, disabled: false },
);

const emit = defineEmits<{ click: [] }>();

function onClick() {
  emit('click');
}
</script>

<template>
  <button
    class="rh-btn"
    :class="[`rh-btn--${type}`, `rh-btn--${size}`, { 'rh-btn--block': block }]"
    :disabled="disabled || loading"
    @click="onClick"
  >
    <span v-if="loading" class="rh-btn__spinner" />
    <slot />
  </button>
</template>

<style scoped>
.rh-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: var(--rh-btn-h);
  padding: 0 var(--rh-space-5);
  border-radius: var(--rh-btn-radius);
  font-size: var(--rh-font-body);
  font-weight: 600;
  transition:
    transform 0.08s ease,
    background 0.15s ease,
    opacity 0.15s ease;
}
.rh-btn--block {
  width: 100%;
}
.rh-btn--normal {
  height: 42px;
  font-size: var(--rh-font-body);
  border-radius: var(--rh-radius-m);
}
.rh-btn--small {
  height: 38px;
  padding: 0 var(--rh-space-3);
  font-size: var(--rh-font-caption);
  border-radius: var(--rh-radius-s);
}
.rh-btn--primary {
  background: var(--rh-primary);
  color: #fff;
}
.rh-btn--primary:hover:not(:disabled) {
  background: var(--rh-primary-press);
}
.rh-btn--primary:active {
  background: var(--rh-primary-press);
  transform: scale(0.99);
}
.rh-btn--secondary {
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
}
.rh-btn--ghost {
  background: #fff;
  color: var(--rh-text-1);
  border: 1px solid var(--rh-line);
}
.rh-btn--danger {
  background: #fff;
  color: var(--rh-danger);
  border: 1px solid var(--rh-danger);
}
.rh-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.rh-btn__spinner {
  width: 16px;
  height: 16px;
  border: 2px solid rgba(255, 255, 255, 0.5);
  border-top-color: #fff;
  border-radius: 50%;
  animation: rh-spin 0.8s linear infinite;
}
@keyframes rh-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
