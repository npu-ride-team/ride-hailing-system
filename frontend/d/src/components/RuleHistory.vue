<script setup>
import { computed, ref } from 'vue';
import { money } from '../api.js';

const props = defineProps({ client: Object, cityCode: String, vehicleType: String });
const loading = ref(false);
const error = ref('');
const page = ref(0);
const result = ref(null);
const baseline = ref(null);
const target = ref(null);
const states = { SCHEDULED: '待生效', PUBLISHED: '已发布', WITHDRAWN: '已撤回' };
let request = 0;
async function load(number) {
  const id = ++request;
  loading.value = true;
  error.value = '';
  try {
    const params = new URLSearchParams({
      cityCode: props.cityCode,
      vehicleType: props.vehicleType,
      page: number,
    });
    const data = await props.client.price('/policies/versions?' + params);
    if (request !== id) return;
    result.value = data;
    page.value = number;
    target.value = null;
  } catch (e) {
    if (request === id) error.value = e.message || '版本查询失败';
  } finally {
    if (request === id) loading.value = false;
  }
}
function reload() {
  baseline.value = target.value = result.value = null;
  return load(0);
}
defineExpose({ reload, loading });

const rows = computed(() => {
  if (!target.value) return [];
  const a = baseline.value;
  const b = target.value;
  const fields = [
    ['起步价', 'baseFen'],
    ['含里程', 'includedMeters'],
    ['每公里', 'perKmFen'],
    ['每分钟', 'perMinuteFen'],
    ['夜间附加费', 'nightFen'],
    ['节假日附加费', 'holidayFen'],
  ];
  return fields
    .map(([name, key]) => {
      const format = key === 'includedMeters' ? (n) => n + ' 米' : money;
      const before = a.rate[key] ?? a.schedule?.[key] ?? 0;
      const after = b.rate[key] ?? b.schedule?.[key] ?? 0;
      const delta = after - before;
      return [name, format(before), format(after), delta ? (delta > 0 ? '+' : '') + format(delta) : '不变'];
    })
    .concat([
      ['夜间时段', night(a), night(b), night(a) === night(b) ? '不变' : '已调整'],
      ['节假日', dates(a), dates(b), dates(a) === dates(b) ? '不变' : '已调整'],
    ]);
});
function night({ schedule }) {
  return schedule?.nightFen ? schedule.nightStart + '时至' + schedule.nightEnd + '时' : '无';
}
function dates({ schedule }) {
  return schedule?.holidayDates.join('、') || '无';
}
</script>

<template>
  <p v-if="error" role="alert" class="error">{{ error }}</p>
  <p v-if="loading" role="status">正在查询版本…</p>
  <template v-if="result">
    <p v-if="!result.items.length">暂无该城市和车型的已发布版本</p>
    <p v-else-if="baseline" class="meta">以版本 {{ baseline.rate.ruleVersion }} 为基准，可跨页选择对比版本。</p>
    <ul>
      <li v-for="item in result.items" :key="item.rate.id">
        <strong>版本 {{ item.rate.ruleVersion }}　{{ states[item.state] }}</strong>
        <small v-if="item.effectiveAt"
          >设定生效时间 {{ new Date(item.effectiveAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) }}</small
        >
        <small
          >起步 {{ money(item.rate.baseFen) }}　含 {{ item.rate.includedMeters }} 米　每公里
          {{ money(item.rate.perKmFen) }}　每分钟 {{ money(item.rate.perMinuteFen) }}</small
        >
        <div class="actions">
          <button
            class="text"
            :disabled="loading || baseline?.rate.id === item.rate.id"
            @click="
              baseline = item;
              target = null;
            "
            >设为基准</button
          >
          <button
            v-if="baseline && item.rate.id !== baseline.rate.id"
            class="text"
            :disabled="loading"
            @click="target = item"
            >对比版本 {{ item.rate.ruleVersion }}</button
          >
        </div>
      </li>
    </ul>
    <div v-if="page || result.hasMore" class="actions">
      <button class="secondary" :disabled="loading || !page" @click="load(page - 1)">上一页版本</button>
      <span>第 {{ page + 1 }} 页</span>
      <button class="secondary" :disabled="loading || !result.hasMore" @click="load(page + 1)">下一页版本</button>
    </div>
    <table v-if="target" aria-label="价格版本对比">
      <thead>
        <tr
          ><th>项目</th><th>版本 {{ baseline.rate.ruleVersion }}</th
          ><th>版本 {{ target.rate.ruleVersion }}</th
          ><th>差额</th></tr
        >
      </thead>
      <tbody>
        <tr v-for="[label, before, after, delta] in rows" :key="label">
          <th scope="row">{{ label }}</th
          ><td>{{ before }}</td
          ><td>{{ after }}</td
          ><td>{{ delta }}</td>
        </tr>
      </tbody>
    </table>
  </template>
</template>

<style scoped>
thead {
  background: var(--rh-bg-page);
}
table {
  border-collapse: collapse;
  width: 100%;
  table-layout: fixed;
  font-size: 0.85rem;
  overflow-wrap: anywhere;
}
th,
td {
  text-align: right;
  padding: 0.35rem 0.1rem;
  border-bottom: 1px solid var(--rh-line);
}
th:first-child {
  text-align: left;
}
</style>
