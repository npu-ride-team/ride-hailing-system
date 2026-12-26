<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { RhButton } from '@rh/ui-mobile';
import { get, humanize, serviceTypeLabels, type CityView } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { availabilityLabel, availableTypes, optionalTypes } from './availability';

const workbench = useWorkbench();
const router = useRouter();
const cities = ref<CityView[]>([]);
const selected = ref<string[]>([]);
const loading = ref(true);
const loadError = ref('');
const savingType = ref('');
const driver = computed(() => workbench.eligibility);
const offline = computed(() => workbench.workStatus?.workStatus === 'OFFLINE');
const extras = computed(() => driver.value?.additionalServiceTypes || []);
const vehicleCity = computed(() => cities.value.find((city) => city.cityCode === driver.value?.cityCode));
const choices = computed(() =>
  optionalTypes(driver.value?.vehicleType).map((type) => ({
    type,
    checked: extras.value.includes(type),
    offered: !!vehicleCity.value?.opened && !!vehicleCity.value.carTypes?.includes(type),
  })),
);
const rows = computed(() =>
  cities.value.map((city) => ({
    ...city,
    available: !!availableTypes(city, driver.value).length,
    reason: availabilityLabel(city, driver.value),
  })),
);
const validSelection = computed(() =>
  selected.value.filter((code) => rows.value.some((row) => row.available && row.cityCode === code)),
);
const busy = computed(() => workbench.actionPending || !!savingType.value);
const reasons: Record<string, string> = {
  VEHICLE_CITY_UNSUPPORTED: '不在车辆允许的运营范围内',
  CAR_TYPE_UNSUPPORTED: '暂未开通当前车型',
  CITY_NOT_OPEN: '暂未开通',
};

watch(
  () => workbench.workStatus,
  (value, previous) => {
    if (!previous && value) selected.value = [...value.operatingCityCodes];
  },
);

async function loadCities() {
  loading.value = true;
  loadError.value = '';
  try {
    // 行政区列表没有平台开通的车型信息，无法核对时阻止选择。
    cities.value = await get<CityView[]>('/api/cities');
  } catch (error) {
    loadError.value = humanize(error);
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  selected.value = [...(workbench.workStatus?.operatingCityCodes ?? [])];
  void loadCities();
});

async function changeType(type: string, event: Event) {
  const input = event.target as HTMLInputElement;
  const next = new Set(extras.value);
  if (input.checked) next.add(type);
  else next.delete(type);
  savingType.value = type;
  try {
    if (!(await workbench.setAdditionalServices([...next]))) await loadCities();
  } finally {
    input.checked = extras.value.includes(type);
    savingType.value = '';
  }
}

function toggle(cityCode: string) {
  const index = selected.value.indexOf(cityCode);
  if (index >= 0) selected.value.splice(index, 1);
  else selected.value.push(cityCode);
}

async function save() {
  if (!validSelection.value.length || busy.value) return;
  const success = await workbench.setCities(validSelection.value);
  if (!success) {
    await loadCities();
    return;
  }
  selected.value = [...(workbench.workStatus?.operatingCityCodes ?? [])];
  if (!workbench.cityIssues.length) void router.push('/workbench');
}
</script>

<template>
  <div class="cities">
    <header class="cities__head">
      <h2 class="title">运营城市</h2>
      <p v-if="driver?.eligible" class="muted">
        {{ driver.plateNo }}　{{ serviceTypeLabels[driver.vehicleType || ''] }}
        <span v-if="vehicleCity">　登记城市{{ vehicleCity.name }}</span>
      </p>
      <p v-else-if="driver" class="cities__note">请先完成司机资质审核并绑定可运营的车辆。</p>
    </header>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="loadError" role="alert" class="cities__note">
      城市信息加载失败，{{ loadError }}
      <button class="retry" @click="loadCities">重试</button>
    </p>
    <template v-else>
      <fieldset v-if="driver?.eligible && choices.length" class="preferences">
        <legend>自愿兼接</legend>
        <p class="muted">按乘客选择的车型计费。勾选或取消后自动保存，不改变车辆档案。</p>
        <div class="choices">
          <label v-for="item in choices" :key="item.type" :class="{ active: item.checked }">
            <input
              type="checkbox"
              :id="'also-' + item.type"
              :checked="item.checked"
              :disabled="busy || !offline || (!item.checked && !item.offered)"
              @change="changeType(item.type, $event)"
            />
            {{ serviceTypeLabels[item.type] }}
            <small v-if="savingType === item.type">保存中…</small>
            <small v-else-if="!item.offered">未开通</small>
          </label>
        </div>
        <p v-if="!offline" class="cities__note">收车后可调整兼接设置。</p>
      </fieldset>
      <ul class="city-list">
        <li
          v-for="city in rows"
          :key="city.cityCode"
          class="city-list__item"
          :class="{ 'city-list__item--active': validSelection.includes(city.cityCode) }"
        >
          <button
            :disabled="busy || !city.available || workbench.workStatus?.workStatus === 'BUSY'"
            :aria-pressed="validSelection.includes(city.cityCode)"
            @click="toggle(city.cityCode)"
          >
            <div>
              <p class="city-list__name">{{ city.name }}</p>
              <p class="muted">{{ city.cityCode }}　{{ city.reason }}</p>
            </div>
            <i class="city-list__check" />
          </button>
        </li>
      </ul>
      <p v-if="!rows.length" class="muted">暂无可选运营城市</p>
    </template>

    <p v-for="issue in workbench.cityIssues" :key="issue.cityCode" role="status" class="cities__note">
      {{ cities.find((c) => c.cityCode === issue.cityCode)?.name || issue.cityCode }}未保存，{{
        reasons[issue.reason] || '请核对开通状态'
      }}。
    </p>
    <footer class="cities__footer">
      <p class="muted">已选 {{ validSelection.length }} 个城市</p>
      <RhButton
        :disabled="
          !workbench.workStatus ||
          workbench.workStatus.workStatus === 'BUSY' ||
          loading ||
          !!loadError ||
          busy ||
          !validSelection.length
        "
        :loading="workbench.actionPending && !savingType"
        @click="save"
        >保存</RhButton
      >
    </footer>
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
.preferences {
  min-width: 0;
  margin: 24px 0 6px;
  padding: 14px 16px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
}
.preferences legend {
  font-weight: 600;
  padding: 0 5px;
}
.preferences p {
  margin: 0;
  line-height: 1.6;
}
.choices {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 12px;
}
.choices label {
  display: inline-flex;
  gap: 8px;
  align-items: center;
  padding: 11px 15px;
  border-radius: var(--rh-radius-m);
  border: 1px solid var(--rh-line);
  cursor: pointer;
}
.choices .active {
  border-color: var(--rh-primary);
  background: var(--rh-primary-weak);
}
.choices input {
  width: 18px;
  height: 18px;
  accent-color: var(--rh-primary);
}
.choices small {
  color: var(--rh-text-2);
}
.choices label:has(input:disabled),
.city-list__item button:disabled {
  background: var(--rh-surface-2, #f6f6f5);
  cursor: not-allowed;
  opacity: 1;
}
.retry {
  color: var(--rh-primary);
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
  flex: none;
  margin-left: 12px;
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
.cities__footer button {
  width: min(48%, 210px);
}
.cities__head .muted {
  line-height: 1.6;
}
.cities__note {
  color: var(--rh-warning);
}
</style>
