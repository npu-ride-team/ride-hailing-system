<script setup lang="ts">
import { ref, watch } from 'vue';
import { RhIcon } from '@rh/ui-mobile';
import { usePosition } from '../../stores/position';
import { useWorkbench } from '../../stores/workbench';

const workbench = useWorkbench();
const position = usePosition();
const emit = defineEmits<{ update: [] }>();
const reported = ref(false);

watch([() => workbench.phase, () => workbench.order?.orderId], () => { reported.value = false; });

async function update() {
  if (position.sending || workbench.actionPending) return;
  const orderId = workbench.order?.orderId;
  reported.value = false;
  const sameTrip = () => workbench.isOnline && orderId === workbench.order?.orderId;
  if (await position.report(orderId, sameTrip)) {
    reported.value = true;
    emit('update');
    // 已有乘客等待时，位置更新会在服务端触发匹配。主动补查，避免依赖推送时序。
    if (!orderId) await workbench.refresh();
  }
}
</script>

<template>
  <div v-if="workbench.isOnline && workbench.phase !== 'PUSHED'" class="location">
    <div class="row">
      <span>{{ position.located ? '设备定位 · 精度 ' + position.accuracy + ' 米' : '尚未定位' }}</span>
      <button type="button" id="use-gps" :disabled="workbench.actionPending || position.sending" @click="update">
        <RhIcon name="locate" :size="16" />
        {{ position.located ? '更新定位' : '使用设备定位' }}
      </button>
    </div>
    <p role="status" v-if="workbench.order && workbench.workStatus?.lastCloseReason">
      当前行程已保留，暂停新派单。请确认设备定位，行程结束后重新出车。
    </p>
    <p v-if="position.sending" role="status">正在获取并上报设备位置…</p>
    <p v-else-if="position.issue" role="alert">{{ position.issue }}</p>
    <p v-else-if="reported && position.located" role="status">已上报设备位置</p>
    <p v-else-if="workbench.order" class="muted">到达上车点、接到乘客和到达目的地时会重新定位。</p>
    <p v-else class="muted">{{ position.located ? '等待附近派单，请保持页面打开。' : '允许浏览器使用当前位置后，系统会自动匹配附近订单。' }}</p>
  </div>
</template>

<style scoped>
.location { display: grid; gap: 6px; font-size: 13px; background: var(--rh-bg-page); padding: 12px 14px; border-radius: 12px; }
.location p { margin: 0; line-height: 1.55; }
.location .row { flex-wrap: wrap; }
#use-gps { display: inline-flex; align-items: center; gap: 5px; color: white; background: var(--rh-primary); border-radius: 9px; padding: 12px 14px; font-size: 14px; font-weight: 600; }
button:disabled { opacity: .6; }
[role="status"] { color: var(--rh-success); }
[role="alert"] { color: var(--rh-primary-press); }
</style>
