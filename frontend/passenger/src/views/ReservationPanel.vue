<script setup lang="ts">
import { computed } from 'vue';
import { displayStop } from '@rh/tokens';
import { historyUrl, vehicleNames } from '../useBooking';
import { beijingTime, type Reservation } from '../useReservations';

const props = defineProps<{
  rows: Reservation[];
  error: string;
  busy: boolean;
  loading: boolean;
  needsCheck: boolean;
  noMatch: boolean;
}>();
defineEmits<{ refresh: []; cancel: [key: string]; check: []; back: [] }>();
const names = { PENDING: '待发单', SENT: '已发单', FAILED: '发单失败', CANCELLED: '已取消' };
const lead = computed(() => props.rows.find((r) => r.state === 'PENDING') ?? props.rows[0]);
const history = computed(() => props.rows.filter((r) => r.quote_id !== lead.value?.quote_id));
const time = (row: Reservation) => beijingTime(row.due_ms).replace('T', ' ');
</script>

<template>
  <section id="reservation-panel" aria-label="我的预约" :aria-busy="busy">
    <header>
      <strong>我的预约</strong>
      <span v-if="needsCheck" class="badge warning">待核对</span>
      <span v-else-if="lead" class="badge" :class="lead.state">{{ names[lead.state] }}</span>
      <button v-if="!needsCheck" type="button" :disabled="busy || loading" @click="$emit('refresh')">
        {{ loading ? '更新中…' : error ? '重新加载' : '刷新' }}
      </button>
    </header>
    <div v-if="error" role="alert" class="warning">{{ error }}</div>
    <div v-if="needsCheck" class="actions">
      <button id="check-reservation" type="button" :disabled="busy" @click="$emit('check')">{{
        busy ? '核对中…' : '核对结果'
      }}</button>
      <button v-if="noMatch" type="button" :disabled="busy" @click="$emit('back')">返回预约列表</button>
    </div>
    <template v-if="lead && (!needsCheck || lead.state === 'PENDING')">
      <div class="when"
        ><strong>{{ time(lead) }}</strong> 北京时间</div
      >
      <div class="route">{{ displayStop(lead.origin_name) }} → {{ displayStop(lead.destination_name) }}</div>
      <div class="meta">
        <span>{{ vehicleNames[lead.vehicle] || lead.vehicle }}</span>
        <span v-if="lead.ceiling_amount != null">原预估 ¥{{ Number(lead.ceiling_amount).toFixed(2) }}</span>
        <span v-if="lead.use_pin">需乘车码</span>
      </div>
      <div v-if="!needsCheck && lead.state === 'PENDING'" class="actions">
        <span>按时发单，开始匹配司机</span>
        <button id="cancel-reservation" type="button" :disabled="busy" @click="$emit('cancel', lead.quote_id)"
          >取消预约</button
        >
      </div>
      <a v-else-if="lead.state === 'SENT' && lead.order_id" :href="historyUrl(lead.order_id)"
        >查看订单 #{{ lead.order_id }}</a
      >
      <div v-else-if="lead.state === 'FAILED'" class="warning">预约未发单，请检查行程后重新预估。</div>
      <details v-if="history.length">
        <summary>其他预约记录（{{ history.length }}）</summary>
        <article v-for="row in history" :key="row.quote_id">
          <div class="meta"
            ><time>{{ time(row) }}</time
            ><b>{{ names[row.state] }}</b></div
          >
          <div>{{ displayStop(row.origin_name) }} → {{ displayStop(row.destination_name) }}</div>
          <a v-if="row.state === 'SENT' && row.order_id" :href="historyUrl(row.order_id)"
            >查看订单 #{{ row.order_id }}</a
          >
        </article>
      </details>
    </template>
  </section>
</template>

<style scoped>
#reservation-panel {
  scroll-margin-top: calc(var(--ride-nav-height, 70px) + 12px);
  border: 1px solid var(--rh-line);
  border-radius: 14px;
  padding: 10px 14px 13px;
  background: #faf9f6;
  font-size: 13px;
  color: var(--rh-text-2);
  line-height: 1.6;
  overflow-wrap: anywhere;
  display: grid;
  gap: 5px;
}
header,
.actions,
.meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 10px;
}
strong,
.route {
  color: var(--rh-text-1);
  font-size: 15px;
  font-weight: 650;
}
.when strong {
  font-size: 17px;
  margin-right: 4px;
  font-variant-numeric: tabular-nums;
}
.badge {
  padding: 2px 9px;
  border-radius: 20px;
  background: #eae9e5;
  font-weight: 600;
}
.PENDING,
.SENT {
  color: #096550;
  background: #daf1e7;
}
.warning,
.FAILED {
  color: #9c341e;
}
.badge.warning,
.FAILED {
  background: #ffe6de;
}
button,
summary,
a {
  color: #92311e;
  font-weight: 600;
  cursor: pointer;
}
button {
  padding: 4px 0;
  min-height: 34px;
}
header button,
#cancel-reservation {
  margin-left: auto;
}
#cancel-reservation,
#check-reservation {
  border: 1px solid #dca798;
  border-radius: 9px;
  padding: 6px 12px;
  background: white;
}
#check-reservation {
  background: #a53720;
  color: white;
  border-color: transparent;
}
button:disabled {
  cursor: wait;
  opacity: 0.6;
}
details,
article {
  margin-top: 4px;
  border-top: 1px solid var(--rh-line);
  padding-top: 9px;
}
article {
  padding-bottom: 5px;
}
</style>
