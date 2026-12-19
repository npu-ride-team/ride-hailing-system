<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { cancelRide } from '../../../../orders/orders';
import { useRouter } from 'vue-router';
import { MapCanvas } from '@rh/map';
import { OrderPushSheet, RhAmount, RhButton, RhIcon, RhStops, toast } from '@rh/ui-mobile';
import { formatOnlineDuration } from '@rh/tokens';
import { type CityView, get, post, humanize } from '@rh/api';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';
import { describeLocateFailure } from '../../utils/locate';
import carImage from '../../../../d/src/brand/car.webp';

/**
 * 司机工作台（C 核心页面）。
 *
 * 桌面并排显示地图和操作，手机上操作区位于地图下方。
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
const cities = ref<CityView[]>([]);
const cityNames = computed(() => {
  const codes = workbench.workStatus?.operatingCityCodes ?? [];
  return codes.map(code => cities.value.find(city => city.cityCode === code)?.name || code).join(' / ');
});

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
  // 城市名称只用于展示，获取失败仍保留原始城市编号和设置入口。
  void get<CityView[]>('/api/cities').catch(() => []).then(list => { cities.value = list ?? []; });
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

/** 接单成功后直接进入接驾导航：从手机当前位置导航到乘客上车点。 */
async function onAccept() {
  await workbench.acceptTask();
  if (workbench.phase === 'PICKUP' && workbench.order) {
    void router.push('/trip/pickup');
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

async function cancelCurrent() {
  const ride = workbench.order;
  if (!ride || workbench.actionPending) return;
  try {
    if (await cancelRide(ride, false, ride.status >= 3)) toast('订单已取消', 'info');
  } catch (e) {
    toast(humanize(e), 'error');
  } finally {
    await workbench.refresh();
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
  <div class="page road-view">
    <MapCanvas
      class="map"
      :center="[position.current.lng, position.current.lat]"
      :zoom="15"
      :markers="markers"
      :polyline="polyline"
      :fit-view="markers.length > 1"
    />

    <section class="controls">
      <div class="row heading">
        <h1 class="title"><RhIcon name="car" /> {{ workbench.order ? '当前行程' : '今日出车' }}</h1>
        <button v-if="position.mode === 'sim'" class="locate" @click="relocate">
          <RhIcon name="locate" :size="16" /> 未定位 · 重试
        </button>
        <span v-else class="muted">已定位</span>
      </div>
      <div v-if="!workbench.order" class="summary">
        <div class="row">
          <div>
            <p class="muted">今日在线</p>
            <strong>{{ onlineLabel }}</strong>
          </div>
          <img :src="carImage" alt="" width="110" />
        </div>
        <div v-if="workbench.statistics" class="row muted">
          <span>接单 {{ workbench.statistics.todayOrderCount }} · 取消 {{ workbench.statistics.cancelledCount }}</span>
          <span>今日收入 ¥{{ (workbench.statistics.todayIncomeFen / 100).toFixed(2) }}</span>
        </div>
        <button class="row city" @click="router.push('/cities')">
          <RhIcon name="pin" :size="16" /> 运营城市
          <b>{{ cityNames || '去设置' }}</b>
          <RhIcon name="chevron" :size="15" />
        </button>
      </div>
      <button v-if="backgroundLabel" class="row balance" :aria-expanded="showBackground" @click="showBackground = !showBackground">
        {{ backgroundLabel }}<span>{{ showBackground ? '收起' : '查看' }}</span>
      </button>
      <div v-if="showBackground && workbench.backgroundOrders.length" class="background-list">
        <div v-for="o in workbench.backgroundOrders" :key="o.orderId" class="row">
          <span>订单 {{ o.orderId }}</span>
          <RhAmount :fen="o.estimatedAmountFen" />
          <span>{{ backgroundStatus(o) }}</span>
        </div>
        <p class="muted">支付结果会自动刷新，等待收款不影响接单。</p>
      </div>
      <div v-if="workbench.phase === 'IDLE' || workbench.phase === 'OFFLINE'" class="sync">
        <div class="row"><RhIcon name="clock" /> 位置更新 <span>每 15 秒</span></div>
        <div class="row"><RhIcon name="pulse" /> 接单状态 <span>{{ workbench.phase === 'OFFLINE' ? '已关闭' : '已开启' }}</span></div>
      </div>
      <section class="dock">
        <template v-if="workbench.phase === 'BOOT'">
          <span role="status" class="muted">{{ workbench.lastError || '正在加载出车信息…' }}</span>
          <RhButton v-if="workbench.lastError" :loading="workbench.loading" @click="workbench.refresh()">重新加载</RhButton>
        </template>
        <template v-else-if="workbench.phase === 'OFFLINE'">
          <p class="muted">出车后，你会收到运营城市内的订单。</p>
          <RhButton :loading="workbench.actionPending" @click="workbench.goOnline()">
            出车接单 <RhIcon name="arrow" />
          </RhButton>
        </template>
        <template v-else-if="workbench.phase === 'IDLE'">
          <div>
            <h2 class="title">等待派单</h2>
            <p class="muted">有新订单时将提醒你。</p>
          </div>
          <div class="row">
            <RhButton type="ghost" :loading="workbench.actionPending" @click="workbench.goOffline()">收车</RhButton>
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

            <RhStops>
              <template #origin>{{ workbench.order.originAddress || '上车点' }}</template>
              <template #destination>{{ workbench.order.destAddress || '目的地' }}</template>
            </RhStops>
            <button v-if="workbench.order.status < 5" class="details" @click="cancelCurrent">取消订单</button>
            <p v-if="workbench.order.status === 6 || workbench.order.status === 7" class="muted">已到达终点</p>
            <router-link v-else-if="workbench.primaryAction" class="details" :to="workbench.phase === 'TRIP' ? '/trip/onboard' : '/trip/pickup'">
              {{ workbench.phase === 'TRIP' ? '查看行程与导航' : '打开接驾导航' }} <RhIcon name="chevron" :size="14" />
            </router-link>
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
      <button v-if="devMode" class="dev" :disabled="devBusy" @click="devCreateOrder">
        {{ devBusy ? '造单中…' : '开发工具 · 造一单' }}
      </button>
    </section>

    <!-- 派单弹窗 -->
    <OrderPushSheet
      :visible="showPush"
      :task="workbench.task"
      :accepting="workbench.actionPending"
      @accept="onAccept"
      @reject="workbench.rejectTask()"
      @expired="workbench.clearTask()"
    />
  </div>
</template>

<style scoped>
.heading .title, .locate, .details {
  display: flex;
  align-items: center;
  gap: 6px;
}
.locate, .details, .balance {
  color: var(--rh-primary-press);
  font-size: 13px;
  text-decoration: none;
}
.summary {
  background: var(--rh-bg-page);
  padding: 18px 18px 0;
  border-radius: var(--rh-radius-m);
}
.summary strong { display: block; font-size: 22px; margin-top: 5px; font-variant-numeric: tabular-nums; }
.city {
  width: 100%;
  margin-top: 16px;
  min-height: 46px;
  border-top: 1px dashed var(--rh-text-4);
  font-size: 13px;
}
.city b { margin-left: auto; max-width: 55%; }
.sync {
  display: grid;
  gap: 16px;
  margin-top: 8px;
  font-size: 14px;
  color: var(--rh-text-2);
}
.sync span { margin-left: auto; color: var(--rh-text-1); font-weight: 600; }
@media (max-height: 700px) and (max-width: 819px) {
  .sync { display: none; }
}
.background-list .row { font-size: 13px; margin-bottom: 8px; }
.background-list .row > :first-child { flex: 1; }
.dock, .dock__order {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.dock { margin-top: auto; }
.dock__order-head {
  display: flex;
  align-items: center;
  gap: 10px;
  justify-content: space-between;
}
.dock__title { margin: 0; font-size: 16px; font-weight: 600; }
.dev { color: var(--rh-text-3); font-size: 12px; }
</style>
