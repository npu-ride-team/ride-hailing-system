<script setup>
import { computed, ref } from 'vue'
import { channels, money, orderPath } from '../api.js'
import { useAction } from '../action.js'
import { saveCsv } from '../financeFiles.js'

const props = defineProps({
  client: { type: Object, required: true },
  orderId: [String, Number],
  paymentId: { type: String, required: true },
})
const receipt = ref(null)
const { busy, failed, message, run } = useAction()
async function open() {
  const path =
    orderPath(props.orderId) +
    '/payments/' +
    encodeURIComponent(props.paymentId)
  const result = await props.client.finance(path + '/receipt')
  if (
    result?.status !== 'SUCCESS' ||
    result.id !== props.paymentId ||
    String(result.orderId) !== String(props.orderId)
  )
    throw new Error('暂无对应的支付凭证')
  receipt.value = result
}
const rows = computed(() => {
  const r = receipt.value
  return [
    ['订单号', String(r.orderId)],
    ['支付单号', r.id],
    ['结算单号', r.billId],
    [
      '入账时间（上海）',
      new Date(r.paidAt).toLocaleString('zh-CN', {
        timeZone: 'Asia/Shanghai',
        hour12: false,
      }),
    ],
    ['支付方式', channels[r.channel]],
    ['支付状态', '成功'],
    ['实付金额（元）', (r.amountFen / 100).toFixed(2)],
  ]
})
function download() {
  saveCsv(
    [['模拟支付凭证', '仅用于课程演示'], ...rows.value],
    '支付凭证-' + props.paymentId,
  )
}
</script>
<template>
  <button v-if="!receipt" class="secondary" :disabled="busy" @click="run(open)">
    查看支付凭证
  </button>
  <p v-if="failed" class="error" role="alert">{{ message }}</p>
  <article v-if="receipt">
    <h3>模拟支付凭证 · {{ money(receipt.amountFen) }}</h3>
    <dl>
      <div v-for="[field, value] in rows" :key="field">
        <dt>{{ field }}</dt><dd>{{ value }}</dd>
      </div>
    </dl>
    <button @click="download">下载支付凭证 CSV</button>
  </article>
</template>
<style scoped>
article { background: var(--rh-bg-page); padding: 18px; border-radius: 12px; }
h3 { margin-top: 0; }
dl { padding: 12px 0; border-block: 1px dashed #c9c8c2; }
dl div {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 12px;
  font-size: 13px;
  padding: 4px 0;
}
dt { color: var(--rh-text-2); }
dd { text-align: right; }
</style>
