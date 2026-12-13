<script setup lang="ts">
import { computed } from 'vue';
import { RhButton, toast } from '@rh/ui-mobile';
import { useRealtime } from '../../stores/realtime';
import { useWorkbench } from '../../stores/workbench';

/**
 * 实时链路自检页（C 的排障入口）。
 *
 * 演示时被问到"怎么证明不是轮询"时，直接开这一页：
 * 能看到连接状态、重连次数、每条事件的到达时间与 payload。
 */
const realtime = useRealtime();
const workbench = useWorkbench();

const stateText = computed(() => {
  const map: Record<string, string> = {
    idle: '未连接',
    ticketing: '申请票据',
    connecting: '连接中',
    open: '已连接',
    reconnecting: '重连中',
    closed: '已断开',
  };
  return map[realtime.state] ?? realtime.state;
});

function copyLogs() {
  const text = realtime.exportLogs();
  if (!text) {
    toast('暂无日志', 'info');
    return;
  }
  void navigator.clipboard
    ?.writeText(text)
    .then(() => toast('日志已复制到剪贴板', 'success'))
    .catch(() => toast('复制失败，请手动选择', 'error'));
}

function formatExtra(extra: unknown): string {
  if (extra === undefined || extra === null) return '';
  try {
    return typeof extra === 'string' ? extra : JSON.stringify(extra);
  } catch {
    return String(extra);
  }
}
</script>

<template>
  <div class="realtime">
    <section class="panel">
      <div class="row">
        <div>
          <p class="muted">SSE 连接状态</p>
          <p class="title">{{ stateText }}</p>
        </div>
        <div class="stats">
          <div>
            <p class="muted">重连次数</p>
            <strong>{{ realtime.attempts }}</strong>
          </div>
          <div>
            <p class="muted">工作台阶段</p>
            <strong>{{ workbench.phase }}</strong>
          </div>
        </div>
      </div>
      <div class="actions">
        <RhButton type="secondary" size="normal" :block="false" @click="workbench.refresh()">补查一次</RhButton>
        <RhButton type="ghost" size="normal" :block="false" @click="copyLogs">导出日志</RhButton>
        <RhButton type="ghost" size="normal" :block="false" @click="realtime.clear()">清空</RhButton>
      </div>
    </section>

    <section class="panel logs">
      <p class="muted">事件与连接日志（最多 200 条，最新在上）</p>
      <ul class="list-plain">
        <li v-for="item in realtime.logs" :key="item.id" class="log" :class="`log--${item.level}`">
          <span class="log__time">{{ item.at }}</span>
          <span class="log__msg">{{ item.message }}</span>
          <span v-if="item.extra" class="log__extra">{{ formatExtra(item.extra) }}</span>
        </li>
        <li v-if="!realtime.logs.length" class="muted">暂无日志，等待事件…</li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.realtime {
  height: 100%;
  overflow-y: auto;
  padding: 18px;
  max-width: 840px;
  margin: auto;
}
.stats {
  display: flex;
  gap: var(--rh-space-4);
  text-align: right;
}
.panel p {
  margin: 0;
}
.actions {
  display: flex;
  gap: var(--rh-space-2);
  margin-top: var(--rh-space-3);
  flex-wrap: wrap;
}
.logs {
  margin-top: var(--rh-space-3);
}
.actions button { padding: 0 10px; font-size: 13px; }
.logs p { margin-bottom: 12px; }
.stats strong { font-family: var(--rh-number); }
.log {
  display: grid;
  grid-template-columns: 62px 1fr;
  gap: 5px 8px;
  overflow-wrap: anywhere;
  padding: 12px 0;
  border-bottom: 1px dashed var(--rh-line);
  font-size: 12px;
}
.log__time {
  color: var(--rh-text-3);
  font-variant-numeric: tabular-nums;
}
.log__msg {
  color: var(--rh-text-1);
}
.log__extra {
  grid-column: 2;
  color: var(--rh-text-3);
  word-break: break-all;
  font-size: 12px;
}
.log--warn .log__msg {
  color: var(--rh-warning);
}
.log--error .log__msg {
  color: var(--rh-danger);
}
</style>
