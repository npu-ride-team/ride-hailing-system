<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { MapCanvas, locate } from '@rh/map';
import { RhButton, RhSheet, toast } from '@rh/ui-mobile';
import { formatDistance, formatDuration } from '@rh/tokens';
import { get, humanize } from '@rh/api';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';

/**
 * 乘客端首页（C 的地图能力：定位 → 地址搜索 → 路线规划）。
 *
 * 下单、支付按钮不在这里实现：01-003/01-004 的订单容器由 A 负责，
 * 01-005 的支付组件由 D 负责，本页只提供 routeId 与展示信息（C 与 A/D 的边界）。
 */
interface PlaceItem {
  name: string;
  address: string;
  lng: string;
  lat: string;
  adcode?: string;
}

const center = ref<[number, number]>([108.940174, 34.341568]);
const current = ref<{ lng: number; lat: number }>({ lng: 108.940174, lat: 34.341568 });
const destination = ref<PlaceItem | null>(null);
const keyword = ref('');
const results = ref<PlaceItem[]>([]);
const searching = ref(false);
const sheetVisible = ref(false);
const routeInfo = ref<{ routeId: string; distanceMeters: number; durationSeconds: number; polyline: [number, number][] } | null>(null);
const locating = ref(false);

const markers = computed(() => {
  const list = [{ id: 'self', lng: current.value.lng, lat: current.value.lat, label: '我', kind: 'driver' }];
  if (destination.value) {
    list.push({
      id: 'dest',
      lng: Number(destination.value.lng),
      lat: Number(destination.value.lat),
      label: destination.value.name,
      kind: 'dest',
    });
  }
  return list;
});

onMounted(async () => {
  const located = await locate();
  if (located.ok) {
    current.value = { lng: located.lng, lat: located.lat };
    center.value = [located.lng, located.lat];
  }
});

async function relocate() {
  locating.value = true;
  try {
    const located = await locate();
    if (located.ok) {
      current.value = { lng: located.lng, lat: located.lat };
      center.value = [located.lng, located.lat];
      toast('已定位到当前位置', 'success');
    } else {
      const map: Record<string, string> = {
        insecure: '请用 localhost 打开页面；IP/HTTP 访问时浏览器禁用定位',
        denied: '定位权限被拒绝，请在地址栏左侧允许定位后重试',
        timeout: '定位超时，请确认系统"位置服务"已开启',
        unsupported: '当前浏览器不支持定位',
      };
      toast(map[located.reason] ?? '定位失败，可手动搜索地址', 'error', 4500);
    }
  } finally {
    locating.value = false;
  }
}

async function search() {
  if (!keyword.value.trim()) return;
  searching.value = true;
  try {
    results.value = await get<PlaceItem[]>('/api/address/search', {
      keyword: keyword.value.trim(),
      lng: current.value.lng,
      lat: current.value.lat,
      limit: 20,
    });
    if (!results.value.length) {
      toast('没有找到相关地点，换个关键词试试', 'info');
    }
  } catch (error) {
    toast(humanize(error), 'error');
  } finally {
    searching.value = false;
  }
}

async function pick(place: PlaceItem) {
  destination.value = place;
  sheetVisible.value = false;
  try {
    routeInfo.value = await get('/api/route', {
      originLng: current.value.lng,
      originLat: current.value.lat,
      destLng: Number(place.lng),
      destLat: Number(place.lat),
    });
  } catch (error) {
    routeInfo.value = null;
    toast(humanize(error), 'error');
  }
}

function clearDestination() {
  destination.value = null;
  routeInfo.value = null;
}
</script>

<template>
  <div class="home">
    <MapCanvas
      class="map"
      :center="center"
      :markers="markers"
      :polyline="routeInfo?.polyline ?? []"
      :zoom="14"
    />

    <header class="topbar">
      <button class="city">西安市</button>
      <button class="locate" :disabled="locating" @click="relocate">
        {{ locating ? '定位中' : '定位' }}
      </button>
    </header>

    <section class="search-card">
      <FinanceEntry class="search-card__row" terminal="passenger" :route-id="routeInfo?.routeId">车费报价与支付</FinanceEntry>
      <div class="search-card__row">
        <i class="dot dot--start" />
        <p class="search-card__text">我的位置</p>
      </div>
      <button class="search-card__row search-card__row--dest" @click="sheetVisible = true">
        <i class="dot dot--end" />
        <p class="search-card__text">{{ destination ? destination.name : '你要去哪儿？' }}</p>
      </button>
    </section>

    <section v-if="routeInfo" class="route-card">
      <div class="row">
        <div>
          <p class="muted">预估行程</p>
          <p class="route-card__title">{{ formatDistance(routeInfo.distanceMeters) }} · {{ formatDuration(routeInfo.durationSeconds) }}</p>
          <p class="muted">routeId: {{ routeInfo.routeId }}</p>
        </div>
        <button class="muted" @click="clearDestination">清除</button>
      </div>
      <p class="route-card__note">报价与下单由 D / A 接入（本页只提供路线）</p>
    </section>

    <RhSheet v-model="sheetVisible" title="选择目的地">
      <div class="search-input">
        <input
          v-model="keyword"
          type="search"
          placeholder="搜索地址、地标、小区"
          enterkeyhint="search"
          @keyup.enter="search"
        />
        <RhButton size="small" :block="false" :loading="searching" @click="search">搜索</RhButton>
      </div>

      <ul class="results">
        <li v-for="place in results" :key="`${place.name}-${place.lng}-${place.lat}`" class="results__item" @click="pick(place)">
          <p class="results__name">{{ place.name }}</p>
          <p class="muted">{{ place.address }}</p>
        </li>
        <li v-if="!results.length" class="muted results__empty">
          输入关键词后点击搜索；结果来自 map-service 代理的高德接口。
        </li>
      </ul>
    </RhSheet>
  </div>
</template>

<style scoped>
.home {
  position: relative;
  height: 100%;
  overflow: hidden;
}
.map {
  position: absolute;
  inset: 0;
}
.topbar {
  position: absolute;
  top: var(--rh-space-3);
  left: var(--rh-space-3);
  right: var(--rh-space-3);
  display: flex;
  justify-content: space-between;
  z-index: 20;
}
.city,
.locate {
  height: 34px;
  padding: 0 14px;
  border-radius: var(--rh-radius-pill);
  background: rgba(255, 255, 255, 0.96);
  box-shadow: var(--rh-shadow-card);
  font-size: var(--rh-font-caption);
  font-weight: 600;
}
.search-card {
  position: absolute;
  left: var(--rh-space-3);
  right: var(--rh-space-3);
  top: 62px;
  background: #fff;
  border-radius: var(--rh-radius-m);
  box-shadow: var(--rh-shadow-card);
  padding: var(--rh-space-2) var(--rh-space-3);
  z-index: 20;
}
.search-card__row {
  display: flex;
  align-items: center;
  gap: var(--rh-space-2);
  width: 100%;
  padding: 10px 0;
  text-align: left;
}
.search-card__row + .search-card__row {
  border-top: 1px solid var(--rh-line);
}
.search-card__text {
  margin: 0;
  font-size: var(--rh-font-body);
  color: var(--rh-text-1);
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
}
.dot--start {
  background: var(--rh-success);
}
.dot--end {
  background: var(--rh-orange, #ff7a00);
}
.route-card {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  border-radius: var(--rh-sheet-radius) var(--rh-sheet-radius) 0 0;
  box-shadow: var(--rh-shadow-sheet);
  padding: var(--rh-space-4);
  z-index: 20;
}
.route-card__title {
  margin: 2px 0;
  font-size: var(--rh-font-title);
  font-weight: 700;
}
.route-card__note {
  margin: var(--rh-space-2) 0 0;
  font-size: var(--rh-font-tiny);
  color: var(--rh-text-3);
}
.search-input {
  display: flex;
  gap: var(--rh-space-2);
}
.search-input input {
  flex: 1;
  height: 40px;
  border-radius: var(--rh-radius-s);
  border: 1px solid var(--rh-line);
  padding: 0 var(--rh-space-3);
  outline: none;
}
.search-input input:focus {
  border-color: var(--rh-primary);
}
.results {
  list-style: none;
  margin: var(--rh-space-3) 0 0;
  padding: 0;
  max-height: 50vh;
  overflow-y: auto;
}
.results__item {
  padding: var(--rh-space-2) 0;
  border-bottom: 1px solid var(--rh-line);
}
.results__name {
  margin: 0;
  font-weight: 600;
}
.results__item p:last-child {
  margin: 2px 0 0;
}
.results__empty {
  padding: var(--rh-space-3) 0;
}
</style>
