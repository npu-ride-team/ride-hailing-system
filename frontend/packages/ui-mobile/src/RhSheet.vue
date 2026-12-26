<script setup lang="ts">
/** 底部抽屉：手机上拉，桌面居中。 */
const props = withDefaults(
  defineProps<{ modelValue: boolean; title?: string; closable?: boolean; height?: string }>(),
  { title: '', closable: true, height: 'auto' },
);

const emit = defineEmits<{ 'update:modelValue': [boolean] }>();

function close() {
  emit('update:modelValue', false);
}
</script>

<template>
  <Teleport to="body">
    <Transition name="rh-sheet">
      <div v-if="modelValue" class="rh-sheet-root">
        <div class="rh-sheet-mask" @click="closable && close()" />
        <div
          class="rh-sheet"
          role="dialog"
          aria-modal="true"
          :aria-label="title"
          @keydown.esc="closable && close()"
          :style="{ height: props.height }"
        >
          <div class="rh-sheet__handle" />
          <header v-if="title || $slots.header" class="rh-sheet__header">
            <slot name="header">
              <h3>{{ title }}</h3>
            </slot>
            <button v-if="closable" class="rh-sheet__close" aria-label="关闭" @click="close">×</button>
          </header>
          <div class="rh-sheet__body">
            <slot />
          </div>
          <footer v-if="$slots.footer" class="rh-sheet__footer">
            <slot name="footer" />
          </footer>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.rh-sheet-root {
  position: fixed;
  inset: 0;
  z-index: 900;
  display: flex;
  flex-direction: column;
  justify-content: flex-end;
}
.rh-sheet-mask {
  position: absolute;
  inset: 0;
  background: var(--rh-bg-mask);
}
.rh-sheet {
  position: relative;
  background: var(--rh-bg-card);
  border-radius: var(--rh-sheet-radius) var(--rh-sheet-radius) 0 0;
  box-shadow: var(--rh-shadow-sheet);
  padding-bottom: calc(var(--rh-space-3) + var(--rh-safe-bottom));
  max-height: 86vh;
  display: flex;
  flex-direction: column;
}
.rh-sheet__handle {
  width: 36px;
  height: 4px;
  border-radius: 2px;
  background: var(--rh-line);
  margin: 10px auto 0;
  flex: none;
}
.rh-sheet__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--rh-space-3) var(--rh-space-4) 0;
}
.rh-sheet__header h3 {
  margin: 0;
  font-size: var(--rh-font-subtitle);
  font-weight: 600;
}
.rh-sheet__close {
  width: 38px;
  height: 38px;
  font-size: 24px;
  line-height: 1;
  color: var(--rh-text-3);
}
.rh-sheet__body {
  padding: var(--rh-space-3) var(--rh-space-4);
  overflow-y: auto;
}
.rh-sheet__footer {
  padding: var(--rh-space-2) var(--rh-space-4) 0;
}
.rh-sheet-enter-active,
.rh-sheet-leave-active {
  transition: opacity 0.2s ease;
}
.rh-sheet-enter-active .rh-sheet,
.rh-sheet-leave-active .rh-sheet {
  transition: transform 0.24s cubic-bezier(0.22, 0.61, 0.36, 1);
}
.rh-sheet-enter-from,
.rh-sheet-leave-to {
  opacity: 0;
}
.rh-sheet-enter-from .rh-sheet,
.rh-sheet-leave-to .rh-sheet {
  transform: translateY(100%);
}
@media (min-width: 600px) {
  .rh-sheet-root {
    justify-content: center;
    align-items: center;
  }
  .rh-sheet {
    width: 466px;
    border-radius: 16px;
    padding: 6px 8px;
  }
  .rh-sheet__handle {
    display: none;
  }
}
</style>
