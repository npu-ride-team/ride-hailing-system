<script setup lang="ts">
import { computed } from 'vue';
import { vehicleNames, type FareOption } from '../useBooking';

const props = defineProps<{ fares: Record<string, FareOption>; disabled: boolean }>();
const selected = defineModel<string>({ required: true });
defineEmits<{ retry: [] }>();
const current = computed(() => props.fares[selected.value]);
const hasIssues = computed(() => Object.values(props.fares).some(fare => fare.issue));
</script>

<template>
  <section id="fare-comparison" aria-label="同路线车型比价">
    <div class="headline">
      <b>选择车型</b>
      <span v-if="current?.quote">有效至 {{ new Date(current.quote.expires_at).toLocaleTimeString('zh-CN', { hour12: false }) }}</span>
    </div>
    <div class="choices" role="radiogroup" aria-label="车型与预估车费">
      <label v-for="(option, type) in fares" :key="type"
        :class="{ chosen: selected === type && option.quote, unavailable: !option.quote }">
        <input v-model="selected" type="radio" name="fare-type" :value="type" :data-car-type="type"
          :disabled="disabled || !option.quote" />
        <span>{{ vehicleNames[type] }}</span>
        <strong v-if="option.quote">¥{{ option.quote.amount.toFixed(2) }}</strong>
        <span v-else class="missing">暂无报价</span>
      </label>
    </div>
    <p v-if="current?.issue" role="alert">{{ vehicleNames[selected] }} · {{ current.issue }}</p>
    <p v-else-if="hasIssues" role="status">
      部分车型暂无报价 <button type="button" :disabled="disabled" @click="$emit('retry')">重新预估</button>
    </p>
  </section>
</template>

<style scoped>
.headline, .choices { display: flex; align-items: center; gap: 8px; }
.headline { justify-content: space-between; margin-bottom: 9px; font-size: 14px; }
.headline span, p, .missing { color: var(--rh-text-2); font-size: 12px; }
label {
  position: relative;
  flex: 1;
  min-width: 0;
  padding: 9px 3px;
  display: grid;
  justify-items: center;
  align-content: center;
  align-self: stretch;
  gap: 5px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-s);
  font-size: 13px;
  line-height: 1.3;
}
strong { font: 600 17px/1.2 var(--rh-number); overflow-wrap: anywhere; min-width: 0; }
input {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  opacity: 0;
  cursor: pointer;
  margin: 0;
}
input:disabled { cursor: not-allowed; }
label:focus-within { outline: 2px solid var(--rh-primary-press); outline-offset: 2px; }
label.chosen {
  border-color: var(--rh-primary);
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
  font-weight: 600;
}
.chosen::after {
  content: '';
  position: absolute;
  right: 7px;
  top: 7px;
  width: 4px;
  height: 8px;
  border: solid currentColor;
  border-width: 0 2px 2px 0;
  transform: rotate(45deg);
  pointer-events: none;
}
.unavailable { background: var(--rh-bg-page); color: var(--rh-text-2); }
p { margin: 8px 0 0; }
p[role="alert"] { color: var(--rh-danger); }
button { color: var(--rh-primary-press); font-weight: 600; }
</style>
