<script setup>
import { ref } from 'vue'
import { withdrawalStatus } from '../api.js'
import { useAction } from '../action.js'
const props = defineProps({ client: Object, id: String })
const steps = ref(null)
const { busy, message, run } = useAction()
const source = { DRIVER: '提交申请', ADMIN: '财务审核', SAGA: '模拟渠道' }
const time = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  dateStyle: 'short',
  timeStyle: 'medium',
  hour12: false,
})
async function refresh() {
  steps.value = null
  steps.value = await props.client.finance(
    '/withdrawals/' + encodeURIComponent(props.id) + '/timeline',
  )
}
</script>
<template>
  <div class="actions">
    <button class="text" :disabled="busy" @click="run(refresh)">
      {{ busy ? '查询中…' : steps ? '刷新进度' : '查看提现进度' }}
    </button>
    <button v-if="steps" class="text" @click="steps = null">收起进度</button>
  </div>
  <ol v-if="steps?.length" aria-label="提现进度">
    <li v-for="step in steps" :key="step.toStatus">
      <b>{{ source[step.source] || step.source }} · {{ withdrawalStatus(step.toStatus) }}</b>
      <small>{{ time.format(new Date(step.createdAt)) }}（北京时间）</small>
    </li>
  </ol>
  <small v-if="steps?.length === 0">历史申请暂无审核轨迹，以提现记录为准。</small>
  <small v-if="message" role="alert" class="error">{{ message }}</small>
</template>
<style scoped>
.actions {
  margin: 0.5rem 0 0;
}
ol {
  list-style: none;
  padding-left: 0.5rem;
}
li {
  position: relative;
  border: 0;
  border-left: 2px solid var(--rh-line);
  padding: 0 0 0.75rem 1rem;
}
li::before {
  content: '';
  position: absolute;
  left: -0.35rem;
  top: 0.45rem;
  width: 0.55rem;
  height: 0.55rem;
  border-radius: 50%;
  background: var(--rh-text-4);
}
li:last-child::before {
  background: var(--rh-primary);
}
</style>
