<script setup>
import { ref, watch } from 'vue'
import { channels, money, orderPath, statusLabel } from '../api.js'
import { useAction } from '../action.js'
const props = defineProps({
  client: { type: Object, required: true },
  orderId: [String, Number],
  defaultChannel: String,
})
const emit = defineEmits(['submitted'])
const channel = ref(props.defaultChannel || 'WECHAT'),
  outcome = ref('SUCCESS'),
  records = ref(null)
const { busy, failed, message, run } = useAction()
watch(
  () => props.defaultChannel,
  (value) => {
    if (value && channels[value]) channel.value = value
  },
)
watch(
  () => props.orderId,
  () => {
    records.value = null
    message.value = ''
  },
)
function load() {
  const id = props.orderId
  return run(async () => {
    const rows = await props.client.finance(orderPath(id) + '/payments')
    if (id === props.orderId) records.value = rows
  })
}
async function pay() {
  const id = props.orderId
  await run(async () => {
    const path = orderPath(id) + '/payments'
    const result = await props.client.finance(path, 'POST', {
      channel: channel.value,
      outcome: outcome.value,
      requestKey: props.client.requestKey(path),
    })
    if (props.orderId === id) records.value = [result]
    emit('submitted', result)
  })
}
function retryAfterFailure() {
  const path = orderPath(props.orderId) + '/payments'
  props.client.newIntent(path)
  records.value = null
  message.value = '可提交新一笔支付'
}
</script>
<template>
  <section class="card">
    <h2>支付订单</h2>
    <form @submit.prevent="pay">
      <label
        >支付方式<select v-model="channel">
          <option v-for="(label, key) in channels" :value="key" :key="key">
            {{ label }}
          </option>
        </select></label
      >
      <label
        >模拟渠道结果<select v-model="outcome">
          <option value="SUCCESS">成功</option>
          <option value="FAILURE">失败</option>
          <option value="UNKNOWN">未知，等待核对</option>
        </select></label
      >
      <div class="actions">
        <button :disabled="busy || !orderId">
          {{ busy ? '处理中…' : '确认支付' }}</button
        ><button
          class="secondary"
          type="button"
          :disabled="busy || !orderId"
          @click="load"
        >
          查询支付记录
        </button>
      </div>
    </form>
    <p role="status" :class="{ error: failed }">{{ message }}</p>
    <ul v-if="records?.length">
      <li v-for="r in records" :key="r.id">
        <b>{{ statusLabel(r.status) }} · {{ money(r.amountFen) }}</b
        ><small>支付单 {{ r.id }}</small>
      </li>
    </ul>
    <p v-if="records?.length === 0">暂无支付记录</p>
    <button
      class="secondary"
      v-if="records?.length && records.every((r) => r.status === 'FAILED')"
      @click="retryAfterFailure"
    >
      失败后开始新支付
    </button>
  </section>
</template>
