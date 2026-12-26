<script setup>
import { useAction } from '../action.js';
import { download, fareRows, saveCsv, tripRows } from '../financeFiles.js';
import { itinerary } from '../itinerary.js';

const props = defineProps({ explanation: { type: Object, required: true } });
const { run, busy, message } = useAction();
async function pdf() {
  const data = props.explanation;
  const blob = await itinerary(data);
  if (props.explanation === data) download(blob, '行程单-' + data.bill.orderId + '.pdf');
}
function bill() {
  const data = props.explanation;
  saveCsv([...tripRows(data), [], ...fareRows(data)], '账单-' + data.bill.orderId);
}
</script>
<template>
  <div class="actions">
    <button :disabled="busy" @click="run(pdf)">下载电子行程单 PDF</button>
    <button class="secondary" :disabled="busy" @click="run(bill)">下载账单 CSV</button>
  </div>
  <p v-if="busy || message" role="status" :class="{ error: message }">
    {{ busy ? '正在生成…' : message }}
  </p>
</template>
