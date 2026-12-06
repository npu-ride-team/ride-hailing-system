<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RhButton, toast } from '@rh/ui-mobile';
import { get, humanize } from '@rh/api';
import type { CityView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';

/**
 * 运营城市（02-011）。
 *
 * 数据来源优先 D 的 `/api/cities`（已开通城市）；失败时退化为 map-service 的行政区列表，
 * 但**是否开城仍由服务端在保存时校验**——前端列表只是"可选范围"，不是"可运营权限"。
 */
const workbench = useWorkbench();
const position = usePosition();
const cities = ref<CityView[]>([]);
const selected = ref<string[]>([]);
const loading = ref(true);
const degraded = ref(false);

const selectedCount = computed(() => selected.value.length);

onMounted(async () => {
  selected.value = [...(workbench.workStatus?.operatingCityCodes ?? [])];
  try {
    cities.value = await get<CityView[]>('/api/cities');
  } catch {
    degraded.value = true;
    try {
      const districts = await get<{ adcode: string; name: string }[]>('/api/map/districts', { level: 'city' });
      cities.value = districts.slice(0, 24).map((item) => ({
        cityCode: item.adcode,
        name: item.name,
        opened: true,
      }));
      toast('开城列表不可用，已降级为行政区列表（保存时仍会校验）', 'info');
    } catch (error) {
      toast(humanize(error), 'error');
    }
  } finally {
    loading.value = false;
  }
});

function toggle(cityCode: string) {
  const index = selected.value.indexOf(cityCode);
  if (index >= 0) selected.value.splice(index, 1);
  else selected.value.push(cityCode);
}

async function save() {
  if (!selected.value.length) {
    toast('请至少选择一个运营城市', 'error');
    return;
  }
  const success = await workbench.setCities(selected.value);
  if (!success) return;

  selected.value = [...(workbench.workStatus?.operatingCityCodes ?? [])];

  // 定位失败（桌面浏览器很常见）时，把地图与上报位置落到所选城市，
  // 否则用户会看到"我在西安，地图在北京"，后续造的订单也对不上位置。
  if (position.mode === 'sim') {
    const city = cities.value.find((item) => selected.value.includes(item.cityCode));
    if (city?.centerLng && city?.centerLat) {
      position.set({ lng: city.centerLng, lat: city.centerLat });
      toast(`未取到真实定位，已把位置设为${city.name}中心`, 'info', 4000);
    }
  }
}
</script>

<template>
  <div class="cities">
    <header class="cities__head">
      <h2 class="title">运营城市</h2>
      <p class="muted">只能接收所选城市内的订单；保存时会与平台开城、车辆可运营城市取交集。</p>
    </header>

    <p v-if="loading" class="muted">加载中…</p>

    <ul v-else class="city-list">
      <li
        v-for="city in cities"
        :key="city.cityCode"
        class="city-list__item"
        :class="{ 'city-list__item--active': selected.includes(city.cityCode) }"
        @click="toggle(city.cityCode)"
      >
        <div>
          <p class="city-list__name">{{ city.name }}</p>
          <p class="muted">
            {{ city.cityCode }}
            <span v-if="!city.opened"> · 未开通（保存会被拒绝）</span>
          </p>
        </div>
        <i class="city-list__check" />
      </li>
    </ul>

    <footer class="cities__footer">
      <p class="muted">已选 {{ selectedCount }} 个城市</p>
      <RhButton :loading="workbench.actionPending" @click="save">保存</RhButton>
    </footer>

    <p v-if="degraded" class="muted cities__note">
      当前为降级列表：开城数据来自行政区，不代表平台已开通。
    </p>
  </div>
</template>

<style scoped>
.cities {
  height: 100%;
  overflow-y: auto;
  padding: var(--rh-space-4) var(--rh-space-4) 120px;
  background: var(--rh-bg-page);
}
.cities__head h2 {
  margin: 0 0 4px;
}
.city-list {
  list-style: none;
  margin: var(--rh-space-3) 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
}
.city-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--rh-space-3);
  background: #fff;
  border-radius: var(--rh-radius-m);
  border: 1.5px solid transparent;
}
.city-list__item--active {
  border-color: var(--rh-primary);
  background: #fffaf5;
}
.city-list__name {
  margin: 0;
  font-weight: 600;
}
.city-list__item p:last-child {
  margin: 2px 0 0;
}
.city-list__check {
  width: 18px;
  height: 18px;
  border-radius: 50%;
  border: 1.5px solid var(--rh-line);
}
.city-list__item--active .city-list__check {
  border-color: var(--rh-primary);
  background: var(--rh-primary);
  box-shadow: inset 0 0 0 3px #fff;
}
.cities__footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: calc(var(--rh-tabbar-h) + var(--rh-safe-bottom));
  background: #fff;
  padding: var(--rh-space-3) var(--rh-space-4);
  box-shadow: var(--rh-shadow-sheet);
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
}
.cities__note {
  margin-top: var(--rh-space-3);
}
</style>
