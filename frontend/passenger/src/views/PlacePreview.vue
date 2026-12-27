<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { MapCanvas, amapConfigured } from '@rh/map';
import { RhButton, RhIcon } from '@rh/ui-mobile';
import type { PlaceItem } from '../useBooking';

// Preview large landmarks in the sheet before choosing an entrance.
const props = defineProps<{
  place: PlaceItem | null;
  entrances: PlaceItem[];
  loading: boolean;
  hint: string;
}>();
defineEmits<{ select: [PlaceItem]; back: [] }>();

const mapFailed = ref(!amapConfigured());
const center = computed<[number, number]>(() => {
  const place = props.place;
  return place ? [Number(place.lng), Number(place.lat)] : [108.940174, 34.341568];
});
const markers = computed(() => {
  const list = [];
  const place = props.place;
  if (!place) return list;
  list.push({
    id: 'landmark',
    lng: Number(place.lng),
    lat: Number(place.lat),
    label: place.name,
    kind: 'pickup',
  });
  props.entrances.forEach((entrance, i) => {
    list.push({
      id: 'entrance-' + i,
      lng: Number(entrance.lng),
      lat: Number(entrance.lat),
      label: entrance.name,
      kind: 'dest',
    });
  });
  return list;
});

watch(
  () => props.place,
  () => {
    mapFailed.value = !amapConfigured();
  },
);
</script>

<template>
  <section id="place-preview" class="place-preview" aria-label="地标出入口预览">
    <header class="preview-head">
      <button id="place-preview-back" type="button" class="preview-back" @click="$emit('back')">
        <RhIcon name="arrow" :size="15" /> 返回搜索结果
      </button>
      <strong>地标出入口预览</strong>
    </header>
    <div v-if="place" class="preview-body">
      <div class="preview-place">
        <b>{{ place.name }}</b>
        <small v-if="place.address">{{ place.address }}</small>
      </div>
      <div id="place-preview-map" class="preview-map-wrap">
        <MapCanvas
          v-if="!mapFailed"
          class="preview-map"
          :center="center"
          :markers="markers"
          :zoom="16"
          @error="mapFailed = true"
        />
        <div v-else id="place-preview-fallback" class="preview-fallback" role="status">
          <RhIcon name="map" :size="30" />
          <strong>底图暂不可用</strong>
          <span>仍可在下方直接选择原地址或实际出入口。</span>
        </div>
      </div>
      <p class="preview-note">先核对地标位置。需要到具体门口时，请从实际出入口中选择；也可以直接使用原地址。</p>
      <RhButton id="place-preview-original" type="primary" size="normal" @click="$emit('select', place)"
        >选择原地址</RhButton
      >
      <div class="preview-entrances" aria-live="polite">
        <strong>实际出入口</strong>
        <p v-if="loading" class="preview-status" role="status">正在查找实际出入口…</p>
        <ul v-else-if="entrances.length" class="entrance-list">
          <li v-for="(entrance, i) in entrances" :key="entrance.name + entrance.lng + entrance.lat">
            <button
              type="button"
              class="entrance-option"
              :id="'place-entrance-' + i"
              @click="$emit('select', entrance)"
            >
              <RhIcon name="pin" :size="17" />
              <span class="entrance-text">
                <b>{{ entrance.name }}</b>
                <small v-if="entrance.address">{{ entrance.address }}</small>
              </span>
              <span class="entrance-choose">选择</span>
            </button>
          </li>
        </ul>
        <p v-if="!loading && hint" id="place-preview-hint" class="preview-status" role="status">{{ hint }}</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.place-preview {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
  color: var(--rh-text-1);
}
.preview-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
}
.preview-head strong {
  font-size: 14px;
  font-weight: 650;
  color: var(--rh-text-2);
}
.preview-back {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 40px;
  padding: 0 4px;
  color: var(--rh-primary-press);
  font-size: 14px;
  font-weight: 650;
  cursor: pointer;
}
.preview-back svg {
  transform: rotate(180deg);
}
.preview-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  min-width: 0;
}
.preview-place {
  display: grid;
  gap: 3px;
  min-width: 0;
}
.preview-place b {
  font-size: 17px;
  font-weight: 650;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.preview-place small {
  color: var(--rh-text-2);
  font-size: 13px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.preview-map-wrap {
  position: relative;
  width: 100%;
  height: 200px;
  min-height: 160px;
  overflow: hidden;
  border: 1px solid var(--rh-line);
  border-radius: 14px;
  background: #dae5e1;
}
.preview-map {
  display: block;
  width: 100%;
  height: 100%;
}
.preview-fallback {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 100%;
  padding: 14px;
  background: #eff4f1;
  color: var(--rh-text-2);
  font-size: 13px;
  text-align: center;
}
.preview-fallback strong {
  color: var(--rh-text-1);
  font-size: 15px;
  font-weight: 650;
}
.preview-note {
  margin: 0;
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.preview-entrances {
  display: grid;
  gap: 8px;
  min-width: 0;
  padding-top: 4px;
}
.preview-entrances > strong {
  font-size: 14px;
  font-weight: 650;
}
.preview-status {
  margin: 0;
  color: var(--rh-text-2);
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.entrance-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
  max-height: 34vh;
  overflow-y: auto;
  min-width: 0;
}
.entrance-option {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 52px;
  padding: 9px 12px;
  background: #faf9f6;
  border: 1px solid var(--rh-line);
  border-radius: 12px;
  color: var(--rh-text-1);
  text-align: left;
  cursor: pointer;
  box-sizing: border-box;
}
.entrance-option:hover,
.entrance-option:active {
  border-color: var(--rh-primary);
  background: #fff5ef;
}
.entrance-text {
  display: grid;
  gap: 2px;
  flex: 1;
  min-width: 0;
}
.entrance-text b {
  font-size: 14px;
  font-weight: 650;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.entrance-text small {
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.entrance-choose {
  flex: none;
  color: var(--rh-primary-press);
  font-size: 13px;
  font-weight: 650;
  white-space: nowrap;
}
@media (max-width: 600px) {
  .preview-map-wrap {
    height: 168px;
  }
  .entrance-list {
    max-height: none;
    overflow-y: visible;
  }
  #place-preview-original {
    min-height: 46px;
  }
}
@media (min-width: 601px) {
  .entrance-list {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
