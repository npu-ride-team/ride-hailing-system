<script setup lang="ts">
import { computed, onUnmounted, watch } from 'vue';
import { formatDistance, formatDuration } from '@rh/tokens';
import type { PlaceItem, RouteInfo } from '../useBooking';
import { isAmapRoute } from '../places';
import {
  normalizeRouteMode,
  routeComparisonKey,
  routeModeOptions,
  useRouteComparison,
  type QuoteLike,
  type RouteComparisonRow,
  type RouteMode,
} from '../routeComparison';

const props = defineProps<{
  mode: string;
  disabled: boolean;
  origin: PlaceItem;
  destination: PlaceItem | null;
  via: PlaceItem[];
  city: string;
  vehicle: string;
  route: RouteInfo | null;
  quote: QuoteLike | null;
}>();
const emit = defineEmits<{ select: [mode: string] }>();

const { comparing, rows, issue, compare, invalidate, expire } = useRouteComparison({ target: () => props });
const selectedMode = computed(() => normalizeRouteMode(props.mode));
const ready = computed(() => isAmapRoute(props.route as RouteInfo));
const rowMap = computed(() => {
  const map: Record<string, RouteComparisonRow> = {};
  for (const row of rows.value) map[row.mode] = row;
  return map;
});
const selection = computed(() => routeComparisonKey(props));

let expiryTimer: number | undefined;
function clearExpiryTimer() {
  if (expiryTimer !== undefined) {
    window.clearTimeout(expiryTimer);
    expiryTimer = undefined;
  }
}
// Clear reference prices at their expiry so stale amounts never remain visible.
function scheduleExpiryTimer() {
  clearExpiryTimer();
  const now = Date.now();
  let next = 0;
  for (const row of rows.value) {
    if (row.amount == null || !row.expiresAt) continue;
    const deadline = Date.parse(row.expiresAt);
    if (Number.isFinite(deadline) && deadline > now && (!next || deadline < next)) next = deadline;
  }
  if (!next) return;
  expiryTimer = window.setTimeout(
    () => {
      expiryTimer = undefined;
      expire();
      scheduleExpiryTimer();
    },
    Math.max(0, next - now) + 20,
  );
}

// Any mode, vehicle, city, route or stop change invalidates old rows and in-flight responses.
watch(selection, () => {
  invalidate();
  clearExpiryTimer();
});
watch(rows, () => scheduleExpiryTimer());
onUnmounted(() => {
  invalidate();
  clearExpiryTimer();
});

function choose(mode: RouteMode) {
  if (props.disabled || mode === selectedMode.value) return;
  emit('select', mode);
}
function startCompare() {
  void compare();
}
</script>

<template>
  <section id="route-preferences" class="route-preferences" aria-label="路线偏好" :aria-busy="comparing">
    <div class="preferences-head">
      <b>路线偏好</b>
    </div>
    <div class="modes" role="group" aria-label="路线偏好选项">
      <div
        v-for="option in routeModeOptions"
        :key="option.mode"
        class="mode-card"
        :class="{ chosen: selectedMode === option.mode }"
      >
        <button
          type="button"
          class="mode-button"
          :id="'route-mode-' + option.mode"
          :data-mode="option.mode"
          :aria-pressed="selectedMode === option.mode"
          :disabled="disabled"
          @click="choose(option.mode)"
          >{{ option.label }}</button
        >
        <div v-if="rowMap[option.mode]" class="mode-result" :data-result-mode="option.mode" aria-live="polite">
          <template v-if="rowMap[option.mode].durationSeconds != null">
            <strong class="duration">约 {{ formatDuration(rowMap[option.mode].durationSeconds) }}</strong>
            <small v-if="rowMap[option.mode].distanceMeters != null" class="distance">{{
              formatDistance(rowMap[option.mode].distanceMeters)
            }}</small>
            <span v-if="rowMap[option.mode].amount != null" class="reference"
              >参考价 ¥{{ Number(rowMap[option.mode].amount).toFixed(2) }}</span
            >
            <small v-else-if="rowMap[option.mode].priceIssue" class="missing" role="status">{{
              rowMap[option.mode].priceIssue
            }}</small>
          </template>
          <small v-else class="missing" role="status">{{ rowMap[option.mode].routeIssue || '路线暂不可用' }}</small>
        </div>
      </div>
    </div>
    <template v-if="ready">
      <button
        type="button"
        id="compare-routes"
        class="compare"
        :disabled="disabled || comparing"
        :aria-busy="comparing"
        @click="startCompare"
        >对比时间和预估价</button
      >
      <p v-if="comparing" class="comparing" role="status">正在对比各路线…</p>
    </template>
    <p v-if="issue" class="issue" role="alert">{{ issue }}</p>
    <p class="notice" role="note">时长和参考价仅供路线对比，实际以正式报价和订单为准。</p>
  </section>
</template>

<style scoped>
.route-preferences {
  display: grid;
  gap: 9px;
  min-width: 0;
  font-size: 13px;
  color: var(--rh-text-1);
}
.preferences-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.preferences-head b {
  font-size: 14px;
  font-weight: 650;
}
.modes {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-items: stretch;
  gap: 8px;
  min-width: 0;
}
.mode-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-start;
  gap: 4px;
  min-width: 0;
  min-height: 58px;
  padding: 10px 6px;
  background: #faf9f6;
  border: 1px solid var(--rh-line);
  border-radius: 12px;
  color: var(--rh-text-1);
  text-align: center;
}
.mode-card.chosen {
  background: #a73826;
  border-color: #a73826;
  color: white;
  box-shadow: 0 3px 10px #a7382633;
}
.mode-button {
  width: 100%;
  min-height: 30px;
  padding: 2px 0;
  color: inherit;
  font-size: 14px;
  font-weight: 650;
  line-height: 1.35;
  overflow-wrap: anywhere;
  cursor: pointer;
}
.mode-card:not(.chosen) .mode-button:hover:enabled {
  color: var(--rh-primary-press);
}
.mode-button:disabled {
  cursor: not-allowed;
  opacity: 0.62;
}
.mode-result {
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
  padding-top: 7px;
  border-top: 1px dashed var(--rh-line);
  min-width: 0;
}
.mode-card.chosen .mode-result {
  border-top-color: #ffffff55;
}
.duration {
  font-size: 15px;
  font-weight: 650;
  line-height: 1.35;
  color: inherit;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.distance {
  color: var(--rh-text-2);
  font-size: 11px;
  line-height: 1.3;
}
.mode-card.chosen .distance {
  color: #ffe3dc;
}
.reference {
  color: var(--rh-primary-press);
  font-size: 14px;
  font-weight: 700;
  line-height: 1.35;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.mode-card.chosen .reference {
  color: white;
}
.missing {
  color: var(--rh-text-2);
  font-size: 11px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.mode-card.chosen .missing {
  color: #ffe3dc;
}
.compare {
  width: 100%;
  min-height: 42px;
  padding: 0 14px;
  background: #a73826;
  color: white;
  border-radius: var(--rh-radius-m);
  font-size: 14px;
  font-weight: 650;
  line-height: 1.3;
  text-align: center;
  cursor: pointer;
}
.compare:hover:enabled {
  background: #8f2e1e;
}
.compare:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.comparing {
  margin: 0;
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.5;
}
.issue {
  margin: 0;
  color: var(--rh-danger);
  font-size: 13px;
  line-height: 1.5;
}
.notice {
  margin: 0;
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
@media (max-width: 760px) {
  .modes {
    gap: 6px;
  }
  .mode-card {
    padding: 9px 4px;
    border-radius: 11px;
  }
  .mode-button {
    font-size: 13px;
  }
  .duration {
    font-size: 14px;
  }
  .reference {
    font-size: 13px;
  }
}
@media (max-width: 350px) {
  .modes {
    gap: 4px;
  }
  .mode-card {
    padding: 8px 3px;
  }
  .mode-button {
    font-size: 12px;
  }
  .reference {
    font-size: 12px;
  }
}
@media (prefers-reduced-motion: no-preference) {
  .mode-card {
    transition:
      background-color 0.18s ease,
      border-color 0.18s ease,
      color 0.18s ease;
  }
}
</style>
