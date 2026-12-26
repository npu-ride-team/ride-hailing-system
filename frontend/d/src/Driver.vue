<script setup>
import { ref, onMounted } from 'vue';
import { ledgerLabel, money, parseFen } from './api.js';
import LineIcon from './brand/LineIcon.vue';
import WithdrawalList from './components/WithdrawalList.vue';
import { useAction } from './action.js';
const props = defineProps({ client: Object });
defineOptions({ inheritAttrs: false });
const panel = ref('');
const hideBalance = ref(false);
const balance = (fen) => (hideBalance.value ? '••••' : money(fen));
function toggle(next) {
  panel.value = panel.value === next ? '' : next;
  password.value = '';
  paymentPassword.value = '';
}
function entryIcon(kind) {
  if (kind.startsWith('REFUND')) return 'refund';
  if (kind.startsWith('WITHDRAW')) return 'card';
  return kind === 'INCOME' ? 'car' : 'wallet';
}
const wallet = ref(null),
  summary = ref(null),
  ledger = ref(null),
  kind = ref(''),
  history = ref(null),
  hasWithdrawals = ref(false);
const kinds = [
  'INCOME',
  'WITHDRAW_HOLD',
  'WITHDRAW_RELEASE',
  'WITHDRAW_CAPTURE',
  'REFUND_HOLD',
  'REFUND_RELEASE',
  'REFUND_CAPTURE',
  'REFUND_DEBIT',
  'REFUND_CREDIT',
  'DEMO_TOPUP',
  'PAYMENT',
  'PAYMENT_DEBIT',
  'PAYMENT_RELEASE',
  'PAYMENT_CAPTURE',
];
const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  dateStyle: 'short',
  timeStyle: 'medium',
  hour12: false,
});
const date = ref(''),
  label = ref(''),
  password = ref(''),
  amount = ref(''),
  paymentPassword = ref(''),
  submitted = ref(false);
const { busy, failed, message, run } = useAction();
function ledgerPage(day, filter, cursor) {
  const params = new URLSearchParams({ date: day });
  if (filter) params.set('kind', filter);
  if (cursor) params.set('cursor', cursor);
  return props.client.finance('/ledger/page?' + params);
}
async function loadDay() {
  try {
    const s = await props.client.finance('/summary' + (date.value ? '?date=' + date.value : ''));
    // Use the server's exact business date even if the request straddles midnight.
    const page = await ledgerPage(s.date, kind.value);
    date.value = s.date;
    summary.value = s;
    ledger.value = page;
  } catch (error) {
    date.value = summary.value?.date || '';
    throw error;
  }
}
async function filterKind(filter) {
  const page = await ledgerPage(summary.value.date, filter);
  kind.value = filter;
  ledger.value = page;
}
async function moreLedger() {
  const page = await ledgerPage(summary.value.date, kind.value, ledger.value.nextCursor);
  ledger.value = { ...page, items: [...ledger.value.items, ...page.items] };
}
async function load() {
  const w = await props.client.finance('/wallet');
  wallet.value = w;
  label.value = w.accountLabel || '';
  await Promise.all([loadDay(), history.value?.refresh()]);
}
onMounted(() => run(load));
async function bind() {
  try {
    await props.client.finance('/account', 'PUT', {
      accountLabel: label.value.trim(),
      password: password.value,
    });
    await load();
    panel.value = '';
  } finally {
    password.value = '';
  }
}
async function withdraw() {
  try {
    await props.client.finance('/withdrawals', 'POST', {
      accountLabel: wallet.value.accountLabel,
      amountFen: parseFen(amount.value),
      password: paymentPassword.value,
      requestKey: props.client.requestKey('/withdrawals'),
    });
    submitted.value = true;
    panel.value = '';
    await load();
  } finally {
    paymentPassword.value = '';
  }
}
function newWithdrawal() {
  props.client.newIntent('/withdrawals');
  submitted.value = false;
  amount.value = '';
  message.value = '可填写下一笔提现';
}
</script>
<template>
  <div class="wallet-grid">
    <div class="accounts">
      <div v-if="wallet && summary" class="stats">
        <div class="account-sum">
          <small
            >可提现余额<button
              class="eye"
              :aria-label="hideBalance ? '显示余额' : '隐藏余额'"
              @click="hideBalance = !hideBalance"
              ><LineIcon :name="hideBalance ? 'hidden' : 'eye'" /></button
          ></small>
          <strong>{{ balance(wallet.balanceFen) }}</strong>
          <button class="withdraw" :aria-expanded="panel === 'withdraw'" :disabled="busy" @click="toggle('withdraw')"
            >提现</button
          >
        </div>
        <div>
          <small>冻结金额</small><strong>{{ balance(wallet.frozenFen) }}</strong>
          <small>其中提现中 {{ balance(wallet.withdrawalFrozenFen) }}</small>
        </div>
        <div>
          <small>钱包总额</small><strong>{{ balance(wallet.totalFen) }}</strong>
        </div>
      </div>
      <div class="card options">
        <button class="account-toggle" :disabled="busy" :aria-expanded="panel === 'account'" @click="toggle('account')">
          <LineIcon name="card" />收款账户<small>{{ wallet?.accountLabel || '去绑定' }}</small>
          <LineIcon name="arrow" />
        </button>
        <section v-show="panel === 'account'">
          <h3>绑定演示收款账户</h3>
          <form @submit.prevent="run(bind, '收款账户已绑定')">
            <label>账户标识<input v-model.trim="label" required placeholder="仅填写演示标识" /></label>
            <label
              >二次验证密码<input type="password" v-model="password" autocomplete="current-password" required
            /></label>
            <button :disabled="busy">保存账户</button>
          </form>
        </section>
        <section v-show="panel === 'withdraw'">
          <h3>提现</h3>
          <p>收款账户　{{ wallet?.accountLabel || '请先绑定' }}</p>
          <form @submit.prevent="run(withdraw, '提现申请已受理，请查看审核状态')">
            <label>金额（元）<input v-model="amount" inputmode="decimal" placeholder="0.00" required /></label>
            <label
              >二次验证密码<input type="password" v-model="paymentPassword" autocomplete="current-password" required
            /></label>
            <button :disabled="busy || !wallet?.accountLabel">提交提现</button>
          </form>
          <button class="secondary" v-if="submitted || hasWithdrawals" :disabled="busy" @click="newWithdrawal">
            开始另一笔提现
          </button>
        </section>
        <section class="withdrawals">
          <h2><LineIcon name="clock" />提现记录</h2>
          <small>全部日期，按申请时间倒序</small>
          <WithdrawalList v-if="wallet" ref="history" :client="client" :busy="busy" @loaded="hasWithdrawals = $event" />
        </section>
      </div>
    </div>
    <section class="card ledger">
      <div class="ledger-head">
        <h2>资金流水</h2>
        <button class="text" :disabled="busy" @click="run(load)"><LineIcon name="refresh" />刷新钱包</button>
      </div>
      <div class="fields">
        <label>业务日期（北京时间）<input type="date" :disabled="busy" v-model="date" @change="run(loadDay)" /></label>
        <label
          >流水类型
          <select :value="kind" :disabled="busy || !summary" @change="run(() => filterKind($event.target.value))">
            <option value="">全部类型</option>
            <option v-for="code in kinds" :key="code" :value="code">{{ ledgerLabel(code) }}</option>
          </select>
        </label>
      </div>
      <div v-if="summary" class="net">
        <div
          ><small>当日净收入</small><strong>{{ money(summary.netIncomeFen) }}</strong></div
        >
        <div
          ><small>行程收入</small><b>{{ money(summary.incomeFen) }}</b></div
        >
        <div
          ><small>已退款</small><b>{{ money(summary.refundedFen) }}</b></div
        >
      </div>
      <p v-if="ledger" class="change">
        {{ summary.date }} 可提现余额变动 <b>{{ money(ledger.balanceChangeFen) }}</b>
      </p>
      <ul v-if="ledger?.items.length">
        <li v-for="row in ledger.items" :key="row.kind + row.referenceId">
          <span class="flow-icon" :class="entryIcon(row.kind)"><LineIcon :name="entryIcon(row.kind)" /></span>
          <div>
            <b
              ><span>{{ money(row.deltaFen) }}</span
              >　{{ ledgerLabel(row.kind) }}</b
            >
            <small>{{ row.createdAt ? clock.format(new Date(row.createdAt)) : '' }}　{{ row.referenceId }}</small>
          </div>
        </li>
      </ul>
      <p v-else-if="ledger">当日暂无符合条件的流水</p>
      <button v-if="ledger?.nextCursor" class="secondary" :disabled="busy" @click="run(moreLedger)"
        >加载更多流水</button
      >
      <small class="note"
        >当日净收入为行程收入扣除已完成的退款。余额变动包含当日所有冻结和解冻，不受类型筛选影响。</small
      >
    </section>
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在获取结果…' : message }}
  </p>
</template>
<style scoped>
.wallet-grid {
  display: grid;
  grid-template-columns: minmax(316px, 36%) minmax(0, 1fr);
  gap: 22px;
  align-items: start;
}
.stats {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  background: #1d3141 url('./brand/wallet.webp') center / cover;
  color: white;
  padding: 24px;
  gap: 22px 12px;
  border: 0;
  box-shadow: 0 5px 12px rgb(32 43 53 / 10%);
}
.stats small {
  color: #f0f2f4;
}
.stats strong {
  font-size: 19px;
}
.account-sum {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
}
.account-sum small {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: 10px;
}
.account-sum strong {
  font-size: clamp(30px, 3vw, 40px);
}
.eye {
  display: flex;
  padding: 5px;
  background: transparent;
}
.withdraw {
  min-width: 76px;
  font-weight: 600;
}
.options {
  padding-block: 0;
}
.options section {
  padding: 18px 0;
  border-top: 1px solid var(--rh-line);
}
.options form button {
  width: 100%;
}
.options h3 {
  margin-top: 0;
}
.options .secondary {
  margin-top: 10px;
}
h2,
.ledger-head,
.ledger-head button,
.account-toggle,
.net,
li {
  display: flex;
  align-items: center;
  gap: 10px;
}
.account-toggle,
.account-toggle:enabled:hover {
  color: var(--rh-text-1);
  background: transparent;
  padding: 20px 0;
  font-size: 16px;
  font-weight: 600;
  text-align: left;
  width: 100%;
}
.account-toggle small {
  margin-left: auto;
  font-weight: 400;
}
.account-toggle svg {
  flex-shrink: 0;
}
.account-toggle[aria-expanded='true'] svg:last-child {
  transform: rotate(90deg);
}
h2 {
  margin: 0;
}
.withdrawals h2 {
  margin-bottom: 5px;
  font-size: 16px;
}
.ledger-head {
  justify-content: space-between;
  margin-bottom: 18px;
}
.ledger-head button {
  font-size: 13px;
  gap: 5px;
}
.net {
  background: var(--rh-bg-page);
  padding: 16px;
  border-radius: 10px;
}
.net > div {
  flex: 1;
  padding-left: 12px;
  border-left: 1px solid #dbdad6;
}
.net > div:first-child {
  border-left: none;
  padding: 0;
}
.net strong,
.net b {
  font: 600 20px/1.6 var(--rh-number);
}
.net strong {
  color: var(--rh-success);
}
.change {
  font-size: 13px;
  color: var(--rh-text-2);
}
.change b {
  color: var(--rh-text-1);
}
li {
  gap: 14px;
  padding: 16px 0;
}
li small {
  margin-top: 3px;
  font-size: 12px;
}
li b {
  font-size: 14px;
}
li b span {
  font: 600 17px/1 var(--rh-number);
}
.flow-icon {
  display: grid;
  place-items: center;
  border-radius: 12px;
  width: 38px;
  height: 38px;
  flex-shrink: 0;
  color: var(--rh-text-2);
  background: var(--rh-bg-page);
}
.car {
  color: var(--rh-success);
  background: #e6f4eb;
}
.refund {
  color: var(--rh-primary-press);
  background: var(--rh-primary-weak);
}
.note {
  margin-top: 14px;
  font-size: 12px;
}
@media (max-width: 820px) {
  .wallet-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 14px;
  }
  .stats {
    padding: 20px;
    gap: 14px;
  }
}
@media (max-width: 520px) {
  .net {
    padding: 10px;
    gap: 4px;
  }
  .net b,
  .net strong {
    font-size: 16px;
  }
  .net small {
    font-size: 12px;
  }
  .net > div {
    padding-left: 6px;
  }
  .fields label {
    font-size: 12px;
  }
  .fields {
    grid-template-columns: minmax(0, 1.35fr) minmax(0, 1fr);
  }
  .fields input,
  .fields select {
    padding-inline: 4px;
    font-size: 14px;
  }
}
</style>
