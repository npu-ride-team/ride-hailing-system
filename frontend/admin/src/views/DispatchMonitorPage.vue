<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { get, humanize } from '@rh/api';
import LineIcon from '../../../d/src/brand/LineIcon.vue';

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

const states: Record<string, [string, string, string]> = {
  CREATED: ['已创建', '等待推送', '#658198'],
  PUSHED: ['待响应', '已推送，等待司机响应', '#cf8b37'],
  ACCEPTED: ['已接单', '以订单状态为准', '#237966'],
  REJECTED: ['已拒单', '司机已拒绝', '#c94c36'],
  EXPIRED: ['已超时', '司机未在时限内响应', '#8f657c'],
  CANCELLED: ['已取消', '取消或接单回调已关闭', '#8b969c'],
};
const taskRows = computed(() =>
  Object.entries(monitor.value?.tasks ?? {}).map(([status, count]) => {
    const [label, note, color] = states[status] ?? [status, '其他任务', '#8b969c'];
    return { status, count, label, note, color };
  }),
);

const total = computed(() => taskRows.value.reduce((sum, item) => sum + item.count, 0));
const updatedAt = computed(() => {
  if (!monitor.value) return '';
  const value = new Date(monitor.value.serverTime);
  return Number.isNaN(value.getTime())
    ? monitor.value.serverTime
    : value.toLocaleString('zh-CN', {
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        timeZone: 'Asia/Shanghai',
        hour12: false,
      });
});

async function load() {
  if (loading.value) return;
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

const paused = ref(false);
function refreshVisible() {
  if (paused.value) return;
  if (!document.hidden) void load();
}
onMounted(() => {
  void load();
  document.addEventListener('visibilitychange', refreshVisible);
  timer = window.setInterval(refreshVisible, 5000);
});

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', refreshVisible);
  if (timer !== null) window.clearInterval(timer);
});
</script>

<template>
  <div class="monitor">
    <header>
      <h1>派单监控</h1>
      <span class="time">
        <time v-if="updatedAt" :datetime="monitor?.serverTime" title="服务端时间（北京时间）">
          {{ error ? '上次更新' : '更新于' }} {{ updatedAt }}
        </time>
        <button
          class="pause"
          @click="
            paused = !paused;
            refreshVisible();
          "
          >{{ paused ? '恢复自动刷新' : '暂停每 5 秒刷新' }}</button
        >
      </span>
      <button class="refresh" :disabled="loading" @click="load"> <LineIcon name="refresh" />刷新 </button>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>

    <nav class="inspect">
      <a href="/operations.html#map">实时运营地图 →</a>
      <a href="/history.html?status=WAITING">查看等待接单的订单 →</a>
      <a href="/operations.html#warningList">行程预警 →</a>
      <span>一次叫车可能多次派单，任务数与订单数会有差异。</span>
    </nav>
    <dl class="summary" :aria-busy="loading && !monitor">
      <div>
        <dt>在线司机</dt>
        <dd :key="monitor?.onlineDrivers">{{ monitor?.onlineDrivers ?? '—' }}</dd>
        <small>含接单中的司机</small>
      </div>
      <div>
        <dt>待响应任务</dt>
        <dd :key="monitor?.tasks.PUSHED">{{ monitor?.tasks.PUSHED ?? '—' }}</dd>
        <small>30 秒无响应后超时</small>
      </div>
      <div>
        <dt>在线用户</dt>
        <dd :key="notify?.onlineUsers">{{ notify?.onlineUsers ?? '—' }}</dd>
        <small>{{ notify ? '按用户去重' : '暂无推送数据' }}</small>
      </div>
      <div>
        <dt>实时连接</dt>
        <dd :key="notify?.connections">{{ notify?.connections ?? '—' }}</dd>
        <small>SSE 连接数</small>
      </div>
    </dl>

    <div class="split">
      <section>
        <h2
          >派单任务分布<span v-if="monitor">共 {{ total }} 次派单</span></h2
        >
        <table>
          <thead>
            <tr>
              <th>状态</th>
              <th>数量</th>
              <th>占比</th>
              <th>说明</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in taskRows" :key="row.status">
              <th scope="row"
                >{{ row.label }}<code>{{ row.status }}</code></th
              >
              <td>{{ row.count }}</td>
              <td>
                <div class="share">
                  <span class="track" aria-hidden="true">
                    <span
                      :style="{ width: (total ? (row.count / total) * 100 : 0) + '%', background: row.color }"
                    ></span>
                  </span>
                  {{ total ? ((row.count / total) * 100).toFixed(1) + '%' : '—' }}
                </div>
              </td>
              <td>{{ row.note }}</td>
            </tr>
          </tbody>
        </table>
        <p class="tip" v-if="!total">{{ monitor ? '暂无派单任务' : loading ? '正在获取任务…' : '暂时无法获取任务' }}</p>
      </section>
      <section>
        <h2>推送发件箱</h2>
        <dl class="outbox">
          <div>
            <dt>待发送</dt><dd>{{ monitor?.outbox.pending ?? '—' }}</dd>
            <small>已入队，等待投递</small>
          </div>
          <div>
            <dt>发送中</dt><dd>{{ monitor?.outbox.sending ?? '—' }}</dd>
            <small>正在投递至推送服务</small>
          </div>
          <div :class="{ alert: monitor?.outbox.dead }">
            <dt>死信</dt><dd>{{ monitor?.outbox.dead ?? '—' }}</dd>
            <small>重试后仍未送达的消息</small>
          </div>
        </dl>
        <p class="tip">每轮派单计作一次任务，一笔订单可能对应多次派单。</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.monitor,
.split {
  display: grid;
  gap: 16px;
}
.monitor {
  grid-template-columns: minmax(0, 1fr);
}
.split {
  grid-template-columns: minmax(0, 1fr) minmax(224px, 27%);
}
dl,
dd,
h1,
h2,
p {
  margin: 0;
}
header,
h2,
.time,
.refresh,
.share {
  display: flex;
  align-items: center;
  gap: 10px;
}
h1 {
  font-size: 18px;
}
h2 {
  padding: 18px 22px;
  font-size: 16px;
}
h2 span,
.time,
small,
.tip,
code {
  color: var(--rh-text-3);
  font-size: 12px;
  font-weight: 400;
}
.time {
  margin-left: auto;
}
.time > span {
  padding-left: 10px;
  border-left: 1px solid var(--rh-line);
}
.refresh {
  justify-content: center;
  min-height: 36px;
  padding-inline: 14px;
  border-radius: 8px;
  gap: 6px;
  font-size: 13px;
  color: white;
  background: var(--rh-primary);
}
.refresh:hover {
  background: var(--rh-primary-press);
}
.refresh:disabled {
  cursor: progress;
}
.error,
.alert {
  color: var(--rh-danger);
  background: var(--rh-primary-weak);
  border-radius: 8px;
  padding: 12px;
}
section,
.summary {
  background: white;
  border: 1px solid var(--rh-line);
  border-radius: 14px;
}
.summary {
  display: grid;
  grid-template-columns: 1.3fr repeat(3, 1fr);
  padding-block: 20px;
}
.summary > div {
  padding-inline: 22px;
  border-right: 1px solid var(--rh-line);
}
.summary > div:first-child {
  background: url(../../../d/src/brand/car.webp) no-repeat right 8% bottom 5% / 40% auto;
}
.summary > div:last-child {
  border-right: 0;
}
dt {
  font-size: 14px;
  color: var(--rh-text-2);
}
dd {
  font: 600 30px/1.25 var(--rh-number);
  font-variant-numeric: tabular-nums;
  margin-top: 6px;
}
.summary > div:first-child dd {
  color: var(--rh-primary-press);
}
table {
  width: 100%;
  font-size: 13px;
  border-spacing: 0;
  text-align: left;
}
th,
td {
  padding: 12px 10px;
  font-weight: 500;
}
th:first-child {
  padding-left: 22px;
}
thead {
  background: #faf9f6;
  color: var(--rh-text-3);
}
tbody th {
  min-width: 100px;
}
tbody tr:not(:last-child) > * {
  border-bottom: 1px solid var(--rh-line);
}
tbody tr:hover {
  background: #fcfbf8;
}
code {
  display: block;
  margin-top: 3px;
  font: 11px/1.3 var(--rh-number);
  letter-spacing: 0.04em;
}
td {
  font: 500 15px/1.4 var(--rh-number);
  font-variant-numeric: tabular-nums;
}
td:nth-child(3) {
  width: 35%;
}
td:last-child {
  color: var(--rh-text-2);
  font: 13px/1.5 var(--rh-font);
}
.share {
  justify-content: space-between;
  font-size: 13px;
  color: var(--rh-text-2);
}
.track,
.track span {
  display: block;
  height: 7px;
  border-radius: 8px;
}
.track {
  width: calc(100% - 54px);
  background: var(--rh-bg-page);
}
.outbox {
  padding-inline: 22px;
}
.outbox > div {
  display: grid;
  grid-template-columns: 1fr auto;
  align-items: center;
  padding-block: 20px;
  border-top: 1px solid var(--rh-line);
}
.outbox dd {
  font-size: 22px;
  margin: 0;
}
.outbox small {
  grid-column: 1 / -1;
  margin-top: 4px;
}
.tip {
  line-height: 1.7;
  padding: 14px;
  margin: 12px 20px 20px;
  background: var(--rh-bg-page);
  border-radius: 8px;
}
@media (max-width: 850px) {
  .split {
    grid-template-columns: minmax(0, 1fr);
  }
  .summary > div:first-child {
    background: none;
  }
  .summary {
    grid-template-columns: repeat(4, 1fr);
  }
  .summary > div {
    padding-inline: 14px;
  }
}
@media (max-width: 680px) {
  .summary {
    grid-template-columns: 1fr 1fr;
    gap: 16px 0;
    padding-block: 14px;
  }
  .summary > div:nth-child(2n) {
    border: 0;
  }
  .summary dd {
    font-size: 24px;
  }
  th:last-child,
  td:last-child,
  .time > span {
    display: none;
  }
  .time {
    font-size: 11px;
  }
  .refresh {
    padding-inline: 10px;
  }
  .refresh svg {
    display: none;
  }
  th:first-child {
    padding-left: 14px;
  }
  td:nth-child(3) {
    width: 48%;
  }
  h1 {
    font-size: 16px;
  }
  h2 {
    padding: 14px;
    font-size: 15px;
  }
}
.inspect {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  align-items: center;
  font-size: 14px;
  margin-bottom: 18px;
}
.inspect a,
.pause {
  color: var(--rh-primary-press);
}
.pause {
  border: 0;
  background: transparent;
  cursor: pointer;
}
</style>
