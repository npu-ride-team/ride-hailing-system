<script setup lang="ts">
import { displayStop } from '@rh/tokens';
import { ref } from 'vue';
import { http, humanize, type OrderBrief } from '@rh/api';
import { toast } from '@rh/ui-mobile';
import { useWorkbench } from '../../stores/workbench';

const props = defineProps<{ order: OrderBrief }>();
const workbench = useWorkbench();
const bill = ref<{ actual_km: number; actual_minutes: number; amount: number } | null>(null);
const pending = ref(false);
const error = ref('');
const needsRecovery = ref(false);

async function open(recover = false) {
  if (pending.value) return;
  pending.value = true;
  error.value = '';
  try {
    const url = `/api/orders/${props.order.orderId}`;
    if (recover) await http.post(url + '/meter/recover');
    const { data } = await http.get(url);
    if (data.status !== 'FINISHED') {
      await workbench.refresh();
      return;
    }
    needsRecovery.value = Boolean(data.quote_id && !data.bill_id);
    if (needsRecovery.value) return;
    if (!data.bill_id) throw Error('缺少行程账单，请联系管理员核对。');
    bill.value = data;
  } catch (err) {
    error.value = humanize(err);
  } finally {
    pending.value = false;
  }
}

async function requestPayment() {
  if (!bill.value || pending.value) return;
  pending.value = true;
  error.value = '';
  const id = props.order.orderId;
  try {
    await http.post(`/api/orders/${id}/request-payment`);
    bill.value = null;
    toast('已发起收款，等待乘客支付', 'success');
  } catch (err) {
    error.value = humanize(err);
  } finally {
    await workbench.refresh();
    pending.value = false;
  }
}
</script>

<template>
  <section class="settlement">
    <template v-if="needsRecovery">
      <p>历史订单尚未结算，可按原上下车时间和行程轨迹恢复账单。</p>
      <button class="open" :disabled="pending" @click="open(true)">按原行程恢复账单</button>
    </template>
    <button v-else-if="!bill" class="open" :disabled="pending" @click="open()">核对行程并收款</button>
    <form v-else @submit.prevent="requestPayment">
      <p>{{ displayStop(order.originAddress) }} → {{ displayStop(order.destAddress) }}</p>
      <p>实际里程 {{ bill.actual_km.toFixed(2) }} 公里　{{ bill.actual_minutes.toFixed(2) }} 分钟</p>
      <p
        >本次应收 <strong data-actual-fare>¥{{ bill.amount.toFixed(2) }}</strong></p
      >
      <a :href="'/journey.html?id=' + order.orderId">查看计费依据与反馈问题</a>
      <div class="actions">
        <button type="button" :disabled="pending" @click="bill = null">稍后处理</button>
        <button type="submit" :disabled="pending">{{ pending ? '提交中…' : '确认并发起收款' }}</button>
      </div>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.settlement {
  margin-bottom: 14px;
  font-size: 14px;
}
form {
  display: grid;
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
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
button {
  padding: 8px 0;
}
button[type='submit'] {
  background: var(--rh-primary-press);
  color: white;
  padding: 10px 14px;
  border-radius: 8px;
}
button:disabled {
  opacity: 0.6;
}
.open,
[role='alert'] {
  color: var(--rh-primary-press);
}
</style>
