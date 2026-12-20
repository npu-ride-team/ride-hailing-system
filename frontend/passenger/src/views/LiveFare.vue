<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import { http } from '@rh/api';
const props=defineProps<{id:number}>();
type Reading={amount:number; distanceKm:number; durationMinutes:number; ruleVersion:number};
const reading=ref<Reading>();
const failed=ref(false);
async function update() {
  const id=props.id;
  if(document.hidden) return;
  try {
    const {data}=await http.get<Reading>('/api/orders/'+id+'/meter',
      {headers:{Authorization:'Bearer '+sessionStorage.getItem('ride.token')}});
    if(id===props.id){reading.value=data;failed.value=false;}
  } catch {if(id===props.id)failed.value=true;}
}
watch(()=>props.id,()=>{reading.value=undefined;void update();},{immediate:true});
const timer=setInterval(update,5000);
onUnmounted(()=>clearInterval(timer));
</script>
<template>
  <p class="live-fare" aria-live="polite">
    <template v-if="failed">计费同步中断，正在重试。最终金额以账单为准。</template>
    <template v-else-if="reading">
      <strong>累计 ¥{{ Number(reading.amount).toFixed(2) }}</strong>
      · {{ reading.distanceKm }} 公里 · {{ reading.durationMinutes }} 分钟 · 规则 V{{ reading.ruleVersion }}
    </template>
    <template v-else>正在获取计费记录…</template>
  </p>
</template>
<style scoped>.live-fare{margin:8px 0;color:#973e2d;font-size:13px}</style>
