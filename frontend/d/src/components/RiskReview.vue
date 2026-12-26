<script setup>
import { ref } from 'vue';
import { money } from '../api.js';
import { useAction } from '../action.js';
const props = defineProps({ client: Object });
const { busy, failed, message, run } = useAction();
const data = ref(null);
async function inspect() {
  data.value = null;
  data.value = await props.client.finance('/risk-analysis');
}
</script>
<template>
  <details>
    <summary>资金异常分析</summary>
    <p>分析最近 24 小时的退款、提现和对账差异。结果仅供人工复核。</p>
    <button :disabled="busy" @click="run(inspect)">分析最近记录</button>
    <p v-if="failed" role="alert">{{ message }}</p>
    <div v-if="data" aria-live="polite">
      <p>抽取 {{ data.sampled }} 笔申请，逐笔差异 {{ data.differences }} 项。</p>
      <p v-if="!data.alerts.length">本次样本未发现异常信号</p>
      <ul v-else>
        <li v-for="(a, index) in data.alerts" :key="index">
          <b>{{ a.title }}</b
          >　{{ money(a.amountFen) }}<br />
          {{ a.referenceId }}<br />{{ a.reason }}<br />{{ a.suggestion }}
        </li>
      </ul>
      <small>每类最多读取最近 1,000 笔，展示前 100 条提示。金额以业务单据为准。</small>
    </div>
  </details>
</template>
<style scoped>
details {
  margin-bottom: 1rem;
  overflow-wrap: anywhere;
  padding: 14px;
  background: var(--rh-bg-page);
  border-radius: 9px;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
</style>
