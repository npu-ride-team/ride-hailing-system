<script setup>
import { ref, watch } from 'vue'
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
watch(
  () => props.orderId,
  () => {
    records.value = null
    message.value = ''
    password.value = ''
    reason.value = ''
    amount.value = ''
  },
)
const path = () => orderPath(props.orderId) + '/refunds'
async function load() {
  const id = props.orderId
  const rows = await props.client.finance(path())
  if (id === props.orderId) records.value = rows
}
async function submit() {
  const id = props.orderId
  try {
    const route = path()
    const result = await props.client.finance(route, 'POST', {
      amountFen: parseFen(amount.value),
      reason: reason.value.trim(),
      password: password.value,
      requestKey: props.client.requestKey(route),
    })
    if (id === props.orderId) records.value = [result]
    emit('submitted', result)
  } finally {
    password.value = ''
  }
}
function next() {
  props.client.newIntent(path())
  amount.value = ''
  reason.value = ''
  records.value = null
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
    <form @submit.prevent="run(submit)">
      <label
        >退款金额（元）<input v-model="amount" inputmode="decimal" required
      /></label>
      <label>退款原因<input v-model="reason" required maxlength="200" /></label>
      <label
        >二次验证密码<input
          v-model="password"
          type="password"
          autocomplete="current-password"
          required
      /></label>
      <div class="actions">
        <button :disabled="busy || !orderId">提交退款申请</button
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
      :disabled="busy"
      @click="next"
    >
      开始另一笔退款
    </button>
  </section>
</template>
