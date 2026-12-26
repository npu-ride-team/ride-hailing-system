<script setup lang="ts">
import { ref, watch } from 'vue';
import { RhIcon } from '@rh/ui-mobile';
import { formatDistance } from '@rh/tokens';
import { usePosition } from '../../stores/position';
import { useWorkbench } from '../../stores/workbench';

const workbench = useWorkbench();
const position = usePosition();
const simulation = position.simulation;
const emit = defineEmits<{ update: [] }>();
const reported = ref(false);

watch([() => workbench.phase, () => workbench.order?.orderId], () => {
  reported.value = false;
});
watch(
  () => simulation?.arrived,
  (arrived) => {
    if (arrived) emit('update');
  },
);

function startSimulation() {
  if (workbench.order && !workbench.actionPending && !workbench.lastError) {
    void position.startSimulation(workbench.order);
  }
}

function stopSimulation() {
  if (window.confirm('退出后将停止模拟，已上报的轨迹会保留。重新使用设备定位可能增加计费里程，确认退出？')) {
    position.reset();
    reported.value = false;
  }
}

function confirmTakeover() {
  return window.confirm('确认由本页接管定位？其他窗口会暂停上报。请核对位置，切换来源可能影响计费里程。');
}

function resumeSimulation() {
  if (position.sourceBusy && !confirmTakeover()) return;
  position.resumeSimulation(position.sourceBusy);
}

async function update() {
  if (position.sending || workbench.actionPending) return;
  const takeover = position.sourceBusy;
  if (takeover && !confirmTakeover()) return;
  const orderId = workbench.order?.orderId;
  reported.value = false;
  const sameTrip = () => workbench.isOnline && orderId === workbench.order?.orderId;
  if (await position.report(orderId, sameTrip, false, undefined, takeover)) {
    reported.value = true;
    emit('update');
    // 已有乘客等待时，位置更新会在服务端触发匹配。主动补查，避免依赖推送时序。
    if (!orderId) await workbench.refresh();
  }
}
</script>

<template>
  <div v-if="workbench.isOnline && workbench.phase !== 'PUSHED' && !simulation?.active" class="location">
    <div class="row">
      <span>{{ position.located ? '设备定位　精度 ' + position.accuracy + ' 米' : '尚未定位' }}</span>
      <button type="button" id="use-gps" :disabled="workbench.actionPending || position.sending" @click="update">
        <RhIcon name="locate" :size="16" />
        {{ position.sourceBusy ? '接管设备定位' : position.located ? '更新定位' : '使用设备定位' }}
      </button>
    </div>
    <p role="status" v-if="workbench.order && workbench.workStatus?.lastCloseReason">
      当前行程已保留，暂停新派单。请确认设备定位，行程结束后重新出车。
    </p>
    <p v-if="position.sending" role="status">正在获取并上报设备位置…</p>
    <p v-else-if="position.issue" role="alert">{{ position.issue }}</p>
    <p v-else-if="reported && position.located" role="status">已上报设备位置</p>
    <p v-else-if="workbench.order" class="muted">到达上车点、接到乘客和到达目的地时会重新定位。</p>
    <p v-else class="muted">{{
      position.located ? '等待附近派单，请保持页面打开。' : '允许浏览器使用当前位置后，系统会自动匹配附近订单。'
    }}</p>
  </div>
  <section v-if="simulation && workbench.isOnline && workbench.phase === 'TRIP'" class="sim" aria-label="本机模拟行程">
    <div class="row">
      <strong>模拟定位（本机演示）</strong>
      <button
        v-if="!simulation.active || simulation.stage === 'failed'"
        type="button"
        id="start-simulation"
        :disabled="workbench.actionPending || position.sending || !!workbench.lastError"
        @click="startSimulation"
      >
        {{ simulation.active ? '重试' : '开始模拟行程' }}
      </button>
      <span v-else-if="simulation.stage === 'loading'" role="status">正在规划路线…</span>
      <span v-else
        >{{ simulation.arrived ? '已到终点' : simulation.stage === 'paused' ? '已暂停' : '行驶中' }}　{{
          Math.floor(simulation.progress * 100)
        }}%</span
      >
    </div>
    <p v-if="!simulation.active"
      >仅用于测试订单。开始模拟会接管本单定位，其他窗口将暂停上报。模拟轨迹参与计费，到终点后由你确认送达。</p
    >
    <p v-else-if="simulation.error" role="alert">{{ simulation.error }}</p>
    <template v-else-if="simulation.stage !== 'loading'">
      <progress :value="simulation.progress" max="1" aria-label="模拟行程进度"></progress>
      <p v-if="simulation.arrived" id="simulation-arrived" role="status"
        >模拟车辆已停在目的地。请手动点击「到达目的地」。</p
      >
      <template v-else>
        <p
          >{{ simulation.direct ? '无道路路线，按直线模拟' : '沿规划路线模拟' }}　剩余
          {{ formatDistance(simulation.remaining) }}</p
        >
        <div class="row">
          <div class="speeds" role="group" aria-label="模拟速度">
            <button
              v-for="rate in [1, 2, 4]"
              :key="rate"
              type="button"
              :id="rate === 4 ? 'simulation-fast' : undefined"
              :aria-pressed="simulation.speed === rate"
              @click="simulation.speed = rate"
              >{{ rate }}×</button
            >
          </div>
          <button v-if="simulation.stage === 'paused'" id="resume-simulation" type="button" @click="resumeSimulation">{{
            position.sourceBusy ? '接管并继续模拟' : '继续模拟'
          }}</button>
          <button v-else id="pause-simulation" type="button" @click="simulation.pause()">暂停模拟</button>
        </div>
      </template>
      <p v-if="position.issue" role="alert">位置上报失败。{{ position.issue }}</p>
      <button
        v-if="simulation.arrived && position.sourceBusy"
        type="button"
        :disabled="position.sending || workbench.actionPending"
        @click="update"
        >接管模拟定位</button
      >
    </template>
    <button
      v-if="simulation.stage === 'failed' || simulation.stage === 'paused'"
      type="button"
      class="exit"
      @click="stopSimulation"
      >退出模拟</button
    >
  </section>
</template>

<style scoped>
.location {
  display: grid;
  gap: 6px;
  font-size: 13px;
  background: var(--rh-bg-page);
  padding: 12px 14px;
  border-radius: 12px;
}
.location p {
  margin: 0;
  line-height: 1.55;
}
.location .row {
  flex-wrap: wrap;
}
.sim {
  display: grid;
  gap: 9px;
  padding: 12px 14px;
  background: #eef8f5;
  color: #115d4f;
  border: 1px solid #bddfd4;
  border-radius: 12px;
  font-size: 13px;
}
.sim .row {
  flex-wrap: wrap;
  gap: 8px;
  justify-content: space-between;
  align-items: center;
}
.sim p {
  margin: 0;
  line-height: 1.55;
}
.sim strong,
.sim button {
  font-size: 14px;
  font-weight: 600;
}
.sim progress {
  width: 100%;
  height: 8px;
  accent-color: #08745d;
}
.sim button {
  min-height: 38px;
  padding: 7px 13px;
  border-radius: 8px;
  background: #08745d;
  color: white;
}
.sim .exit {
  color: #115d4f;
  background: transparent;
  justify-self: end;
}
.speeds {
  display: flex;
  gap: 4px;
}
.speeds button[aria-pressed='false'] {
  background: white;
  color: #115d4f;
}
#use-gps {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: white;
  background: var(--rh-primary);
  border-radius: 9px;
  padding: 12px 14px;
  font-size: 14px;
  font-weight: 600;
}
button:disabled {
  opacity: 0.6;
}
[role='status'] {
  color: var(--rh-success);
}
[role='alert'] {
  color: var(--rh-primary-press);
}
</style>
