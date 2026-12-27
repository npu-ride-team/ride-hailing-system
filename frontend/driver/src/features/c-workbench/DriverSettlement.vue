<script setup lang="ts">
import { displayStop } from '@rh/tokens';
import { onBeforeUnmount, ref, watch } from 'vue';
import { ApiError, http, humanize, type OrderBrief } from '@rh/api';
import { toast } from '@rh/ui-mobile';
import { useWorkbench } from '../../stores/workbench';

const props = defineProps<{ order: OrderBrief }>();
const workbench = useWorkbench();
type View =
  | { kind: 'open' | 'recover' }
  | { kind: 'check' | 'settled'; message: string }
  | { kind: 'bill'; km: number; minutes: number; amount: number };
const view = ref<View>({ kind: 'open' });
const pending = ref(false);
let revision = 0;
let latestVersion = props.order.version;
let settled = false;

watch(
  [() => props.order.orderId, () => props.order.version, () => props.order.status],
  ([id, version], [oldId]) => {
    ++revision;
    pending.value = false;
    if (id !== oldId) settled = false;
    latestVersion = id !== oldId ? version : Math.max(latestVersion, version);
    view.value = id !== oldId ? { kind: 'open' } : { kind: 'check', message: '订单已更新，请重新核对。' };
  },
  { flush: 'sync' },
);
onBeforeUnmount(() => ++revision);

function validKey(value: unknown) {
  return typeof value === 'string'
    ? value.trim().length > 0
    : typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function measurement(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0;
}

function readBill(data: Record<string, unknown>): View {
  if (data.status === 'PAYMENT_REQUESTED') return { kind: 'settled', message: '已发起收款，等待乘客支付。' };
  if (data.status === 'PAID') return { kind: 'settled', message: '乘客已支付，请在钱包核对到账。' };
  if (data.status === 'CANCELLED') return { kind: 'settled', message: '订单已取消，无需收款。' };
  if (settled || data.status !== 'FINISHED' || (data.payment_status && data.payment_status !== 'FAILED')) {
    throw Error('当前订单状态不适合发起收款，请核对支付记录。');
  }
  if (data.bill_id == null && validKey(data.quote_id)) return { kind: 'recover' };
  const { amount, actual_km: km, actual_minutes: minutes } = data;
  if (
    !validKey(data.bill_id) ||
    !measurement(amount) ||
    amount === 0 ||
    !Number.isSafeInteger(Math.round(amount * 100)) ||
    Math.round(amount * 100) / 100 !== amount ||
    !measurement(km) ||
    !measurement(minutes)
  ) {
    throw Error('实际账单、里程或时长不完整，暂不能收款。若仍无法读取，请联系管理员。');
  }
  return { kind: 'bill', km, minutes, amount };
}

async function refreshList(turn: number) {
  try {
    await workbench.refreshBackground();
  } catch {
    if (turn === revision && view.value.kind === 'settled') {
      view.value.message += '收款列表更新失败，请重新核对。';
    }
  }
}

async function run(action: 'read' | 'recover' | 'pay') {
  if (pending.value || props.order.status !== 6) return;
  if (action === 'pay' && view.value.kind !== 'bill') return;
  if (action === 'recover' && view.value.kind !== 'recover') return;
  const id = props.order.orderId;
  const url = '/api/orders/' + id;
  const turn = ++revision;
  pending.value = true;
  let recovered = false;
  try {
    if (action === 'recover') {
      // 恢复接口只返回计量读数，必须读取本单的最终账单才能收款。
      await http.post(url + '/meter/recover');
      if (turn !== revision) return;
      recovered = true;
    }
    const { data } =
      action === 'pay'
        ? await http.post<Record<string, unknown>>(url + '/request-payment')
        : await http.get<Record<string, unknown>>(url, { headers: { 'Cache-Control': 'no-store' } });
    if (turn !== revision) return;
    if (!validKey(data?.id) || String(data.id) !== id) throw Error('收到的订单信息不匹配，请重新核对。');
    if (data.version != null) {
      if (!measurement(data.version) || !Number.isSafeInteger(data.version) || data.version < latestVersion)
        throw Error('订单信息已过期，请重新核对。');
      latestVersion = data.version;
    }
    if (action === 'pay' && data.status !== 'PAYMENT_REQUESTED' && data.status !== 'PAID') {
      throw Error('没有收到收款确认。');
    }
    const next = readBill(data);
    if (recovered && next.kind === 'recover') throw Error('暂未读到恢复后的账单。');
    view.value = next;
    if (next.kind === 'settled') {
      settled = true;
      if (action === 'pay') toast(next.message, 'success');
      void refreshList(turn);
    }
  } catch (err) {
    if (turn !== revision) return;
    const operation = action === 'recover' ? '账单恢复' : '收款';
    const rejected = err instanceof ApiError && err.httpStatus >= 400 && err.httpStatus < 500;
    let message = humanize(err);
    if (recovered) message = '恢复请求已提交，暂未读到账单。' + message;
    else if (action !== 'read' && !rejected) message = operation + '结果待核对，请勿重复提交。';
    view.value = { kind: 'check', message };
  } finally {
    if (turn === revision) pending.value = false;
  }
}
</script>

<template>
  <section class="settlement" :aria-busy="pending">
    <template v-if="view.kind === 'recover'">
      <p>历史订单尚未结算，可按原上下车时间和行程轨迹恢复账单。</p>
      <button type="button" class="open" :disabled="pending" @click="run('recover')">
        {{ pending ? '正在恢复并核对…' : '按原行程恢复账单' }}
      </button>
    </template>
    <button v-else-if="view.kind === 'open'" type="button" class="open" :disabled="pending" @click="run('read')">
      {{ pending ? '正在读取账单…' : '核对行程并收款' }}
    </button>
    <template v-else-if="view.kind === 'check' || view.kind === 'settled'">
      <p data-settlement-status :role="view.kind === 'check' ? 'alert' : 'status'">{{ view.message }}</p>
      <button type="button" data-settlement-check class="open" :disabled="pending" @click="run('read')">
        {{ pending ? '正在核对…' : '核对处理结果' }}
      </button>
    </template>
    <form v-else-if="view.kind === 'bill'" @submit.prevent="run('pay')">
      <p>{{ displayStop(order.originAddress) }} → {{ displayStop(order.destAddress) }}</p>
      <p>实际里程 {{ view.km.toFixed(2) }} 公里　{{ view.minutes.toFixed(2) }} 分钟</p>
      <p>
        本次应收 <strong data-actual-fare>¥{{ view.amount.toFixed(2) }}</strong>
      </p>
      <a :href="'/journey.html?id=' + order.orderId">查看计费依据与反馈问题</a>
      <div class="actions">
        <button type="button" :disabled="pending" @click="view = { kind: 'open' }">稍后处理</button>
        <button type="submit" :disabled="pending">{{ pending ? '提交中…' : '确认并发起收款' }}</button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.settlement {
  min-width: 0;
  overflow-wrap: anywhere;
  line-height: 1.55;
  font-size: 14px;
}
form {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  background: var(--rh-bg-page);
  border-radius: var(--rh-radius-m);
  padding: 14px;
}
p {
  margin: 0;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
button {
  min-height: 44px;
  padding: 8px 0;
}
strong {
  font-size: 20px;
  font-variant-numeric: tabular-nums;
}
button[type='submit'] {
  flex: 1 1 145px;
  background: var(--rh-primary-press);
  color: white;
  padding: 10px 14px;
  border-radius: 8px;
}
button:disabled {
  opacity: 0.6;
}
.open {
  color: var(--rh-primary-press);
  font-weight: 600;
}
[role='alert'] {
  color: var(--rh-danger);
}
[role='status'] {
  color: var(--rh-success);
}
</style>
