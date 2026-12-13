<script setup>
import { computed, ref, watch } from 'vue'
import { channels, money, orderPath, statusLabel } from '../api.js'
import PaymentReceipt from './PaymentReceipt.vue'
import LineIcon from '../brand/LineIcon.vue'
const props = defineProps({
  client: { type: Object, required: true },
  orderId: [String, Number],
  defaultChannel: String,
})
const emit = defineEmits(['submitted'])
const channel = ref(props.defaultChannel || 'WECHAT'),
  outcome = ref('SUCCESS'),
  records = ref(null)
const intent = ref(null)
const busy = ref(false)
const error = ref('')
const original = computed(
  () => intent.value && records.value?.find((r) => r.originalAttempt),
)
const blocked = computed(() =>
  records.value?.some((r) => r.status !== 'FAILED'),
)
const canPay = computed(
  () => records.value && !blocked.value && !original.value,
)
const channelLocked = computed(
  () => busy.value || blocked.value || !!intent.value,
)
let generation = 0
watch(
  () => props.defaultChannel,
  (value) => {
    if (!intent.value && channels[value]) channel.value = value
  },
)
watch(
  () => [props.orderId, props.client],
  ([id], _, onCleanup) => {
    onCleanup(() => {
      generation++
    })
    records.value = null
    busy.value = false
    error.value = ''
    intent.value = null
    channel.value = props.defaultChannel || 'WECHAT'
    outcome.value = 'SUCCESS'
    if (!id) return
    run(async (current) => {
      intent.value = props.client.paymentIntent(id)
      if (intent.value) {
        channel.value = intent.value.channel
        outcome.value = intent.value.outcome
      }
      await lookup(current)
    })
  },
  { immediate: true },
)

// Editing the order number must invalidate even a late reply for the same number.
async function run(task) {
  if (busy.value) return
  const token = generation
  const current = () => token === generation
  busy.value = true
  error.value = ''
  try {
    await task(current)
  } catch (e) {
    if (current()) error.value = e.message
  } finally {
    if (current()) busy.value = false
  }
}

async function lookup(current) {
  const query = intent.value
    ? '?requestKey=' + encodeURIComponent(intent.value.requestKey)
    : ''
  records.value = null
  const rows = await props.client.finance(
    orderPath(props.orderId) + '/payment-attempts' + query,
  )
  if (!Array.isArray(rows)) throw new Error('支付记录暂不可用，请重新查询')
  if (current()) records.value = rows
}

async function pay(current) {
  if (!canPay.value) return
  const path = orderPath(props.orderId) + '/payments'
  const retry = !!intent.value
  intent.value = props.client.paymentIntent(props.orderId, {
    channel: channel.value,
    outcome: outcome.value,
  })
  try {
    const result = await props.client.finance(path, 'POST', intent.value)
    if (!current()) return
    if (!result?.id || !result.status) throw new Error('未收到支付回执')
    records.value = [{ ...result, originalAttempt: 1 }]
    emit('submitted', result)
  } catch (e) {
    if (!current()) return
    // A disconnected POST may already have been committed. No automatic resubmission.
    await lookup(current)
    if (!current()) return
    if (original.value) {
      emit('submitted', original.value)
    } else if (!blocked.value) {
      // A definite validation/business rejection on the first request permits corrections.
      if (!retry && [400, 403, 404, 409].includes(e.status)) clearIntent()
      error.value = e.message
    }
  }
}
function clearIntent() {
  props.client.newIntent(orderPath(props.orderId) + '/payments')
  intent.value = null
  outcome.value = 'SUCCESS'
}
</script>
<template>
  <section class="card payment-panel">
    <h2><LineIcon name="wallet" />支付订单</h2>
    <p v-if="!orderId" class="meta">输入订单编号后可查询支付记录。</p>
    <form @submit.prevent="run(pay)">
      <label
        >支付方式<select v-model="channel" :disabled="channelLocked">
          <option v-for="(label, key) in channels" :value="key" :key="key">
            {{ label }}
          </option>
        </select></label
      >
      <label
        >模拟渠道结果<select v-model="outcome" :disabled="channelLocked">
          <option value="SUCCESS">成功</option>
          <option value="FAILURE">失败</option>
          <option value="UNKNOWN">未知，等待核对</option>
        </select></label
      >
      <div class="actions">
        <button :disabled="busy || !canPay">
          {{
            busy ? '处理中…' : canPay && intent ? '重试原支付' : '确认支付'
          }}</button
        ><button
          class="secondary"
          type="button"
          :disabled="busy || !orderId"
          @click="run(lookup)"
        >
          查询支付记录
        </button>
      </div>
    </form>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="records && blocked" role="status" class="outcome" :class="{ paid: records.some(r => r.status === 'SUCCESS') }">
      {{
        records.some((r) => r.status === 'SUCCESS')
          ? '订单已支付，无需重复付款。'
          : '支付结果待核实，请稍后查询，勿重复付款。'
      }}
    </p>
    <p v-else-if="canPay && intent" role="status">
      暂未查到原支付，可稍后查询或使用相同参数重试原支付。
    </p>
    <ul v-if="records?.length">
      <li v-for="r in records" :key="r.id">
        <b>{{ statusLabel(r.status) }} · {{ money(r.amountFen) }}</b
        ><small>支付单 {{ r.id }}</small>
        <PaymentReceipt
          v-if="r.status === 'SUCCESS'"
          :client="client"
          :order-id="orderId"
          :payment-id="r.id"
        />
      </li>
    </ul>
    <p v-if="records?.length === 0">暂无支付记录</p>
    <button
      class="secondary"
      v-if="original?.status === 'FAILED' && !blocked"
      :disabled="busy"
      @click="clearIntent"
    >
      失败后开始新支付
    </button>
  </section>
</template>
<style scoped>
h2 { display: flex; align-items: center; gap: 8px; }
.actions button { flex: 1 1 116px; }
.outcome { padding: 12px; border-radius: 9px; color: var(--rh-warning); background: #fff5e4; }
.paid { color: var(--rh-success); background: #eaf5ef; }
li > small { margin-bottom: 10px; }
</style>
