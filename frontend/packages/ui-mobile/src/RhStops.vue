<template>
  <div class="stops">
    <div class="stop"><slot name="origin" /></div>
    <div class="stop"><slot name="destination" /></div>
    <div v-if="$slots.action" class="action"><slot name="action" /></div>
  </div>
</template>

<style scoped>
.stops {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  column-gap: 8px;
  background: var(--rh-bg-page);
  border-radius: var(--rh-radius-m);
  padding: 2px 14px 2px 36px;
  font-size: 14px;
}
.stop {
  position: relative;
  display: flex;
  align-items: center;
  min-height: 44px;
  overflow-wrap: anywhere;
  line-height: 1.5;
}
.stop::before {
  content: '';
  box-sizing: border-box;
  position: absolute;
  left: -21px;
  width: 10px;
  height: 10px;
  background: white;
  border: 3px solid var(--rh-success);
  border-radius: 50%;
}
.stop:first-child::after {
  content: '';
  position: absolute;
  top: calc(50% + 8px);
  left: -16.5px;
  height: calc(100% - 16px);
  border-left: 1px dashed var(--rh-text-4);
}
.stop + .stop {
  grid-column: 1;
  border-top: 1px solid var(--rh-line);
}
.stop + .stop::before {
  border-color: var(--rh-primary);
  border-radius: 2px;
}
.action {
  grid-row: 1 / 3;
  grid-column: 2;
}
</style>
