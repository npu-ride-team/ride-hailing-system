<script setup>
import { ref, onMounted } from 'vue'
import { ledgerLabel, money, parseFen } from './api.js'
import WithdrawalList from './components/WithdrawalList.vue'
import { useAction } from './action.js'
const props = defineProps({ client: Object })
const wallet = ref(null),
  summary = ref(null),
  ledger = ref(null),
  kind = ref(''),
  history = ref(null),
  hasWithdrawals = ref(false)
const kinds = [
  'INCOME', 'WITHDRAW_HOLD', 'WITHDRAW_RELEASE', 'WITHDRAW_CAPTURE',
  'REFUND_HOLD', 'REFUND_RELEASE', 'REFUND_CAPTURE', 'REFUND_DEBIT',
  'REFUND_CREDIT', 'DEMO_TOPUP', 'PAYMENT', 'PAYMENT_DEBIT', 'PAYMENT_RELEASE', 'PAYMENT_CAPTURE',
]
const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium', hour12: false,
})
const date = ref(''),
  label = ref(''),
  password = ref(''),
  amount = ref(''),
  paymentPassword = ref(''),
  submitted = ref(false)
const { busy, failed, message, run } = useAction()
function ledgerPage(day, filter, cursor) {
  const params = new URLSearchParams({ date: day })
  if (filter) params.set('kind', filter)
  if (cursor) params.set('cursor', cursor)
  return props.client.finance('/ledger/page?' + params)
}
async function loadDay() {
  try {
    const s = await props.client.finance('/summary' + (date.value ? '?date=' + date.value : ''))
    // Use the server's exact business date even if the request straddles midnight.
    const page = await ledgerPage(s.date, kind.value)
    date.value = s.date
    summary.value = s
    ledger.value = page
  } catch (error) {
    date.value = summary.value?.date || ''
    throw error
  }
}
async function filterKind(filter) {
  const page = await ledgerPage(summary.value.date, filter)
  kind.value = filter
  ledger.value = page
}
async function moreLedger() {
  const page = await ledgerPage(summary.value.date, kind.value, ledger.value.nextCursor)
  ledger.value = { ...page, items: [...ledger.value.items, ...page.items] }
}
async function load() {
  const w = await props.client.finance('/wallet')
  wallet.value = w
  label.value = w.accountLabel || ''
  await Promise.all([loadDay(), history.value?.refresh()])
}
onMounted(() => run(load))
async function bind() {
  try {
    await props.client.finance('/account', 'PUT', {
      accountLabel: label.value.trim(),
      password: password.value,
    })
    await load()
  } finally {
    password.value = ''
  }
}
async function withdraw() {
  try {
    await props.client.finance('/withdrawals', 'POST', {
      accountLabel: wallet.value.accountLabel,
      amountFen: parseFen(amount.value),
      password: paymentPassword.value,
      requestKey: props.client.requestKey('/withdrawals'),
    })
    submitted.value = true
    await load()
  } finally {
    paymentPassword.value = ''
  }
}
function newWithdrawal() {
  props.client.newIntent('/withdrawals')
  submitted.value = false
  amount.value = ''
  message.value = '可填写下一笔提现'
}
</script>
<template>
  <div class="toolbar">
    <label>业务日期（北京时间）<input type="date" :disabled="busy" v-model="date" @change="run(loadDay)" /></label
    ><button class="secondary" :disabled="busy" @click="run(load)">
      刷新钱包
    </button>
  </div>
  <div v-if="wallet && summary" class="stats">
    <div>
      <small>可提现余额</small><strong>{{ money(wallet.balanceFen) }}</strong>
    </div>
    <div>
      <small>冻结金额</small><strong>{{ money(wallet.frozenFen) }}</strong>
      <small>其中提现中 {{ money(wallet.withdrawalFrozenFen) }}</small>
    </div>
    <div>
      <small>钱包总额</small><strong>{{ money(wallet.totalFen) }}</strong>
    </div>
    <div>
      <small>当日净收入</small><strong>{{ money(summary.netIncomeFen) }}</strong>
      <small>收入 {{ money(summary.incomeFen) }} · 退款 {{ money(summary.refundedFen) }}</small>
    </div>
  </div>
  <small v-if="summary">
    余额、冻结金额和钱包总额为当前值。当日净收入只计行程收入减已完成退款，提现和冻结不影响净收入。
  </small>
  <div class="grid">
    <section class="card">
      <h2>绑定演示收款账户</h2>
      <form @submit.prevent="run(bind, '收款账户已绑定')">
        <label
          >账户标识<input
            v-model.trim="label"
            required
            placeholder="仅填写演示标识" /></label
        ><label
          >二次验证密码<input
            type="password"
            v-model="password"
            autocomplete="current-password"
            required /></label
        ><button :disabled="busy">保存账户</button>
      </form>
    </section>
    <section class="card">
      <h2>提现</h2>
      <p>收款账户 · {{ wallet?.accountLabel || '请先绑定' }}</p>
      <form @submit.prevent="run(withdraw, '提现申请已受理，请查看审核状态')">
        <label
          >金额（元）<input
            v-model="amount"
            inputmode="decimal"
            required /></label
        ><label
          >二次验证密码<input
            type="password"
            v-model="paymentPassword"
            autocomplete="current-password"
            required /></label
        ><button :disabled="busy || !wallet?.accountLabel">提交提现</button>
      </form>
      <button
        class="secondary"
        v-if="submitted || hasWithdrawals"
        :disabled="busy"
        @click="newWithdrawal"
      >
        开始另一笔提现
      </button>
    </section>
    <section class="card">
      <h2>资金流水</h2>
      <label>流水类型
        <select :value="kind" :disabled="busy || !summary" @change="run(() => filterKind($event.target.value))">
          <option value="">全部类型</option>
          <option v-for="code in kinds" :key="code" :value="code">{{ ledgerLabel(code) }}</option>
        </select>
      </label>
      <p v-if="ledger">
        {{ summary.date }} 可提现余额变动 <b>{{ money(ledger.balanceChangeFen) }}</b>
        <small>汇总当日全部流水，包含冻结和解冻，不受类型筛选影响。</small>
      </p>
      <ul v-if="ledger?.items.length">
        <li v-for="row in ledger.items" :key="row.kind + row.referenceId">
          <b>{{ money(row.deltaFen) }} · {{ ledgerLabel(row.kind) }}</b
          ><small>{{ row.createdAt ? clock.format(new Date(row.createdAt)) : '' }} · {{ row.referenceId }}</small>
        </li>
      </ul>
      <p v-else-if="ledger">当日暂无符合条件的流水</p>
      <button v-if="ledger?.nextCursor" class="secondary" :disabled="busy" @click="run(moreLedger)">
        加载更多流水
      </button>
    </section>
    <section class="card">
      <h2>提现记录</h2>
      <small>所有日期的提现申请，按提交时间倒序排列。</small>
      <WithdrawalList v-if="wallet" ref="history" :client="client" :busy="busy" @loaded="hasWithdrawals = $event" />
    </section>
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在获取结果…' : message }}
  </p>
</template>
