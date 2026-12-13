<script setup>
import { onMounted, ref } from 'vue'
import { ledgerLabel, money, orderPath, statusLabel } from '../api.js'
import { useAction } from '../action.js'

const props = defineProps({ client: Object })
const { busy, message, failed, run } = useAction()
const order = ref(''),
  result = ref(null),
  selected = ref(''),
  password = ref('')
const types = {
  PAYMENT: '支付',
  REFUND: '退款',
  PAYMENT_SUCCEEDED: '支付通知',
  REFUND_SUCCEEDED: '退款通知',
}
const deliveries = { DEAD: '投递失败', READY: '等待重试' }
function clearSelection() {
  selected.value = ''
  password.value = ''
}
function reset() {
  result.value = null
  clearSelection()
}
async function search() {
  reset()
  if (order.value) orderPath(order.value)
  result.value = await props.client.finance(
    '/incidents' + (order.value ? '?orderId=' + order.value : ''),
  )
}
function choose(id) {
  clearSelection()
  selected.value = id
}
async function replay() {
  if (!password.value || !selected.value) throw new Error('请输入二次验证密码')
  const event = selected.value
  const verification = password.value
  clearSelection()
  await props.client.finance('/outbox/' + encodeURIComponent(event) + '/replay', 'POST', {
    password: verification,
  })
  try {
    await search()
  } catch {
    throw new Error('通知已加入重试队列，列表暂未刷新。请重新查询。')
  }
}
onMounted(() => run(search))
</script>
<template>
  <section class="card">
    <h2>异常资金处理中心</h2>
    <form @submit.prevent="run(search)" class="toolbar">
      <label
        >订单号<input
          v-model.trim="order"
          inputmode="numeric"
          placeholder="留空查看全部"
          :disabled="busy"
          @input="reset"
      /></label>
      <button :disabled="busy">查询异常</button>
    </form>
    <p class="meta">
      待核实和失败记录仅供排查。支付和退款确认请前往资金审核，重投通知不会再次扣款。
    </p>
    <p class="notice" role="status" :class="{ error: failed }">
      {{ busy ? '正在处理…' : message }}
    </p>
    <div v-if="result" class="grid">
      <div>
        <h3>待核实、失败及重试记录</h3>
        <p v-if="!result.records.length">暂无待核实或失败记录</p>
        <small v-if="result.records.length === 100"
          >仅显示最近 100 条，按订单号可缩小范围。</small
        >
        <ul>
          <li v-for="row in result.records" :key="row.referenceId">
            <b>订单 {{ row.orderId }} · {{ types[row.kind] }} · {{ money(row.amountFen) }}</b>
            <div>{{ deliveries[row.status] || statusLabel(row.status) }}</div>
            <small>{{ row.referenceId }} · {{ row.createdAt }}</small>
            <template v-if="deliveries[row.status]">
              <small>已尝试 {{ row.attempts }} 次</small>
              <form
                v-if="selected === row.referenceId"
                @submit.prevent="run(replay, '通知已进入重试队列，送达结果请稍后刷新。')"
              >
                <label
                  >重投二次验证密码<input
                    v-model="password"
                    type="password"
                    autocomplete="current-password"
                    required
                /></label>
                <div class="actions">
                  <button :disabled="busy">确认重投</button>
                  <button type="button" class="secondary" @click="clearSelection">
                    取消
                  </button>
                </div>
              </form>
              <button v-else class="text" :disabled="busy" @click="choose(row.referenceId)">
                重投通知
              </button>
            </template>
          </li>
        </ul>
      </div>
      <div>
        <h3>单据差异 · {{ result.differences.count }} 处</h3>
        <p v-if="!result.differences.count">未发现对应单据差异</p>
        <small v-if="result.differences.count > 100">仅显示前 100 处</small>
        <ul>
          <li
            v-for="item in result.differences.items"
            :key="[item.ownerId, item.kind, item.referenceId].join('/')"
          >
            <b class="error">{{ ledgerLabel(item.kind) }} · {{ item.issue }}</b>
            <div>
              应记 {{ money(item.expectedFen) }} · 实记 {{ money(item.actualFen) }} · 差额
              {{ money(item.differenceFen) }}
            </div>
            <small
              >账户 {{ item.ownerId }}
              <template v-if="item.orderId">· 订单 {{ item.orderId }}</template></small
            >
            <small>业务单号 {{ item.referenceId }}</small>
          </li>
        </ul>
      </div>
    </div>
  </section>
</template>
<style scoped>
h3 {
  border-bottom: 1px solid var(--rh-line);
  padding-bottom: 10px;
}
li:first-child { border-top: none; }
li {
  line-height: 1.75;
  font-variant-numeric: tabular-nums;
}
.toolbar {
  align-items: end;
}
</style>
