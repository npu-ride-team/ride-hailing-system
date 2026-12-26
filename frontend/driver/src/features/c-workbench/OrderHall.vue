<script setup lang="ts">
import { computed, ref } from 'vue';
import { http, humanize } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
type Offer = { id: number; city: string; version: number; km: number; distance_km: number; earnings: number };
type Area = { east: number; north: number; idle: number; waiting: number; busy: number };
const work = useWorkbench();
const rows = ref<Offer[]>([]),
  cells = ref<Area[]>([]),
  msg = ref(''),
  loading = ref(false);
const cities = computed(() => work.workStatus?.operatingCityCodes ?? []);
const city = ref(cities.value[0] ?? ''),
  sort = ref('km');
const sorted = computed(() =>
  [...rows.value].sort((a, b) =>
    sort.value === 'km' ? a.km - b.km : sort.value === 'income' ? b.earnings - a.earnings : b.id - a.id,
  ),
);
const extent = computed(
  () => Math.max(2, ...cells.value.map((c) => Math.max(Math.abs(c.east), Math.abs(c.north)))) + 1,
);
async function load() {
  if (loading.value) return;
  loading.value = true;
  msg.value = '';
  rows.value = [];
  cells.value = [];
  try {
    rows.value = (await http.get<Offer[]>('/api/travel/hall')).data;
    if (city.value)
      cells.value = (
        await http.get<{ cells: Area[] }>('/api/travel/area', { params: { city: city.value } })
      ).data.cells;
  } catch (e) {
    msg.value = humanize(e);
  } finally {
    loading.value = false;
  }
}
async function accept(o: Offer) {
  if (loading.value || !confirm('确认接取订单 #' + o.id + '？')) return;
  loading.value = true;
  try {
    await http.post('/api/travel/hall/' + o.id + '?version=' + o.version);
    await work.refresh();
  } catch (e) {
    msg.value = humanize(e);
    rows.value = await http
      .get<Offer[]>('/api/travel/hall')
      .then((r) => r.data)
      .catch(() => []);
  } finally {
    loading.value = false;
  }
}
</script>
<template>
  <details class="hall" @toggle="($event.target as HTMLDetailsElement).open && load()">
    <summary>订单大厅与运力热力图</summary>
    <select v-model="sort" aria-label="大厅排序"
      ><option value="km">离我最近</option
      ><option value="income">预计收入最高</option
      ><option value="time">最新发单</option></select
    >
    <button :disabled="loading" @click="load">刷新大厅</button>
    <p role="status">{{
      loading ? '更新中' : msg || (!rows.length ? '暂无可抢订单，自动派单继续运行' : '仅展示未被占用的订单')
    }}</p>
    <article v-for="o in sorted" :key="o.id">
      <button :disabled="loading" @click="accept(o)">接单</button>
      {{ o.city }}　接驾 {{ o.km }} 公里<br />行程 {{ o.distance_km }} 公里　预计收入 ¥{{ o.earnings }}
    </article>
    <select v-model="city" aria-label="供需城市" :disabled="loading" @change="load"
      ><option v-for="c in cities" :key="c">{{ c }}</option></select
    >
    <small>北向上，红色缺车，绿色运力充足</small>
    <svg v-if="cells.length" viewBox="0 0 300 160" role="img" aria-label="运营区域供需分布">
      <path d="M150 0V160M0 80H300" stroke="#b6c8c7" />
      <circle
        v-for="c in cells"
        :key="c.east + ',' + c.north"
        :cx="150 + (c.east * 72) / extent"
        :cy="80 - (c.north * 72) / extent"
        :r="Math.min(16, 5 + Math.abs(c.waiting - c.idle))"
        :fill="c.waiting > c.idle ? '#df582e' : '#168572'"
        opacity=".7"
      >
        <title>待接 {{ c.waiting }} 单，空闲 {{ c.idle }} 辆</title>
      </circle>
    </svg>
    <p
      v-for="c in [...cells].sort((a, b) => b.waiting - b.idle - a.waiting + a.idle).slice(0, 3)"
      :key="c.east + ',' + c.north"
      >市中心{{ c.east >= 0 ? '东' : '西' }}{{ Math.abs(c.east) }} km {{ c.north >= 0 ? '北' : '南'
      }}{{ Math.abs(c.north) }} km　待接 {{ c.waiting }} 单，空闲 {{ c.idle }} 辆</p
    >
  </details>
</template>
<style scoped>
.hall {
  background: #f6f5f2;
  border-radius: 14px;
  padding: 12px;
  line-height: 1.8;
  max-height: 44vh;
  overflow: auto;
}
summary {
  cursor: pointer;
  font-weight: 700;
}
button,
select {
  padding: 6px 10px;
  border-radius: 8px;
  margin: 4px 6px 4px 0;
  background: white;
}
article {
  border-bottom: 1px solid #ddd;
  padding: 8px 0;
}
article button {
  float: right;
  background: #b13e24;
  color: white;
}
svg {
  display: block;
  background: #e5eeec;
  width: 100%;
  max-height: 190px;
}
</style>
