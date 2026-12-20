<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { RhButton, toast } from '@rh/ui-mobile';
import { get, humanize } from '@rh/api';
import type { CityView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';

/**
 * 运营城市（02-011）。
 *
 * 数据来源优先 D 的 `/api/cities`（已开通城市）；失败时退化为 map-service 的行政区列表，
 * 但**是否开城仍由服务端在保存时校验**——前端列表只是"可选范围"，不是"可运营权限"。
 */
const workbench = useWorkbench();
const router = useRouter();
const cities = ref<CityView[]>([]);
const selected = ref<string[]>([]);
const loading = ref(true);
const degraded = ref(false);

const reasons: Record<string,string> = {
  VEHICLE_CITY_UNSUPPORTED: '不在车辆允许的运营范围内',
  CAR_TYPE_UNSUPPORTED: '暂未开通当前车型',
  CITY_NOT_OPEN: '暂未开通',
};
const selectedCount = computed(() => selected.value.length);

watch(() => workbench.workStatus, (value, previous) => {
  if (!previous && value) selected.value = [...value.operatingCityCodes];
});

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

  if (!workbench.cityIssues.length) void router.push('/workbench');
}
</script>

<template>
  <div class="cities">
    <header class="cities__head">
      <h2 class="title">运营城市</h2>
      <p class="muted">选择接单范围。可保存的城市需同时满足平台和车辆的运营条件。</p>
    </header>

    <p v-if="loading" class="muted">加载中…</p>

    <ul v-else class="city-list">
      <li
        v-for="city in cities"
        :key="city.cityCode"
        class="city-list__item"
        :class="{ 'city-list__item--active': selected.includes(city.cityCode) }"
      >
        <button :disabled="(!city.opened || (!!workbench.eligibility?.cityCode && workbench.eligibility.cityCode !== city.cityCode)) && !selected.includes(city.cityCode)" :aria-pressed="selected.includes(city.cityCode)" @click="toggle(city.cityCode)">
          <div>
            <p class="city-list__name">{{ city.name }}</p>
            <p class="muted">
              {{ city.cityCode }}
              <span v-if="!city.opened"> · 未开通</span>
              <span v-else-if="workbench.eligibility?.cityCode && workbench.eligibility.cityCode !== city.cityCode"> · 车辆不可运营</span>
            </p>
          </div>
          <i class="city-list__check" />
        </button>
      </li>
    </ul>

    <p v-for="issue in workbench.cityIssues" :key="issue.cityCode" role="status" class="cities__note">
      {{ cities.find(c => c.cityCode === issue.cityCode)?.name || issue.cityCode }}未保存，{{ reasons[issue.reason] || '请核对开通状态' }}。
    </p>
    <footer class="cities__footer">
      <p class="muted">已选 {{ selectedCount }} 个城市</p>
      <RhButton :disabled="!workbench.workStatus || loading" :loading="workbench.actionPending" @click="save">保存</RhButton>
    </footer>

    <p v-if="degraded" class="muted cities__note">
      暂时显示行政区列表，能否运营以保存结果为准。
    </p>
  </div>
</template>

<style scoped>
.cities {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 24px;
  max-width: 850px;
  margin: auto;
  overflow: auto;
}
.cities__head h2 {
  margin: 0 0 4px;
}
.city-list {
  list-style: none;
  margin: var(--rh-space-3) 0 0;
  padding: 0;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 218px), 1fr));
  gap: 12px;
}
.city-list__item button {
  width: 100%;
  height: 100%;
  font-size: 15px;
  text-align: left;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--rh-space-3);
  background: #fff;
  border-radius: var(--rh-radius-m);
  border: 1px solid var(--rh-line);
}
.city-list__item--active button {
  border-color: var(--rh-primary);
  background: var(--rh-primary-weak);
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
  border-radius: 5px;
  border: 1.5px solid var(--rh-line);
}
.city-list__item--active .city-list__check {
  border-color: var(--rh-primary);
  background: var(--rh-primary);
  box-shadow: inset 0 0 0 3px #fff;
}
.cities__footer {
  position: sticky;
  bottom: -24px;
  padding: 18px 0 22px;
  margin-top: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  background: white;
}
.cities__footer button { width: min(48%, 210px); }
.cities__head .muted { line-height: 1.6; }
.cities__note { color: var(--rh-warning); }
</style>
