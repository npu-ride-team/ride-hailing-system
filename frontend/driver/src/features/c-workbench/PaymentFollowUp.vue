<script setup lang="ts">
import { onMounted, ref, watch } from 'vue';
import { http, humanize } from '@rh/api';
import { toast } from '@rh/ui-mobile';
import { useWorkbench } from '../../stores/workbench';

const props = defineProps<{ orderId: string }>();
const workbench = useWorkbench();
let revision = 0;
const pending = ref(false);
const details = ref<{
  payment_status?: string;
  bill_id?: string;
  amount?: number;
  actual_km?: number;
  actual_minutes?: number;
}>();
const error = ref('');

async function load() {
  const version = ++revision;
  try {
    const { data } = await http.get('/api/orders/' + props.orderId);
    if (version !== revision) return;
    details.value = data;
    error.value = '';
  } catch (e) {
    if (version !== revision) return;
    details.value = undefined;
    error.value = humanize(e);
  }
}

async function followUp() {
  if (pending.value || !details.value) return;
  pending.value = true;
  try {
    await http.post('/api/orders/' + props.orderId + '/remind-payment');
    toast('已提醒乘客支付', 'success');
    await workbench.refresh();
  } catch (e) {
    toast(humanize(e));
    await load();
  } finally {
    pending.value = false;
  }
}

onMounted(load);
watch(() => workbench.backgroundOrders, load);
</script>

<template>
  <div class="payment-follow-up">
    <span v-if="error" role="alert">{{ error }}</span>
    <template v-else-if="details">
      <span v-if="!details.bill_id">缺少实际账单，请联系管理员核对。</span>
      <template v-else>
        <span class="bill-line"
          >本次行程 <strong data-actual-fare>¥{{ Number(details.amount || 0).toFixed(2) }}</strong>
          <template v-if="details.actual_km != null"
            >　{{ Number(details.actual_km).toFixed(2) }} 公里　{{
              Number(details.actual_minutes || 0).toFixed(2)
            }}
            分钟</template
          ></span
        >
        <a :href="'/journey.html?id=' + orderId">查看计费依据与反馈问题</a>
        <span v-if="['UNKNOWN', 'PENDING'].includes(details.payment_status || '')">支付结果待核对，请勿重复催付。</span>
        <span v-else-if="details.payment_status === 'SUCCESS'">乘客已支付，请在钱包核对到账。</span>
        <template v-else>
          <span v-if="details.payment_status === 'FAILED'">支付未成功，乘客可重试。</span>
          <button type="button" :disabled="pending" @click="followUp">提醒支付</button>
        </template>
      </template>
    </template>
  </div>
</template>

<style scoped>
.payment-follow-up {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
}
.bill-line {
  flex-basis: 100%;
}
.payment-follow-up a {
  color: var(--rh-primary-press);
}
.payment-follow-up button {
  background: #fff4ed;
  color: #ad3829;
  border-radius: 10px;
  padding: 9px 14px;
}
</style>
