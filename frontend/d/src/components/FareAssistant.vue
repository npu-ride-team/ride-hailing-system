<script setup>
import { ref } from 'vue';
import { orderPath } from '../api.js';
import { useAction } from '../action.js';
const props = defineProps({ client: Object, order: String });
const question = ref('为什么实际车费和预估不一样？');
const reply = ref(null);
const { run, busy, failed, message } = useAction();
async function ask() {
  reply.value = null;
  reply.value = await props.client.price(orderPath(props.order) + '/assistant', 'POST', {
    question: question.value.trim(),
  });
}
</script>
<template>
  <details class="assistant">
    <summary>账单助手</summary>
    <form @submit.prevent="run(ask)">
      <label>关于这一单的问题<input required v-model.trim="question" maxlength="200" /></label>
      <button :disabled="busy || !question">解释费用</button>
    </form>
    <div aria-live="polite">
      <p v-if="failed" role="alert">{{ message }}</p>
      <p v-if="reply">{{ reply.answer }}</p>
      <small v-if="reply?.citation">
        {{ reply.citation.city }}　{{ reply.citation.vehicle }}　规则第 {{ reply.citation.version }} 版 <br />报价
        {{ reply.citation.quoteId }}<br />账单 {{ reply.citation.billId }}
      </small>
    </div>
  </details>
</template>
<style scoped>
.assistant {
  margin-top: 1rem;
  overflow-wrap: anywhere;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
</style>
