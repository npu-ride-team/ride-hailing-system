<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, watch } from 'vue';
import { useRouter } from 'vue-router';
import { RhIcon, toast } from '@rh/ui-mobile';
import { get } from '@rh/api';
import type { CityView } from '@rh/api';
import { useSession } from '../stores/session';
import { useWorkbench } from '../stores/workbench';
import { useRealtime } from '../stores/realtime';
import { usePosition } from '../stores/position';
import { LocationReporter } from '../services/locationReporter';
import { describeLocateFailure } from '../utils/locate';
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

const reporter = new LocationReporter(() => position.current);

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

  const located = await position.tryGps();
  if (!located.ok) {
    // 刷新页面后 position 会回到初始值；若不按运营城市对齐，司机就会"人在西安、车在北京"，
    // 造单后因距离/位置过期被判为无候选（表现为 422 NO_DRIVER_AVAILABLE）。
    const city = await alignToOperatingCity();
    toast(
      city
        ? `未取到定位，已把位置对齐到运营城市「${city.name}」`
        : `${describeLocateFailure(located.reason)}。已使用默认位置`,
      city ? 'info' : 'error',
      5000,
    );
  }
  reporter.setResultHandler((result) => {
    if (!result.accepted && result.reason === 'SEQ_OUT_OF_ORDER') {
      toast('位置序号已重置，继续上报', 'info');
    }
  });
  reporter.start();

  realtime.start({
    onEvent: (event) => {
      if (event.type === 'ORDER_PUSH') {
        toast('收到新订单，请在倒计时内响应', 'info');
      }
      if (event.type === 'PAY_RESULT') {
        toast('乘客支付结果已更新', 'success');
      }
      void workbench.refresh();
    },
    onResync: async () => {
      await workbench.refresh();
    },
  });
});

onBeforeUnmount(() => {
  realtime.stop();
  reporter.stop();
  position.stopSimulation();
});

watch(
  () => workbench.phase,
  (phase) => {
    const order = workbench.order;
    reporter.setOrder(order?.orderId ?? null);
    reporter.setIntervalMs(phase === 'IDLE' || phase === 'OFFLINE' ? 15000 : 5000);

    // 演示用模拟移动：接驾朝上车点，行程朝目的地（真实 GPS 模式下不模拟）
    if (position.mode === 'gps') return;
    if (phase === 'PICKUP' && order?.originLng && order?.originLat) {
      position.simulateTowards({ lng: Number(order.originLng), lat: Number(order.originLat) }, 40);
    } else if (phase === 'TRIP' && order?.destLng && order?.destLat) {
      position.simulateTowards({ lng: Number(order.destLng), lat: Number(order.destLat) }, 80);
    } else if (phase === 'ARRIVED' || phase === 'SETTLE' || phase === 'DONE' || phase === 'IDLE') {
      position.stopSimulation();
    }
  },
  { immediate: true },
);

function signOut() {
  reporter.stop();
  realtime.stop();
  session.signOut();
  void router.replace('/login');
}

/**
 * 定位不可用时，把位置对齐到"已设置的运营城市"中心。
 *
 * 这是桌面浏览器（无 GPS / 权限被拒）下最常见的情形：只要位置与运营城市同一座城，
 * 派单的距离与新鲜度判定就能通过，流程照常可走。
 */
async function alignToOperatingCity(): Promise<CityView | null> {
  const codes = workbench.workStatus?.operatingCityCodes ?? [];
  if (!codes.length || position.mode !== 'sim') return null;
  try {
    const cities = await get<CityView[]>('/api/cities');
    const city = cities.find(
      (item) => codes.includes(item.cityCode) && item.centerLng && item.centerLat,
    );
    if (!city?.centerLng || !city?.centerLat) return null;
    position.set({ lng: city.centerLng, lat: city.centerLat });
    return city;
  } catch {
    return null;
  }
}
</script>

<template>
  <div class="layout">
    <header class="top">
      <span class="xj-brand">行间</span>
      <span class="terminal">司机端</span>
      <button class="city" @click="router.push('/cities')">{{ cityLabel }}</button>
      <span class="phase">{{ statusText }}</span>
      <button class="sse" :class="{ connected: realtime.state === 'open' }" @click="router.push('/realtime')">
        <RhIcon name="pulse" :size="16" /> {{ sseLabel }}
      </button>
      <button @click="signOut">退出</button>
    </header>
    <main class="content">
      <router-view />
    </main>
    <nav class="tabbar" aria-label="司机服务">
      <router-link to="/workbench"><RhIcon name="car" />工作台</router-link>
      <router-link to="/orders"><RhIcon name="route" />行程</router-link>
      <router-link to="/cities"><RhIcon name="pin" />运营城市</router-link>
      <router-link to="/realtime"><RhIcon name="pulse" />实时链路</router-link>
      <FinanceEntry terminal="driver" :token="session.identity?.token"><RhIcon name="wallet" />钱包</FinanceEntry>
    </nav>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-rows: auto minmax(0,1fr) auto;
  background: white;
  height: 100%;
}
.top, .tabbar, .sse, .tabbar > * {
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
.top button { min-height: 40px; font-size: inherit; }
.terminal, .city { display: none; }
.phase { margin-left: auto; font-weight: 600; }
.sse { gap: 5px; color: var(--rh-text-2); }
.sse.connected { color: var(--rh-success); }
.content { overflow: auto; }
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
.tabbar .router-link-active, .tabbar > *:hover { color: var(--rh-primary); font-weight: 600; }
@media (max-width: 365px) {
  .top { padding: 0 12px; gap: 9px; font-size: 12px; }
  .sse svg { display: none; }
}
@media (min-width: 820px) {
  .layout {
    max-width: 1140px;
    margin: auto;
    height: min(100%, 574px);
    grid-template-rows: 68px minmax(0,1fr);
    grid-template-columns: auto 1fr;
    border: 1px solid var(--rh-line);
    border-radius: var(--rh-radius-l);
    box-shadow: var(--rh-shadow-card);
    overflow: hidden;
  }
  .top, .tabbar { grid-area: 1/1/2/3; height: 68px; }
  .top { padding: 0 26px; gap: 18px; }
  .terminal { display: inline; padding-left: 14px; border-left: 1px solid var(--rh-line); color: var(--rh-text-2); }
  .tabbar { margin-left: 208px; border: 0; justify-self: start; gap: 25px; }
  .tabbar > * { flex: none; font-size: 14px; border-bottom: 3px solid transparent; padding-top: 3px; }
  .tabbar svg { display: none; }
  .tabbar .router-link-active { color: var(--rh-text-1); border-color: var(--rh-primary); }
  .content { grid-column: span 2; }
}
@media (min-width: 1024px) {
  .city { display: block; margin-left: auto; }
  .phase { margin-left: 0; }
}
</style>
