<script setup>
import { onMounted, ref } from 'vue';
import RiskReview from './RiskReview.vue';
import { useAction } from '../action.js';
import { channels, ledgerLabel, money, statusLabel, withdrawalStatus } from '../api.js';

const props = defineProps({ client: { type: Object, required: true } });
const { busy, failed, message, run } = useAction();
const differences = ref(null);
const referenceId = ref('');
const audit = ref(null);
const journal = ref(null);
const operations = {
  ACCOUNT: '收款账户',
  PREFERENCE: '默认支付方式',
  REPLAY: '通知重投',
  TOPUP: '模拟充值',
  PAYMENT: '支付',
  REFUND: '退款',
  WITHDRAWAL: '提现',
};
const sources = {
  ADMIN: '管理员',
  DRIVER: '司机',
  PASSENGER: '乘客',
  CALLBACK: '渠道回调',
  POLL: '渠道补查',
  SAGA: '打款任务',
};
const accounts = {
  AVAILABLE: '可用余额',
  FROZEN: '冻结余额',
  CLEARING: '清算账户',
  EXTERNAL: '外部账户',
};
const states = {
  NEW: '新建',
  UNBOUND: '未绑定',
  BOUND: '已绑定',
  DEAD: '投递失败',
  READY: '待投递',
};
function state(operation, code) {
  if (code === 'NEW') return states.NEW;
  if (operation === 'WITHDRAWAL') return withdrawalStatus(code);
  return states[code] || channels[code] || statusLabel(code);
}
async function reconcile() {
  differences.value = null;
  differences.value = await props.client.finance('/reconciliation/items');
}
function clearRecords() {
  audit.value = null;
  journal.value = null;
}
async function search(id) {
  referenceId.value = id;
  clearRecords();
  const query = id ? '?referenceId=' + encodeURIComponent(id) : '';
  const [history, postings] = await Promise.all([
    props.client.finance('/audit' + query),
    id ? props.client.finance('/journal' + query) : null,
  ]);
  audit.value = history;
  journal.value = postings;
}
onMounted(() => run(() => search('')));
</script>
<template>
  <div class="grid">
    <section class="card">
      <h2>逐笔对账</h2>
      <RiskReview :client="client" />
      <button :disabled="busy" @click="run(reconcile)">核对单据与账本</button>
      <p v-if="differences?.length === 0">逐笔核对无差异</p>
      <p v-if="differences?.length === 100">仅展示前 100 条差异</p>
      <ul v-if="differences?.length" aria-label="逐笔差异">
        <li v-for="item in differences" :key="[item.ownerId, item.kind, item.referenceId].join('/')">
          <b class="error">{{ item.issue }}　{{ ledgerLabel(item.kind) }}</b>
          <small>
            账户 {{ item.ownerId }}
            <template v-if="item.orderId != null">　订单 {{ item.orderId }}</template>
          </small>
          <p>
            应记 {{ money(item.expectedFen) }}　实记 {{ money(item.actualFen) }} 　差额
            {{ item.differenceFen > 0 ? '+' : '' }}{{ money(item.differenceFen) }}
          </p>
          <button class="text" :disabled="busy" @click="run(() => search(item.referenceId))">
            查看单据 {{ item.referenceId }}
          </button>
        </li>
      </ul>
    </section>
    <section class="card">
      <h2>资金审计</h2>
      <form @submit.prevent="run(() => search(referenceId))">
        <label>
          业务单号
          <input v-model.trim="referenceId" :disabled="busy" @input="clearRecords" placeholder="留空查询最近操作" />
        </label>
        <div class="actions">
          <button :disabled="busy">查询记录</button>
          <button v-if="referenceId" type="button" class="secondary" :disabled="busy" @click="run(() => search(''))">
            最近操作
          </button>
        </div>
      </form>
      <template v-if="journal">
        <h3>借贷分录</h3>
        <p v-if="!journal.length">本单暂无分录</p>
        <ul v-else aria-label="借贷分录">
          <li v-for="row in journal" :key="[row.ownerId, row.kind, row.referenceId].join('/')">
            <b>{{ ledgerLabel(row.kind) }}　{{ money(row.amountFen) }}</b>
            <div>借方 {{ accounts[row.debitAccount] }}　贷方 {{ accounts[row.creditAccount] }}</div>
            <small>账户 {{ row.ownerId }}　{{ row.createdAt }}</small>
          </li>
        </ul>
      </template>
      <template v-if="audit">
        <h3>{{ referenceId ? '本单操作记录' : '最近操作' }}</h3>
        <p v-if="!audit.length">暂无操作记录</p>
        <ul v-else aria-label="操作记录">
          <li v-for="row in audit" :key="row.id">
            <b>
              {{ operations[row.operation] || row.operation }}
              <template v-if="row.amountFen != null">　{{ money(row.amountFen) }}</template>
            </b>
            <div>{{ state(row.operation, row.fromStatus) }} → {{ state(row.operation, row.toStatus) }}</div>
            <small>
              {{ sources[row.source] || row.source }}
              <template v-if="row.actorId != null"> #{{ row.actorId }}</template>
              　{{ row.createdAt }}
            </small>
            <button v-if="!referenceId" class="text" :disabled="busy" @click="run(() => search(row.referenceId))">
              查看记录 {{ row.referenceId }}
            </button>
          </li>
        </ul>
      </template>
    </section>
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在核查…' : message }}
  </p>
</template>
<style scoped>
ul {
  max-height: 30rem;
  overflow: auto;
}
li {
  line-height: 1.6;
  font-variant-numeric: tabular-nums;
}
.text {
  margin-top: 0.35rem;
  text-decoration: underline;
  text-decoration-color: #e7b5a8;
  overflow-wrap: anywhere;
  text-underline-offset: 0.18rem;
}
</style>
