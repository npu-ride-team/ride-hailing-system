<script setup>
import { computed } from 'vue'
import { money } from '../api.js'

const props = defineProps({ explanation: { type: Object, required: true } })
const feeRows = computed(() => [
  ['起步费', 'baseFen'],
  ['超里程费', 'distanceFen'],
  ['时长费', 'timeFen'],
  ...(props.explanation.bill.adjustmentFen ? [['账单更正', 'adjustmentFen']] : []),
  ['合计', 'amountFen'],
])
const summary = computed(() => {
  const change = props.explanation.change.amountFen
  if (change === 0) return '实际车费与预估相同'
  return (
    '实际车费比预估' + (change > 0 ? '多 ' : '少 ') + money(Math.abs(change))
  )
})

function trip(fare) {
  const minutes = Math.floor(fare.durationSeconds / 60)
  const seconds = Math.round(fare.durationSeconds * 10) % 600 / 10
  const duration = seconds
    ? minutes + ' 分 ' + seconds + ' 秒'
    : minutes + ' 分钟'
  return fare.distanceMeters / 1000 + ' 公里，' + duration
}
</script>
<template>
  <div class="comparison">
    <h3>{{ summary }}</h3>
    <p>
      预估行程 {{ trip(explanation.quote) }}<br />实际行程
      {{ trip(explanation.bill) }}
    </p>
    <table aria-label="订单报价与实际账单对照">
      <thead>
        <tr>
          <th scope="col">费用</th>
          <th scope="col">预估</th>
          <th scope="col">实际</th>
          <th scope="col">差额</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="[label, key] in feeRows" :key="key">
          <th scope="row">
            {{ key === 'baseFen' && (explanation.quote.nightFen || explanation.quote.holidayFen)
              ? '起步费及附加费' : label }}
          </th>
          <td>{{ money(explanation.quote[key]) }}</td>
          <td>{{ money(explanation.bill[key]) }}</td>
          <td>
            {{ explanation.change[key] > 0 ? '+' : ''
            }}{{ money(explanation.change[key]) }}
          </td>
        </tr>
      </tbody>
    </table>
    <details>
      <summary>查看计价依据</summary>
      <dl class="details">
        <dt>原报价</dt>
        <dd>{{ explanation.quote.id }}</dd>
        <dt>账单</dt>
        <dd>{{ explanation.bill.id }}</dd>
        <dt>计价规则</dt>
        <dd>
          {{ explanation.bill.cityCode }} · {{ explanation.bill.vehicleType }} ·
          版本 {{ explanation.bill.ruleVersion }}
        </dd>
        <dt>行程测量记录</dt>
        <dd>{{ explanation.bill.measurementRef }}</dd>
      </dl>
      <p class="meta">分项金额取自原报价和结算账单，均已取整到分。</p>
    </details>
  </div>
</template>
<style scoped>
.comparison table {
  width: 100%;
  border-collapse: collapse;
  font-variant-numeric: tabular-nums;
}
th,
td {
  padding: 0.5rem 0.15rem;
  text-align: right;
  border-bottom: 1px solid var(--rh-line);
}
th:first-child {
  text-align: left;
}
tbody th {
  font-weight: normal;
}
tbody tr:last-child {
  font-weight: bold;
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
}
details {
  margin-top: 0.8rem;
}
summary {
  color: var(--rh-primary-press);
  cursor: pointer;
}
.details {
  grid-template-columns: auto minmax(0, 1fr);
}
.details dd {
  text-align: right;
}
</style>
