<script setup>
import { computed, ref, watch } from 'vue'
import { money, orderPath, parseFen, statusLabel } from '../api.js'
import { useAction } from '../action.js'
const props = defineProps({
  client: { type: Object, required: true },
  orderId: [String, Number],
})
const emit = defineEmits(['submitted'])
const amount = ref(''),
  reason = ref(''),
  password = ref(''),
  records = ref(null)
const { busy, failed, message, run } = useAction()
const quota = ref(null)
const quotaError = ref('')
const submitted = ref(false)
const exceeds = computed(() => {
  if (!quota.value || !amount.value) return false
  try {
    return parseFen(amount.value) > quota.value.remainingFen
  } catch {
    return false // The form reports precision and format errors on submit.
  }
})
let readVersion = 0
async function refreshQuota() {
  const version = ++readVersion
  quota.value = null
  quotaError.value = ''
  try {
    const totals = await props.client.finance(
      orderPath(props.orderId) + '/refund-quota',
    )
    if (readVersion === version) quota.value = totals
  } catch (e) {
    if (readVersion === version) quotaError.value = e.message
  }
}
watch(
  () => props.orderId,
  (order, _, onCleanup) => {
    onCleanup(() => {
      readVersion++
    })
    quota.value = null
    quotaError.value = ''
    records.value = null
    submitted.value = false
    message.value = ''
    password.value = ''
    reason.value = ''
    amount.value = ''
    if (order) refreshQuota()
  },
  { immediate: true },
)
const path = () => orderPath(props.orderId) + '/refunds'
async function load() {
  const id = props.orderId
  const [rows] = await Promise.all([
    props.client.finance(path()),
    refreshQuota(),
  ])
  if (id === props.orderId) records.value = rows
}
async function submit() {
  if (submitted.value) return
  const id = props.orderId
  try {
    if (!quota.value) throw new Error('请先查询退款额度')
    if (exceeds.value) throw new Error('超过剩余可退金额')
    const route = path()
    const result = await props.client.finance(route, 'POST', {
      amountFen: parseFen(amount.value),
      reason: reason.value.trim(),
      password: password.value,
      requestKey: props.client.requestKey(route),
    })
    if (id !== props.orderId) return
    submitted.value = true
    records.value = [
      result,
      ...(records.value || []).filter((row) => row.id !== result.id),
    ]
    emit('submitted', result)
  } finally {
    password.value = ''
    if (id === props.orderId) await refreshQuota()
  }
}
function next() {
  props.client.newIntent(path())
  submitted.value = false
  amount.value = ''
  reason.value = ''
  message.value = '可填写下一笔退款'
}
async function resolve(id, approved) {
  if (!password.value) throw new Error('请先填写二次验证密码')
  try {
    await props.client.finance(
      '/refunds/' + encodeURIComponent(id) + '/resolve',
      'POST',
      { approved, password: password.value },
    )
    await load()
  } finally {
    password.value = ''
  }
}
</script>
<template>
  <section class="card">
    <h2>订单退款</h2>
    <div v-if="quota" class="stats" aria-label="退款额度">
      <div>
        实付<strong>{{ money(quota.paidFen) }}</strong>
      </div>
      <div>
        已退款<strong>{{ money(quota.refundedFen) }}</strong>
      </div>
      <div>
        处理中<strong>{{ money(quota.processingFen) }}</strong>
      </div>
      <div>
        剩余可退<strong>{{ money(quota.remainingFen) }}</strong>
      </div>
    </div>
    <p v-if="quotaError" class="error" role="alert">
      {{ quotaError }}，请重新查询退款。
    </p>
    <p v-if="quota && !quota.paidFen">暂无成功支付，无法退款。</p>
    <form @submit.prevent="run(submit)">
      <label
        >退款金额（元）<input
          v-model="amount"
          :disabled="submitted || busy"
          inputmode="decimal"
          required
      /></label>
      <small v-if="!submitted && exceeds" class="error">超过剩余可退金额</small>
      <label
        >退款原因<input
          v-model="reason"
          :disabled="submitted || busy"
          required
          maxlength="200"
      /></label>
      <label
        >二次验证密码<input
          v-model="password"
          type="password"
          autocomplete="current-password"
          required
      /></label>
      <div class="actions">
        <button
          :disabled="busy || submitted || !quota?.remainingFen || exceeds"
        >
          提交退款申请</button
        ><button
          type="button"
          class="secondary"
          @click="run(load)"
          :disabled="busy || !orderId"
        >
          查询退款
        </button>
      </div>
    </form>
    <p role="status" :class="{ error: failed }">{{ message }}</p>
    <p v-if="records?.length === 0">暂无退款记录</p>
    <ul v-if="records?.length">
      <li v-for="r in records" :key="r.id">
        <b>{{ money(r.amountFen) }} · {{ statusLabel(r.status) }}</b
        ><small>退款单 {{ r.id }}</small>
        <div v-if="r.status === 'PROCESSING'" class="actions">
          <button :disabled="busy" @click="run(() => resolve(r.id, true))">
            确认模拟渠道成功</button
          ><button
            class="secondary"
            :disabled="busy"
            @click="run(() => resolve(r.id, false))"
          >
            登记渠道失败
          </button>
        </div>
      </li>
    </ul>
    <button
      class="secondary"
      v-if="records?.length"
      :disabled="busy || !quota?.remainingFen"
      @click="next"
    >
      开始另一笔退款
    </button>
  </section>
</template>

<style scoped>
.stats {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  background: var(--rh-bg-page);
  padding: 1rem;
  font-size: 0.875rem;
}
.stats > div:last-child strong { color: var(--rh-primary-press); }
.stats strong {
  font-size: 1.125rem;
}
</style>
