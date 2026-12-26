<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, watch } from 'vue';
import { useRouter } from 'vue-router';
import { OrderPushSheet, RhIcon, toast } from '@rh/ui-mobile';
import { http } from '@rh/api';
import { integrated, useSession } from '../stores/session';
import { useWorkbench } from '../stores/workbench';
import { useRealtime } from '../stores/realtime';
import { usePosition } from '../stores/position';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';

/**
 * 司机端公共布局（C 负责）：顶部状态条 + 内容区 + 底部导航。
 *
 * 这里同时是"实时链路与位置上报"的宿主：只有登录后才挂载，离开时统一回收，
 * 避免多个页面各自建连导致重复上报。
 */
const router = useRouter();
const session = useSession();
const workbench = useWorkbench();
const realtime = useRealtime();
const position = usePosition();

let locationPoll: number | undefined;
let reporting = false;
async function updateLocation() {
  const orderId = workbench.order?.orderId;
  const active = () =>
    !unmounted &&
    navigator.onLine &&
    !document.hidden &&
    Boolean(session.identity) &&
    workbench.isOnline &&
    position.tracking &&
    !position.simulation?.active &&
    !workbench.actionPending &&
    !workbench.lastError &&
    workbench.order?.orderId === orderId;
  if (reporting || !active()) return;
  reporting = true;
  try {
    await position.report(orderId, active, true);
  } finally {
    reporting = false;
  }
}
let unmounted = false;
let poll: number | undefined;
async function refreshVisible(event?: Event) {
  if (navigator.onLine && !document.hidden && session.identity && !workbench.actionPending && !workbench.loading) {
    await workbench.refresh();
    if (!integrated && workbench.isOnline) {
      await http.post('/api/driver/heartbeat').catch(() => undefined);
    }
    if (event?.type === 'visibilitychange' || event?.type === 'online') await updateLocation();
  }
}

const statusText = computed(() => {
  switch (workbench.phase) {
    case 'OFFLINE':
      return '已收车';
    case 'IDLE':
      return '接单中';
    case 'PUSHED':
      return '有新订单';
    case 'PICKUP':
      return '去接乘客';
    case 'ARRIVED':
      return '已到达上车点';
    case 'TRIP':
      return '行程中';
    case 'SETTLE':
      return '待收款';
    case 'DONE':
      return '订单完成';
    default:
      return '加载中';
  }
});

const cityLabel = computed(() => {
  const cities = workbench.workStatus?.operatingCityCodes ?? [];
  return cities.length ? `${cities.length} 个运营城市` : '未设置城市';
});

const sseLabel = computed(() => {
  const map: Record<string, string> = {
    open: '已连接',
    connecting: '连接中',
    ticketing: '连接中',
    reconnecting: `重连中(${realtime.attempts})`,
    closed: '已断开',
    idle: '未连接',
  };
  return map[realtime.state] ?? realtime.state;
});

onMounted(async () => {
  await workbench.refresh();
  if (unmounted) return;
  // 支付结果、取消和超时重派即使没收到 SSE，也应在重新切回标签页或下一轮轮询时恢复。
  document.addEventListener('visibilitychange', refreshVisible);
  window.addEventListener('online', refreshVisible);
  poll = window.setInterval(refreshVisible, 10000);

  realtime.start({
    onEvent: (event) => {
      if (event.type === 'ORDER_PUSH') {
        toast('收到新订单，请在倒计时内响应', 'info');
      }
      if (event.type === 'PAY_RESULT') {
        const result = String(event.data.status);
        if (result === 'PAID' || result === 'SUCCESS') toast('乘客已支付，收入已更新', 'success');
        else if (result === 'FAILED') toast('乘客暂未支付成功，等待重试', 'info');
        else toast('支付结果待核对，请稍后查看钱包', 'info');
      }
      void workbench.refresh();
    },
    onResync: async () => {
      await workbench.refresh();
    },
  });
});

onBeforeUnmount(() => {
  unmounted = true;
  window.clearInterval(poll);
  document.removeEventListener('visibilitychange', refreshVisible);
  window.removeEventListener('online', refreshVisible);
  realtime.stop();
  window.clearInterval(locationPoll);
  position.reset();
});

watch(
  [() => workbench.isOnline, () => workbench.order?.orderId, () => position.tracking],
  ([online, orderId, tracking]) => {
    window.clearInterval(locationPoll);
    if (!online) position.reset();
    else if (tracking) {
      locationPoll = window.setInterval(() => void updateLocation(), orderId ? 5000 : 15000);
    }
  },
);

function signOut() {
  window.clearInterval(locationPoll);
  position.reset();
  realtime.stop();
  void session.signOut();
}

async function acceptOffer() {
  await workbench.acceptTask();
  if (workbench.order && !unmounted) await router.push('/workbench');
}
</script>

<template>
  <div v-if="session.identity" class="layout" :class="{ integrated }">
    <header class="top">
      <template v-if="!integrated">
        <span class="xj-brand">行间</span>
        <span class="terminal">司机端</span>
        <button class="city" @click="router.push('/cities')">{{ cityLabel }}</button>
      </template>
      <router-link v-else-if="$route.path !== '/workbench'" class="back" to="/workbench">返回工作台</router-link>
      <span v-else-if="position.located" class="source">
        {{ position.simulation?.active ? '模拟定位' : '设备定位' }}
      </span>
      <span class="phase">{{ statusText }}</span>
      <button class="sse" :class="{ connected: realtime.state === 'open' }" @click="router.push('/realtime')">
        <RhIcon name="pulse" :size="16" /> {{ sseLabel }}
      </button>
      <button v-if="!integrated" @click="signOut">退出</button>
    </header>
    <main class="content">
      <router-view />
    </main>
    <nav v-if="!integrated" class="tabbar" aria-label="司机服务">
      <router-link to="/workbench"><RhIcon name="car" />工作台</router-link>
      <router-link to="/cities"><RhIcon name="pin" />运营城市</router-link>
      <router-link to="/realtime"><RhIcon name="pulse" />实时链路</router-link>
      <FinanceEntry v-if="!integrated" terminal="driver" :token="session.identity?.token"
        ><RhIcon name="wallet" />钱包</FinanceEntry
      >
    </nav>
    <OrderPushSheet
      :key="workbench.task?.attemptId"
      :visible="workbench.phase === 'PUSHED'"
      :task="workbench.task"
      :accepting="workbench.actionPending"
      @accept="acceptOffer"
      @reject="workbench.rejectTask()"
      @expired="workbench.clearTask()"
    />
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto;
  background: white;
  height: 100%;
}
.top,
.tabbar,
.sse,
.tabbar > * {
  display: flex;
  align-items: center;
}
.top {
  height: 58px;
  gap: 14px;
  padding: 0 18px;
  font-size: 13px;
  border-bottom: 1px solid var(--rh-line);
}
.top button {
  min-height: 40px;
  font-size: inherit;
}
.terminal,
.city {
  display: none;
}
.phase {
  margin-left: auto;
  font-weight: 600;
}
.sse {
  gap: 5px;
  color: var(--rh-text-2);
}
.sse.connected {
  color: var(--rh-success);
}
.integrated .phase {
  margin-left: auto;
}
.integrated .back {
  color: var(--rh-primary-press);
  text-decoration: none;
}
.source {
  color: var(--rh-text-2);
}
.integrated .top {
  height: 44px;
}
.integrated .sse {
  min-height: 34px;
}
.content {
  overflow: auto;
}
.tabbar {
  height: calc(62px + var(--rh-safe-bottom));
  padding-bottom: var(--rh-safe-bottom);
  border-top: 1px solid var(--rh-line);
}
.tabbar > * {
  height: 100%;
  flex-direction: column;
  flex: 1;
  justify-content: center;
  gap: 4px;
  color: var(--rh-text-2);
  font-size: 12px;
  text-decoration: none;
}
.tabbar .router-link-active,
.tabbar > *:hover {
  color: var(--rh-primary);
  font-weight: 600;
}
@media (max-width: 365px) {
  .top {
    padding: 0 12px;
    gap: 9px;
    font-size: 12px;
  }
  .sse svg {
    display: none;
  }
}
@media (min-width: 820px) {
  .layout {
    max-width: 1140px;
    margin: auto;
    height: min(100%, 574px);
    grid-template-rows: 68px minmax(0, 1fr);
    grid-template-columns: auto 1fr;
    border: 1px solid var(--rh-line);
    border-radius: var(--rh-radius-l);
    box-shadow: var(--rh-shadow-card);
    overflow: hidden;
  }
  .top,
  .tabbar {
    grid-area: 1/1/2/3;
    height: 68px;
  }
  .top {
    padding: 0 26px;
    gap: 18px;
  }
  .terminal {
    display: inline;
    padding-left: 14px;
    border-left: 1px solid var(--rh-line);
    color: var(--rh-text-2);
  }
  .tabbar {
    margin-left: 208px;
    border: 0;
    justify-self: start;
    gap: 25px;
  }
  .tabbar > * {
    flex: none;
    font-size: 14px;
    border-bottom: 3px solid transparent;
    padding-top: 3px;
  }
  .tabbar svg {
    display: none;
  }
  .tabbar .router-link-active {
    color: var(--rh-text-1);
    border-color: var(--rh-primary);
  }
  .content {
    grid-column: span 2;
  }
  .layout.integrated {
    grid-template-rows: 48px minmax(0, 1fr);
    height: min(100%, 820px);
  }
  .integrated .top {
    height: 48px;
  }
}
@media (min-width: 1024px) {
  .city {
    display: block;
    margin-left: auto;
  }
  .phase {
    margin-left: 0;
  }
}
</style>
