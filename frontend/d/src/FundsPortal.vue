<script setup>
import { displayStop } from '../../packages/tokens/src/index.ts';
import { computed, onMounted, ref } from 'vue';
import { createClient, money, orderPath, statusLabel } from './api.js';
import { useAction } from './action.js';
import LineIcon from './brand/LineIcon.vue';
import FinanceDashboard from './components/FinanceDashboard.vue';
import FareComparison from './components/FareComparison.vue';
import PaymentReceipt from './components/PaymentReceipt.vue';
import TripDownloads from './components/TripDownloads.vue';
import './brand/theme.css';

const query = new URLSearchParams(location.search);
const orderId = query.get('orderId');
const role = ref('');
const details = ref(null);
const payment = ref(null);
const { busy, message, run } = useAction();
const canReport = computed(() => ['ADMIN', 'DRIVER'].includes(role.value));
const reporting = computed(() => canReport.value && !orderId);
const title = computed(() => (role.value === 'ADMIN' ? '财务报表' : '收入报表'));
const date = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  dateStyle: 'medium',
  timeStyle: 'short',
  hour12: false,
});

// 复用独立组件的读取契约，仅访问当前登录用户在同一后端可见的数据。
const token = sessionStorage.getItem('ride.token');
const api = createClient(token, 'reports');
async function request(path) {
  if (!token || sessionStorage.getItem('ride.token') !== token) {
    location.replace('/');
    throw Error('请重新登录');
  }
  try {
    const result = await api.request('/api' + path);
    if (sessionStorage.getItem('ride.token') !== token) throw Error('当前账号已切换');
    return result;
  } catch (error) {
    if (error.status === 401 && sessionStorage.getItem('ride.token') === token) {
      sessionStorage.removeItem('ride.token');
      location.replace('/login.html?reason=expired');
    }
    throw error;
  }
}
const client = { finance: (path) => request('/finance' + path) };

async function load() {
  role.value = (await request('/auth/me')).role;
  if (reporting.value) return;
  if (!orderId) return location.replace('/history.html?status=COMPLETED');
  const path = orderPath(orderId);
  const [explanation, checkout] = await Promise.all([
    client.finance(path + '/explanation'),
    client.finance(path + '/checkout'),
  ]);
  if (checkout.billId !== explanation.bill.id || String(explanation.order.id) !== orderId)
    throw Error('账单已变化，请重新查询');
  details.value = explanation;
  payment.value = checkout;
}

function paymentState({ status, refunded, refundStatus }) {
  if (status === 'SUCCESS') {
    const detail = { FULL: '已全额退款', PARTIAL: '已部分退款', PENDING: '退款处理中', FAILED: '退款未通过' };
    return '已支付' + (detail[refundStatus] ? '　' + detail[refundStatus] : Number(refunded) ? '　含退款' : '');
  }
  return status && status !== 'UNPAID' ? '支付' + statusLabel(status) : '待支付';
}

onMounted(() => run(load));
</script>

<template>
  <main class="statement">
    <div v-if="role" class="statement-nav">
      <strong>{{ reporting ? title : '电子行程单' }}</strong>
      <a v-if="reporting" class="history" href="/finance.html">
        {{ role === 'ADMIN' ? '资金管理' : '我的钱包' }} <LineIcon name="chevron" :size="14" />
      </a>
      <a v-else class="history" :href="'/history.html?orderId=' + orderId + '#detail'">
        返回订单详情 <LineIcon name="chevron" :size="14" />
      </a>
    </div>

    <p v-if="message" role="alert" class="error">
      {{ message }}
      <button class="secondary" @click="run(load)">重试</button>
    </p>
    <FinanceDashboard v-if="reporting" :client="client" :role="role" />
    <template v-else-if="details">
      <div class="top">
        <h1>{{ displayStop(details.order.origin) }} → {{ displayStop(details.order.destination) }}</h1>
        <small>订单 #{{ orderId }}　{{ date.format(new Date(details.order.createdAt)) }}</small>
      </div>
      <div class="ticket-grid">
        <section class="card">
          <FareComparison :explanation="details" />
          <TripDownloads :explanation="details" />
        </section>
        <section class="card">
          <h2>收付款记录</h2>
          <p class="state" role="status">{{ paymentState(payment) }}</p>
          <dl class="amounts">
            <dt>结算车费</dt>
            <dd>{{ money(details.bill.amountFen) }}</dd>
            <template v-if="payment.status === 'SUCCESS'">
              <dt>支付成功</dt>
              <dd>{{ money(details.bill.amountFen) }}</dd>
              <dt>已退款</dt>
              <dd>{{ money(Math.round(payment.refunded * 100)) }}</dd>
              <template v-if="payment.pendingRefund > 0">
                <dt>退款处理中</dt>
                <dd>{{ money(Math.round(payment.pendingRefund * 100)) }}</dd>
              </template>
              <dt>扣除已退金额后</dt>
              <dd>{{ money(details.bill.amountFen - Math.round(payment.refunded * 100)) }}</dd>
              <template v-if="role === 'ADMIN'">
                <dt>仍可退款</dt>
                <dd>{{ money(Math.round(payment.refundable * 100)) }}</dd>
              </template>
            </template>
          </dl>
          <PaymentReceipt
            v-if="role !== 'DRIVER' && payment.status === 'SUCCESS' && payment.paymentId"
            :client="client"
            :order-id="orderId"
            :payment-id="payment.paymentId"
          />
          <div class="links">
            <a v-if="payment.canPay || role !== 'DRIVER'" :href="'/finance.html?orderId=' + orderId">
              {{ payment.canPay ? '核对并支付' : '查看支付与退款' }}
            </a>
          </div>
        </section>
      </div>
    </template>
    <p v-if="busy" role="status">正在查询…</p>
  </main>
</template>

<style scoped>
.statement {
  max-width: 1150px;
  padding: 0 22px 42px;
  margin: 0 auto;
  color: var(--rh-text-1);
  font: 14px/1.6 var(--rh-font);
  font-variant-numeric: tabular-nums;
}
.statement :deep(*) {
  box-sizing: border-box;
}
.statement :deep(a) {
  color: var(--rh-primary-press);
  text-decoration: none;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.statement :deep(a:hover) {
  text-decoration: underline;
}
.statement-nav,
.links,
.statement :deep(.toolbar),
.statement :deep(.actions) {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}
.statement-nav {
  padding: 24px 0 18px;
  gap: 20px;
}
.statement-nav a {
  color: var(--rh-text-2);
  font-weight: 600;
}
.statement-nav .history {
  margin-left: auto;
  font-size: 13px;
  font-weight: 400;
}
.statement :deep(.card),
.statement :deep(.stats) {
  background: white;
  border: 1px solid var(--rh-line);
  padding: clamp(16px, 2.6vw, 26px);
  border-radius: 14px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.statement :deep(label) {
  display: grid;
  gap: 4px;
  font-size: 13px;
}
.statement :deep(button),
.statement :deep(select),
.statement :deep(input) {
  border: 1px solid var(--rh-line);
  padding: 9px 12px;
  border-radius: 9px;
  background: white;
  color: inherit;
  font: inherit;
  min-height: 40px;
  cursor: pointer;
}
.statement :deep(button:not(.secondary)) {
  background: var(--rh-primary);
  color: white;
  border-color: var(--rh-primary);
  font-weight: 600;
}
.statement :deep(button:enabled:hover) {
  border-color: var(--rh-primary-press);
}
.statement :deep(button:disabled) {
  opacity: 0.6;
  cursor: wait;
}
.statement :deep(.toolbar) {
  align-items: end;
}
.statement :deep(.stats) {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin: 16px 0;
}
.statement :deep(.stats strong) {
  display: block;
  font: 600 clamp(20px, 2.6vw, 30px) / 1.5 var(--rh-number);
}
.statement :deep(.error) {
  color: var(--rh-danger);
}
.statement :deep(.meta),
.statement :deep(small) {
  font-size: 13px;
  color: var(--rh-text-3);
}
.statement :deep(h2),
.statement :deep(h3) {
  font-size: 17px;
  margin: 0 0 12px;
}
.statement :deep(dd) {
  margin: 0;
  overflow-wrap: anywhere;
}
.statement :deep(.details),
.amounts {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 7px 14px;
}
.statement :deep(.actions),
.links {
  margin-top: 20px;
}
.amounts dd {
  font-size: 16px;
  text-align: right;
}
.top {
  margin-bottom: 18px;
  overflow-wrap: anywhere;
}
.top h1 {
  font-size: 20px;
  margin: 0;
}
.ticket-grid {
  display: grid;
  grid-template-columns: 1.3fr 1fr;
  align-items: start;
  gap: 16px;
}
.state {
  color: var(--rh-primary-press);
}
@media (max-width: 720px) {
  .statement {
    padding-inline: 14px;
  }
  .statement-nav {
    gap: 10px;
  }
  .statement :deep(.stats) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .statement :deep(.toolbar) {
    gap: 8px;
  }
  .statement :deep(.toolbar label) {
    flex-grow: 1;
    min-width: 0;
  }
  .statement :deep(.toolbar input) {
    width: 100%;
  }
  .statement :deep(button) {
    padding-inline: 10px;
  }
  .ticket-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
