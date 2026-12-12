<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ToastHost, toast } from '@rh/ui-mobile';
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
    } else if (phase === 'ARRIVED' || phase === 'SETTLE' || phase === 'DONE') {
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
      <div class="top__left">
        <i class="dot" :class="`dot--${workbench.phase.toLowerCase()}`" />
        <strong>{{ statusText }}</strong>
      </div>
      <div class="top__right">
        <button class="chip" @click="router.push('/cities')">{{ cityLabel }}</button>
        <span class="sse" :class="`sse--${realtime.state}`">实时 {{ sseLabel }}</span>
        <button class="chip chip--ghost" @click="signOut">退出</button>
      </div>
    </header>

    <main class="content">
      <router-view />
    </main>

    <nav class="tabbar">
      <router-link to="/workbench" class="tabbar__item">工作台</router-link>
      <router-link to="/cities" class="tabbar__item">运营城市</router-link>
      <router-link to="/realtime" class="tabbar__item">实时链路</router-link>
      <FinanceEntry class="tabbar__item" terminal="driver" :token="session.identity?.token">钱包</FinanceEntry>
    </nav>

    <ToastHost />
  </div>
</template>

<style scoped>
.layout {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--rh-bg-page);
}
.top {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--rh-space-2);
  padding: 8px var(--rh-space-3);
  background: #fff;
  border-bottom: 1px solid var(--rh-line);
  position: relative;
  z-index: 10;
}
.top__left {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--rh-font-caption);
}
.top__right {
  display: flex;
  align-items: center;
  gap: 6px;
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--rh-text-4);
}
.dot--idle {
  background: var(--rh-success);
  box-shadow: 0 0 0 3px rgba(0, 181, 120, 0.15);
}
.dot--pushed {
  background: var(--rh-primary);
  animation: blink 1s infinite;
}
.dot--pickup,
.dot--arrived,
.dot--trip,
.dot--settle {
  background: var(--rh-info);
}
@keyframes blink {
  50% {
    opacity: 0.35;
  }
}
.chip {
  height: 26px;
  padding: 0 10px;
  border-radius: var(--rh-radius-pill);
  background: var(--rh-bg-page);
  color: var(--rh-text-2);
  font-size: var(--rh-font-tiny);
}
.chip--ghost {
  background: #fff;
  border: 1px solid var(--rh-line);
}
.sse {
  height: 26px;
  display: inline-flex;
  align-items: center;
  padding: 0 8px;
  border-radius: var(--rh-radius-pill);
  font-size: 10px;
  background: #f2f3f5;
  color: var(--rh-text-3);
}
.sse--open {
  background: #e8f9f1;
  color: var(--rh-success);
}
.sse--reconnecting {
  background: #fff7e6;
  color: var(--rh-warning);
}
.content {
  flex: 1;
  min-height: 0;
  position: relative;
  overflow: hidden;
}
.tabbar {
  flex: none;
  display: grid;
  grid-auto-columns: 1fr;
  grid-auto-flow: column;
  height: calc(var(--rh-tabbar-h) + var(--rh-safe-bottom));
  padding-bottom: var(--rh-safe-bottom);
  background: #fff;
  border-top: 1px solid var(--rh-line);
}
.tabbar__item {
  display: grid;
  place-items: center;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-3);
  text-decoration: none;
}
.tabbar__item.router-link-active {
  color: var(--rh-primary);
  font-weight: 600;
}
</style>
