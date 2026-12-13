<script setup>
import { ref, onMounted } from 'vue'
import { ledgerLabel, money, parseFen, withdrawalStatus } from './api.js'
import WithdrawalProgress from './components/WithdrawalProgress.vue'
import { useAction } from './action.js'
const props = defineProps({ client: Object })
const wallet = ref(null),
  summary = ref(null),
  ledger = ref([]),
  withdrawals = ref([])
const date = ref(''),
  label = ref(''),
  password = ref(''),
  amount = ref(''),
  paymentPassword = ref(''),
  submitted = ref(false)
const { busy, failed, message, run } = useAction()
async function load() {
  const [w, s, l, list] = await Promise.all([
    props.client.finance('/wallet'),
    props.client.finance(
      '/summary' + (date.value ? '?date=' + date.value : ''),
    ),
    props.client.finance('/ledger'),
    props.client.finance('/withdrawals'),
  ])
  wallet.value = w
  summary.value = s
  ledger.value = l
  withdrawals.value = list
  label.value = w.accountLabel || ''
  date.value = s.date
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
    const result = await props.client.finance('/withdrawals', 'POST', {
      accountLabel: wallet.value.accountLabel,
      amountFen: parseFen(amount.value),
      password: paymentPassword.value,
      requestKey: props.client.requestKey('/withdrawals'),
    })
    submitted.value = true
    withdrawals.value = [
      result,
      ...withdrawals.value.filter((w) => w.id !== result.id),
    ]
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
    <label>业务日期<input type="date" v-model="date" /></label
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
        v-if="submitted || withdrawals.length"
        :disabled="busy"
        @click="newWithdrawal"
      >
        开始另一笔提现
      </button>
    </section>
    <section class="card">
      <h2>资金流水</h2>
      <ul v-if="ledger.length">
        <li v-for="row in ledger" :key="row.kind + row.referenceId">
          <b>{{ money(row.deltaFen) }} · {{ ledgerLabel(row.kind) }}</b
          ><small>{{ row.createdAt }} · {{ row.referenceId }}</small>
        </li>
      </ul>
      <p v-else>暂无流水</p>
    </section>
    <section class="card">
      <h2>提现记录</h2>
      <ul v-if="withdrawals.length">
        <li v-for="row in withdrawals" :key="row.id">
          <b>{{ money(row.amountFen) }} · {{ withdrawalStatus(row.status) }}</b
          ><small>提现单 {{ row.id }}</small>
          <WithdrawalProgress :key="row.status" :client="client" :id="row.id" />
        </li>
      </ul>
      <p v-else>暂无提现</p>
    </section>
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在获取结果…' : message }}
  </p>
</template>
