<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { get, humanize } from '@rh/api';

/**
 * 派单监控（C）。
 *
 * 把"实时链路"变成可视证据：在线司机数、各状态任务数、发件箱积压/死信、SSE 连接数。
 * 每 5s 拉一次（管理端不需要 SSE，避免给推送服务增加无意义连接）。
 */
interface MonitorData {
  onlineDrivers: number;
  tasks: Record<string, number>;
  outbox: { pending: number; sending: number; dead: number };
  serverTime: string;
}

interface NotifyStats {
  connections: number;
  onlineUsers: number;
}

const monitor = ref<MonitorData | null>(null);
const notify = ref<NotifyStats | null>(null);
const error = ref<string | null>(null);
const loading = ref(false);
let timer: number | null = null;

const taskRows = computed(() =>
  Object.entries(monitor.value?.tasks ?? {}).map(([status, count]) => ({ status, count })),
);

async function load() {
  loading.value = true;
  try {
    monitor.value = await get<MonitorData>('/api/dispatch/monitor');
    notify.value = await get<NotifyStats>('/api/notify/stats').catch(() => null);
    error.value = null;
  } catch (err) {
    error.value = humanize(err);
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void load();
  timer = window.setInterval(() => void load(), 5000);
});

onBeforeUnmount(() => {
  if (timer !== null) window.clearInterval(timer);
});
</script>

<template>
  <div class="monitor">
    <header class="row">
      <div>
        <h1 class="page-title">派单与实时链路</h1>
        <p class="muted">数据每 5 秒刷新；服务端时间 {{ monitor?.serverTime ?? '—' }}</p>
      </div>
      <button class="refresh" :disabled="loading" @click="load">{{ loading ? '刷新中' : '刷新' }}</button>
    </header>

    <p v-if="error" class="error">{{ error }}</p>

    <section class="cards">
      <article class="card">
        <p class="card__label">在线司机</p>
        <p class="card__value">{{ monitor?.onlineDrivers ?? '—' }}</p>
        <p class="muted">work_status ∈ ONLINE / BUSY</p>
      </article>
      <article class="card">
        <p class="card__label">SSE 连接数</p>
        <p class="card__value">{{ notify?.connections ?? '—' }}</p>
        <p class="muted">在线用户 {{ notify?.onlineUsers ?? '—' }}</p>
      </article>
      <article class="card">
        <p class="card__label">发件箱待发</p>
        <p class="card__value">{{ monitor?.outbox.pending ?? '—' }}</p>
        <p class="muted">死信 {{ monitor?.outbox.dead ?? 0 }}</p>
      </article>
      <article class="card">
        <p class="card__label">待响应任务</p>
        <p class="card__value">{{ monitor?.tasks.PUSHED ?? 0 }}</p>
        <p class="muted">30s 未响应将转为 EXPIRED</p>
      </article>
    </section>

    <section class="table-card">
      <h2>派单任务状态分布</h2>
      <table>
        <thead>
          <tr>
            <th>状态</th>
            <th>数量</th>
            <th>含义</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in taskRows" :key="row.status">
            <td><code>{{ row.status }}</code></td>
            <td>{{ row.count }}</td>
            <td class="muted">{{ {
              CREATED: '任务已创建，尚未推送',
              PUSHED: '已推送给司机，等待响应',
              ACCEPTED: '司机已接单（以 A 的订单为准）',
              REJECTED: '司机拒单',
              EXPIRED: '超时未响应',
              CANCELLED: '订单取消/接单回调关闭',
            }[row.status] ?? '' }}</td>
          </tr>
        </tbody>
      </table>
    </section>
  </div>
</template>

<style scoped>
.monitor {
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-4);
}
.page-title {
  margin: 0;
  font-size: 20px;
}
.refresh {
  height: 34px;
  padding: 0 14px;
  border-radius: var(--rh-radius-s);
  border: 1px solid var(--rh-line);
  background: #fff;
}
.cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: var(--rh-space-3);
}
.card {
  background: #fff;
  border-radius: var(--rh-radius-s);
  padding: var(--rh-space-4);
  box-shadow: var(--rh-shadow-card);
}
.card__label {
  margin: 0;
  font-size: 13px;
  color: var(--rh-text-3);
}
.card__value {
  margin: 6px 0 2px;
  font-size: 30px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.card p:last-child {
  margin: 0;
}
.table-card {
  background: #fff;
  border-radius: var(--rh-radius-s);
  padding: var(--rh-space-4);
  box-shadow: var(--rh-shadow-card);
}
.table-card h2 {
  margin: 0 0 var(--rh-space-3);
  font-size: 15px;
}
table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
th,
td {
  text-align: left;
  padding: 8px 6px;
  border-bottom: 1px solid var(--rh-line);
}
th {
  color: var(--rh-text-3);
  font-weight: 500;
}
code {
  background: var(--rh-bg-page);
  padding: 2px 6px;
  border-radius: 4px;
}
.error {
  margin: 0;
  padding: 10px 12px;
  border-radius: var(--rh-radius-s);
  background: #fff1f0;
  color: var(--rh-danger);
}
</style>
