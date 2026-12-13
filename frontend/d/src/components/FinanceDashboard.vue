<script setup>
import { computed, defineAsyncComponent, onMounted, ref } from 'vue'
import { money } from '../api.js'
import { useAction } from '../action.js'
import { financeRows, refundRate, saveCsv, saveWorkbook } from '../financeFiles.js'

const Trend = defineAsyncComponent(() => import('./FinanceTrend.vue'))
const props = defineProps({ client: Object })
const { busy, message, run } = useAction()
const end = ref(''),
  period = ref(7),
  days = ref([])
function summarize(rows) {
  return rows.reduce(
    (sum, row) => ({
      incomeFen: sum.incomeFen + row.incomeFen,
      refundedFen: sum.refundedFen + row.refundedFen,
      paymentCount: sum.paymentCount + row.paymentCount,
      refundCount: sum.refundCount + row.refundCount,
    }),
    { incomeFen: 0, refundedFen: 0, paymentCount: 0, refundCount: 0 },
  )
}
const totals = computed(() => summarize(days.value))
const filename = computed(
  () => '行程收入-' + days.value[0].date + '-' + days.value.at(-1).date,
)
async function load() {
  days.value = []
  const query = new URLSearchParams({ days: period.value })
  if (end.value) query.set('end', end.value)
  const data = await props.client.finance('/reports/daily?' + query)
  if (!data.length) throw new Error('该范围暂无统计数据')
  if (
    [...data, summarize(data)].some(
      (day) => ![day.incomeFen, day.refundedFen].every(Number.isSafeInteger),
    )
  )
    throw new Error('金额超出精度范围，请缩小查询范围')
  days.value = data
  end.value = data.at(-1).date
}
onMounted(() => run(load))
</script>
<template>
  <form class="toolbar" @submit.prevent="run(load)">
    <label
      >截止日期<input type="date" v-model="end" :disabled="busy" @input="days = []"
    /></label>
    <label
      >统计周期<select v-model="period" :disabled="busy" @change="days = []">
        <option v-for="n in [7, 14, 30, 31]" :key="n" :value="n">近 {{ n }} 天</option>
      </select></label
    >
    <button :disabled="busy">查询报表</button>
    <template v-if="days.length">
      <button
        type="button"
        class="secondary"
        :disabled="busy"
        @click="run(() => saveWorkbook(days, filename))"
      >
        导出 Excel
      </button>
      <button
        type="button"
        class="secondary"
        :disabled="busy"
        @click="run(() => saveCsv(financeRows(days), filename))"
      >
        导出 CSV
      </button>
    </template>
  </form>
  <p v-if="busy || message" role="status" :class="{ error: message }">
    {{ busy ? '正在处理…' : message }}
  </p>
  <template v-if="days.length">
    <div class="stats">
      <div>
        <small>行程收入 · {{ totals.paymentCount }} 笔</small
        ><strong>{{ money(totals.incomeFen) }}</strong>
      </div>
      <div>
        <small>成功退款 · {{ totals.refundCount }} 笔</small
        ><strong>{{ money(totals.refundedFen) }}</strong>
      </div>
      <div>
        <small>净收入</small
        ><strong>{{ money(totals.incomeFen - totals.refundedFen) }}</strong>
      </div>
      <div>
        <small>退款金额占比</small><strong>{{ refundRate(totals) }}</strong>
      </div>
    </div>
    <section class="card">
      <h2>行程收入趋势</h2>
      <Trend :days="days" />
      <p class="meta">
        上海自然日，收入按到账日、退款按成功日计入。退款金额占比为同期成功退款金额除以收入，跨日退款可能超过
        100%。无收入时不计算。
      </p>
      <div class="scroll">
        <table aria-label="行程收入日报">
          <thead>
            <tr>
              <th>日期</th>
              <th>收入</th>
              <th>退款</th>
              <th>净收入</th>
              <th>退款金额占比</th>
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
tbody tr:hover { background: var(--rh-primary-weak); }
@media (max-width: 520px) {
  .toolbar label { flex: 1 1 auto; }
  .stats strong { font-size: 20px; }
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
