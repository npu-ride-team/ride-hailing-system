<script setup>
import { computed, defineAsyncComponent, onMounted, ref } from 'vue';
import { money } from '../api.js';
import { useAction } from '../action.js';
import { financeRows, refundRate, reportDays, reportLabels, saveCsv, saveWorkbook } from '../financeFiles.js';

const Trend = defineAsyncComponent(() => import('./FinanceTrend.vue'));
const props = defineProps({ client: Object, role: String });
const { busy, message, run } = useAction();
const end = ref(''),
  period = ref(7),
  raw = ref([]);
const selected = ref('platform');
const hasShares = computed(() => props.role && raw.value[0]?.platformFen != null);
const mode = computed(() => (!hasShares.value ? 'legacy' : props.role === 'ADMIN' ? selected.value : 'driver'));
const labels = computed(() => reportLabels[mode.value]);
const days = computed(() => reportDays(raw.value, mode.value));
const caption = computed(() => (mode.value === 'legacy' ? '行程收入' : labels.value[0]));
function summarize(rows) {
  return rows.reduce(
    (sum, row) => ({
      incomeFen: sum.incomeFen + row.incomeFen,
      refundedFen: sum.refundedFen + row.refundedFen,
      paymentCount: sum.paymentCount + row.paymentCount,
      refundCount: sum.refundCount + row.refundCount,
    }),
    { incomeFen: 0, refundedFen: 0, paymentCount: 0, refundCount: 0 },
  );
}
const totals = computed(() => summarize(days.value));
const filename = computed(() => caption.value + '-' + days.value[0].date + '-' + days.value.at(-1).date);
async function load() {
  raw.value = [];
  const query = new URLSearchParams({ days: period.value });
  if (end.value) query.set('end', end.value);
  const data = await props.client.finance('/reports/daily?' + query);
  if (!data.length) throw new Error('该范围暂无统计数据');
  const modes = props.role && data[0].platformFen != null ? ['platform', 'driver', 'passenger'] : ['legacy'];
  for (const name of modes) {
    const rows = reportDays(data, name);
    if ([...rows, summarize(rows)].some((day) => ![day.incomeFen, day.refundedFen].every(Number.isSafeInteger)))
      throw new Error('金额超出精度范围，请缩小查询范围');
  }
  raw.value = data;
  end.value = data.at(-1).date;
}
onMounted(() => run(load));
</script>
<template>
  <form class="toolbar" @submit.prevent="run(load)">
    <label>截止日期<input type="date" v-model="end" :disabled="busy" @input="raw = []" /></label>
    <label
      >统计周期<select v-model="period" :disabled="busy" @change="raw = []">
        <option v-for="n in [7, 14, 30, 31]" :key="n" :value="n">近 {{ n }} 天</option>
      </select></label
    >
    <button :disabled="busy">查询报表</button>
    <template v-if="days.length">
      <button type="button" class="secondary" :disabled="busy" @click="run(() => saveWorkbook(days, filename, mode))">
        导出 Excel
      </button>
      <button
        type="button"
        class="secondary"
        :disabled="busy"
        @click="run(() => saveCsv(financeRows(days, mode), filename))"
      >
        导出 CSV
      </button>
    </template>
  </form>
  <p v-if="busy || message" role="status" :class="{ error: message }">
    {{ busy ? '正在处理…' : message }}
  </p>
  <template v-if="days.length">
    <div v-if="hasShares && role === 'ADMIN'" class="report-mode" role="group" aria-label="报表口径">
      <button
        v-for="key in ['platform', 'driver', 'passenger']"
        :key="key"
        class="secondary"
        type="button"
        :aria-pressed="mode === key"
        :disabled="busy"
        @click="selected = key"
      >
        {{ reportLabels[key][key === 'passenger' ? 0 : 2] }}
      </button>
    </div>
    <div class="stats">
      <div>
        <small>{{ caption }}　{{ totals.paymentCount }} 笔</small><strong>{{ money(totals.incomeFen) }}</strong>
      </div>
      <div>
        <small>{{ labels[1] }}　{{ totals.refundCount }} 笔</small><strong>{{ money(totals.refundedFen) }}</strong>
      </div>
      <div>
        <small>{{ labels[2] }}</small
        ><strong>{{ money(totals.incomeFen - totals.refundedFen) }}</strong>
      </div>
      <div>
        <small>{{ labels[3] }}</small
        ><strong>{{ refundRate(totals) }}</strong>
      </div>
    </div>
    <section class="card">
      <h2>{{ caption }}趋势</h2>
      <Trend :days="days" :labels="labels" />
      <p class="meta">
        按北京时间统计，{{ labels[0] }}按入账日、{{ labels[1] }}按退款成功日计入。 {{ labels[3] }}为同期{{
          labels[1]
        }}金额除以{{ labels[0] }}，跨日退款时可能超过 100%。
      </p>
      <div class="scroll">
        <table :aria-label="caption + '日报'">
          <thead>
            <tr>
              <th>日期</th>
              <th v-for="label in labels" :key="label">{{ label }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="day in [...days].reverse()" :key="day.date">
              <th scope="row">{{ day.date }}</th>
              <td>{{ money(day.incomeFen) }}</td>
              <td>{{ money(day.refundedFen) }}</td>
              <td>{{ money(day.incomeFen - day.refundedFen) }}</td>
              <td>{{ refundRate(day) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </template>
</template>
<style scoped>
.toolbar {
  align-items: end;
}
.report-mode {
  display: inline-flex;
  gap: 3px;
  padding: 4px;
  margin: 14px 0 4px;
  border-radius: 12px;
  background: var(--rh-bg-page);
}
.report-mode button.secondary {
  min-height: 36px;
  padding: 5px 14px;
  background: transparent;
  color: var(--rh-text-2);
  border: none;
}
.report-mode button.secondary[aria-pressed='true'] {
  background: white;
  color: var(--rh-primary-press);
  box-shadow: 0 1px 4px #192e3b20;
}
.stats > div {
  min-width: 0;
}
.stats > div:nth-child(3) strong {
  color: var(--rh-primary-press);
}
thead {
  background: var(--rh-bg-page);
  color: var(--rh-text-2);
}
tbody tr:hover {
  background: var(--rh-primary-weak);
}
@media (max-width: 520px) {
  .toolbar label {
    flex: 1 1 auto;
  }
  .stats strong {
    font-size: 20px;
  }
}
.scroll {
  overflow-x: auto;
}
table {
  border-collapse: collapse;
  width: 100%;
  text-align: right;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
th,
td {
  padding: 0.65rem 0.5rem;
  border-bottom: 1px solid var(--rh-line);
}
th:first-child {
  text-align: left;
}
tbody th {
  font-weight: normal;
}
</style>
