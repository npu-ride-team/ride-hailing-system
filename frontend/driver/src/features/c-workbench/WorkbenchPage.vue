<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { MapCanvas } from '@rh/map';
import { OrderPushSheet, RhAmount, RhButton, RhStatusTag, toast } from '@rh/ui-mobile';
import { formatDistance, formatOnlineDuration } from '@rh/tokens';
import { get, post, humanize } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';
import { describeLocateFailure } from '../../utils/locate';

/**
 * 司机工作台（C 核心页面）。
 *
 * 视觉：全屏地图 + 悬浮信息卡 + 底部操作区，贴近滴滴司机端。
 * 逻辑：状态全部来自服务端（work-status / dispatch task / order），页面只做投影。
 */
const router = useRouter();
const workbench = useWorkbench();
const position = usePosition();

const polyline = ref<[number, number][]>([]);
const routeLoading = ref(false);
const devBusy = ref(false);
const devMode = import.meta.env.DEV;
const showBackground = ref(false);

const backgroundLabel = computed(() => {
  const pending = workbench.pendingCount;
  if (pending > 0) return `${pending} 单待支付`;
  const done = workbench.backgroundOrders.filter((o) => o.status === 8).length;
  return done > 0 ? `${done} 单已完成` : '';
});

function backgroundStatus(o: { status: number }): string {
  if (o.status === 6) return '已到达终点';
  if (o.status === 7) return '待乘客支付';
  if (o.status === 8) return '已支付';
  return '已完成';
}

const markers = computed(() => {
  const list = [
    {
      id: 'self',
      lng: position.current.lng,
      lat: position.current.lat,
      label: '我',
      kind: 'driver',
    },
  ];

  const task = workbench.task;
  const order = workbench.order;
  const pickupLng = order?.originLng ?? task?.origin?.lng;
  const pickupLat = order?.originLat ?? task?.origin?.lat;
  if (pickupLng && pickupLat) {
    list.push({
      id: 'pickup',
      lng: Number(pickupLng),
      lat: Number(pickupLat),
      label: '上车点',
      kind: 'pickup',
    });
  }
  const destLng = order?.destLng ?? task?.dest?.lng;
  const destLat = order?.destLat ?? task?.dest?.lat;
  if (destLng && destLat) {
    list.push({ id: 'dest', lng: Number(destLng), lat: Number(destLat), label: '终点', kind: 'dest' });
  }
  return list;
});

const showPush = computed(() => workbench.phase === 'PUSHED' && Boolean(workbench.task));

const targetPoint = computed(() => {
  const order = workbench.order;
  const task = workbench.task;
  if (workbench.phase === 'TRIP' && order?.destLng) {
    return { lng: Number(order.destLng), lat: Number(order.destLat) };
  }
  if (order?.originLng) return { lng: Number(order.originLng), lat: Number(order.originLat) };
  if (task?.origin?.lng) return { lng: Number(task.origin.lng), lat: Number(task.origin.lat) };
  return null;
});

const onlineLabel = computed(() => formatOnlineDuration(workbench.workStatus?.onlineSecondsToday));
const orderAmount = computed(() => workbench.order?.estimatedAmountFen ?? workbench.task?.estimatedAmountFen ?? null);
const tripDistance = computed(() =>
  formatDistance(workbench.order ? workbench.task?.distanceMeters : workbench.task?.distanceMeters),
);

async function loadRoute() {
  const target = targetPoint.value;
  if (!target) {
    polyline.value = [];
    return;
  }
  routeLoading.value = true;
  try {
    const route = await get<{ polyline: [number, number][] }>('/api/route', {
      originLng: position.current.lng,
      originLat: position.current.lat,
      destLng: target.lng,
      destLat: target.lat,
    });
    polyline.value = route.polyline;
  } catch {
    // 地图失败不影响接单与行程操作：只是没有线
    polyline.value = [];
  } finally {
    routeLoading.value = false;
  }
}

onMounted(() => {
  void loadRoute();
});

watch(targetPoint, () => void loadRoute());

async function onPrimary() {
  const action = workbench.primaryAction;
  if (!action || action.disabled) return;
  await workbench.performAction(action.action);
  if (workbench.phase === 'DONE') {
    toast('订单已完成', 'success');
  }
}

/** 手动重试定位（桌面浏览器常见：首次拒绝了权限，后来想再试一次）。 */
async function relocate() {
  const result = await position.tryGps();
  if (result.ok) {
    toast('已定位到当前位置', 'success');
    void loadRoute();
  } else {
    toast(describeLocateFailure(result.reason), 'error', 4500);
  }
}

async function devCreateOrder() {
  // 造单必须贴着司机当前位置：否则"北京国贸的上车点 + 西安的司机"会因超出派单半径而无候选，
  // 看起来像"派单坏了"，其实是位置对不上。
  const cityCode = workbench.workStatus?.operatingCityCodes?.[0];
  if (!cityCode) {
    toast('请先设置运营城市', 'error');
    return;
  }
  if (workbench.workStatus?.workStatus !== 'ONLINE') {
    toast('请先出车：只有在线司机才会被派单', 'error');
    return;
  }
  if (workbench.order) {
    toast('还有未完成的订单，先完成或取消', 'error');
    return;
  }

  devBusy.value = true;
  try {
    const result = await post<{
      order: { orderId: string };
      dispatch: { status?: number; body?: { message?: string }; error?: string };
    }>('/__mock__/order', {
      cityCode,
      originLng: Number(position.current.lng.toFixed(6)),
      originLat: Number(position.current.lat.toFixed(6)),
      originAddress: position.mode === 'gps' ? '我当前的位置' : '默认位置（未取到真实定位）',
      destAddress: '模拟目的地',
    });

    const dispatch = result.dispatch;
    if (dispatch?.status === 200) {
      toast(`已造单 ${result.order.orderId}，已派给你`, 'success');
    } else {
      const reason = dispatch?.body?.message ?? dispatch?.error ?? '未知原因';
      toast(`已造单 ${result.order.orderId}，但没派出：${reason}`, 'error', 4500);
    }
    await workbench.refresh();
  } catch (error) {
    toast(humanize(error), 'error');
  } finally {
    devBusy.value = false;
  }
}
</script>

<template>
  <div class="page">
    <MapCanvas
      class="map"
      :center="[position.current.lng, position.current.lat]"
      :zoom="15"
      :markers="markers"
      :polyline="polyline"
      :fit-view="markers.length > 1"
    />

    <!-- 悬浮信息卡 -->
    <section class="hud">
      <div class="hud__row">
        <RhStatusTag :status="workbench.workStatus?.workStatus ?? 'OFFLINE'" />
        <span class="muted">今日在线 {{ onlineLabel }}</span>
      </div>
      <div class="hud__row hud__row--between">
        <div>
          <p class="hud__label">当前状态</p>
          <p class="hud__value">{{ workbench.phase === 'OFFLINE' ? '已收车' : workbench.phase === 'IDLE' ? '等待派单' : '服务中' }}</p>
        </div>
        <div class="hud__right">
          <p class="hud__label">运营城市</p>
          <p class="hud__value">
            {{ workbench.workStatus?.operatingCityCodes?.length ? workbench.workStatus.operatingCityCodes.join(' / ') : '未设置' }}
          </p>
          <button v-if="position.mode === 'sim'" class="hud__locate" @click="relocate">
            未取到定位 · 重试
          </button>
        </div>
      </div>
      <div v-if="backgroundLabel" class="hud__row">
        <button class="hud__background" @click="showBackground = !showBackground">
          {{ backgroundLabel }} · 点击{{ showBackground ? '收起' : '查看' }}
        </button>
      </div>
      <div v-if="showBackground && workbench.backgroundOrders.length" class="background-list">
        <div v-for="o in workbench.backgroundOrders" :key="o.orderId" class="background-list__item">
          <span>订单 {{ o.orderId }}</span>
          <span class="background-list__amount"><RhAmount :fen="o.estimatedAmountFen" /></span>
          <span class="background-list__status">{{ backgroundStatus(o) }}</span>
        </div>
        <p class="muted background-list__hint">后台订单不占用接单，乘客支付结果会自动刷新</p>
      </div>
    </section>

    <!-- 底部操作区 -->
    <section class="dock">
      <!-- 未出车 -->
      <template v-if="workbench.phase === 'OFFLINE'">
        <div class="dock__info">
          <p class="dock__title">开始接单</p>
          <p class="muted">出车后将接收运营城市内的订单派发</p>
        </div>
        <RhButton :loading="workbench.actionPending" @click="workbench.goOnline()">出车接单</RhButton>
      </template>

      <!-- 已出车、无单 -->
      <template v-else-if="workbench.phase === 'IDLE' || workbench.phase === 'BOOT'">
        <div class="dock__info">
          <p class="dock__title">正在为你派单…</p>
          <p class="muted">位置每 15 秒上报一次，收到订单会立即提醒</p>
        </div>
        <div class="dock__actions">
          <RhButton type="ghost" class="dock__secondary" @click="workbench.goOffline()">收车</RhButton>
          <RhButton type="secondary" @click="router.push('/cities')">运营城市</RhButton>
        </div>
      </template>

      <!-- 有订单 -->
      <template v-else-if="workbench.order">
        <div class="dock__order">
          <div class="dock__order-head">
            <div>
              <p class="muted">
                订单 {{ workbench.order.orderId }} · v{{ workbench.order.version }}
              </p>
              <p class="dock__title">
                {{ workbench.phase === 'TRIP' ? '前往目的地' : workbench.phase === 'SETTLE' ? '等待乘客支付' : '前往乘客上车点' }}
              </p>
            </div>
            <RhAmount :fen="orderAmount" size="large" />
          </div>

          <div class="route">
            <p class="route__line"><i class="dot dot--start" />{{ workbench.order.originAddress || '上车点' }}</p>
            <p class="route__line"><i class="dot dot--end" />{{ workbench.order.destAddress || '目的地' }}</p>
          </div>

          <p class="muted">
            行程约 {{ tripDistance }}
            <span v-if="workbench.order.status === 6 || workbench.order.status === 7"> · 已到达终点</span>
          </p>
        </div>

        <RhButton
          v-if="workbench.primaryAction"
          :loading="workbench.actionPending"
          :disabled="workbench.primaryAction.disabled"
          @click="onPrimary"
        >
          {{ workbench.primaryAction.label }}
        </RhButton>
        <RhButton v-else-if="workbench.phase === 'DONE'" type="secondary" @click="workbench.goOffline()">
          订单已完成，收车休息
        </RhButton>
      </template>

      <template v-else>
        <div class="dock__info">
          <p class="dock__title">有订单待处理</p>
          <p class="muted">请在倒计时结束前点击接单</p>
        </div>
      </template>

      <p v-if="routeLoading" class="muted dock__hint">路线规划中…</p>
    </section>

    <!-- 派单弹窗 -->
    <OrderPushSheet
      :visible="showPush"
      :task="workbench.task"
      :accepting="workbench.actionPending"
      @accept="workbench.acceptTask()"
      @reject="workbench.rejectTask()"
      @expired="workbench.clearTask()"
    />

    <!-- 开发工具（仅 dev）：一键造单，方便演示与自测 -->
    <button v-if="devMode" class="dev" :disabled="devBusy" @click="devCreateOrder">
      {{ devBusy ? '造单中…' : '造一单' }}
    </button>
  </div>
</template>

<style scoped>
.map {
  position: absolute;
  inset: 0;
}
.hud {
  position: absolute;
  top: var(--rh-space-3);
  left: var(--rh-space-3);
  right: var(--rh-space-3);
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(8px);
  border-radius: var(--rh-radius-m);
  box-shadow: var(--rh-shadow-card);
  padding: var(--rh-space-3);
  z-index: 20;
}
.hud__row {
  display: flex;
  align-items: center;
  gap: var(--rh-space-2);
}
.hud__row--between {
  justify-content: space-between;
  margin-top: var(--rh-space-2);
}
.hud__label {
  margin: 0;
  font-size: var(--rh-font-tiny);
  color: var(--rh-text-3);
}
.hud__value {
  margin: 2px 0 0;
  font-size: var(--rh-font-body);
  font-weight: 600;
}
.hud__right {
  text-align: right;
  max-width: 55%;
}
.hud__locate {
  margin-top: 2px;
  font-size: var(--rh-font-tiny);
  color: var(--rh-primary);
  text-decoration: underline;
}
.hud__background {
  margin-top: var(--rh-space-2);
  font-size: var(--rh-font-caption);
  color: var(--rh-primary);
  background: var(--rh-bg-page);
  border: none;
  border-radius: var(--rh-radius-pill);
  padding: 4px 10px;
  cursor: pointer;
}
.background-list {
  margin-top: var(--rh-space-2);
  padding-top: var(--rh-space-2);
  border-top: 1px solid var(--rh-bg-page);
  max-height: 140px;
  overflow-y: auto;
}
.background-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--rh-space-2);
  padding: 3px 0;
  font-size: var(--rh-font-caption);
}
.background-list__status {
  color: var(--rh-text-3);
}
.background-list__hint {
  margin: 4px 0 0;
  font-size: var(--rh-font-tiny);
}
.dock {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  border-radius: var(--rh-sheet-radius) var(--rh-sheet-radius) 0 0;
  box-shadow: var(--rh-shadow-sheet);
  padding: var(--rh-space-4) var(--rh-space-4) var(--rh-space-4);
  z-index: 30;
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-3);
}
.dock__title {
  margin: 0;
  font-size: var(--rh-font-subtitle);
  font-weight: 600;
}
.dock__info .muted {
  margin: 4px 0 0;
}
.dock__actions {
  display: flex;
  gap: var(--rh-space-3);
}
.dock__secondary {
  width: 96px;
  flex: none;
}
.dock__order-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--rh-space-3);
}
.route {
  margin: var(--rh-space-3) 0 var(--rh-space-2);
  padding: var(--rh-space-2) var(--rh-space-3);
  background: var(--rh-bg-page);
  border-radius: var(--rh-radius-s);
}
.route__line {
  display: flex;
  align-items: center;
  gap: var(--rh-space-2);
  margin: 0;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-1);
  line-height: 1.6;
}
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
.dot--start {
  background: var(--rh-success);
}
.dot--end {
  background: var(--rh-danger);
}
.dock__hint {
  margin: 0;
  text-align: center;
}
.dev {
  position: absolute;
  right: var(--rh-space-3);
  top: 110px;
  z-index: 40;
  background: rgba(20, 20, 20, 0.7);
  color: #fff;
  font-size: var(--rh-font-tiny);
  padding: 6px 10px;
  border-radius: var(--rh-radius-pill);
}
</style>
