<script setup lang="ts">
import { ref } from 'vue';
import { http, humanize, type OrderBrief } from '@rh/api';
import { toast } from '@rh/ui-mobile';
import { useWorkbench } from '../../stores/workbench';

const props = defineProps<{ order: OrderBrief }>();
const workbench = useWorkbench();
const mode = ref<'quoted' | 'billed' | null>(null);
const km = ref('');
const minutes = ref('');
const pending = ref(false);
const error = ref('');

async function open() {
  if (pending.value) return;
  pending.value = true;
  error.value = '';
  try {
    const { data } = await http.get(`/api/orders/${props.order.orderId}`);
    if (data.status !== 'FINISHED') {
      await workbench.refresh();
      return;
    }
    if (!data.bill_id && !data.quote_id) throw Error('缺少有效的报价或账单，请联系管理员核对。');
    mode.value = data.bill_id ? 'billed' : 'quoted';
  } catch (err) {
    error.value = humanize(err);
  } finally {
    pending.value = false;
  }
}

async function requestPayment() {
  if (!mode.value || pending.value) return;
  pending.value = true;
  error.value = '';
  const id = props.order.orderId;
  try {
    if (mode.value === 'quoted') {
      // 使用司机核对的实际里程与时长，避免把预估值当作实际行程。
      await http.post(`/api/pricing/orders/${id}/settle-and-request`, {
        distanceKm: Number(km.value), durationMinutes: Number(minutes.value),
      });
    } else {
      await http.post(`/api/orders/${id}/request-payment`);
    }
    mode.value = null;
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
    <button v-if="!mode" class="open" :disabled="pending" @click="open">核对行程并收款</button>
    <form v-else @submit.prevent="requestPayment">
      <p>{{ order.originAddress }} → {{ order.destAddress }}</p>
      <template v-if="mode === 'quoted'">
        <label>实际里程（公里）
          <input v-model="km" name="distanceKm" type="number" inputmode="decimal" min="0.01" max="1000" step="0.01" required />
        </label>
        <label>实际时长（分钟）
          <input v-model="minutes" name="durationMinutes" type="number" inputmode="decimal" min="0" max="10080" step="0.01" required />
        </label>
        <p class="muted">请核对实际行程。结算后里程和时长将无法更改。</p>
      </template>
      <p v-else>使用已结算的账单发起收款。</p>
      <div class="actions">
        <button type="button" :disabled="pending" @click="mode = null">稍后处理</button>
        <button type="submit" :disabled="pending">{{ pending ? '提交中…' : '确认并发起收款' }}</button>
      </div>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.settlement { margin-bottom: 14px; font-size: 14px; }
form { display: grid; gap: 12px; background: var(--rh-bg-page); border-radius: var(--rh-radius-m); padding: 14px; }
p { margin: 0; }
label, .actions { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
input { width: 42%; min-width: 0; border: 1px solid var(--rh-text-4); border-radius: 6px; padding: 8px; }
button { padding: 8px 0; }
button[type="submit"] { background: var(--rh-primary-press); color: white; padding: 10px 14px; border-radius: 8px; }
button:disabled { opacity: .6; }
.open, [role="alert"] { color: var(--rh-primary-press); }
</style>
