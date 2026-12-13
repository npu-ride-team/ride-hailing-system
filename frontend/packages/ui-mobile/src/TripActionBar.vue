<script setup lang="ts">
import RhButton from './RhButton.vue';

/** 行程底部操作栏：一个主按钮（由服务端允许的动作决定）+ 一个次要按钮。 */
withDefaults(
  defineProps<{
    primaryLabel: string;
    secondaryLabel?: string;
    primaryLoading?: boolean;
    primaryDisabled?: boolean;
    hint?: string;
  }>(),
  { secondaryLabel: '', primaryLoading: false, primaryDisabled: false, hint: '' },
);

const emit = defineEmits<{ primary: []; secondary: [] }>();
</script>

<template>
  <div class="trip-bar">
    <div v-if="hint" class="trip-bar__hint">{{ hint }}</div>
    <div class="trip-bar__actions">
      <RhButton
        v-if="secondaryLabel"
        type="ghost"
        class="trip-bar__secondary"
        @click="emit('secondary')"
      >
        {{ secondaryLabel }}
      </RhButton>
      <RhButton :loading="primaryLoading" :disabled="primaryDisabled" @click="emit('primary')">
        {{ primaryLabel }}
      </RhButton>
    </div>
  </div>
</template>

<style scoped>
.trip-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  max-width: 600px;
  margin: auto;
  background: var(--rh-bg-card);
  border-radius: var(--rh-radius-m) var(--rh-radius-m) 0 0;
  padding: var(--rh-space-3) var(--rh-space-4) calc(var(--rh-space-3) + var(--rh-safe-bottom));
  box-shadow: var(--rh-shadow-sheet);
  z-index: 800;
}
.trip-bar__hint {
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
  margin-bottom: var(--rh-space-2);
  text-align: center;
}
.trip-bar__actions {
  display: flex;
  gap: var(--rh-space-3);
}
.trip-bar__secondary {
  flex: none;
  width: 96px;
}
</style>
