<script setup lang="ts">
import OrderHall from './OrderHall.vue';
const driving = ref(sessionStorage.getItem('ride.driving') === 'yes');
function focusDrive() {
  driving.value = !driving.value;
  sessionStorage.setItem('ride.driving', driving.value ? 'yes' : 'no');
}
import { displayStop } from '@rh/tokens';
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { amapConfigured, MapCanvas } from '@rh/map';
import { RhAmount, RhButton, RhIcon, RhStops, toast } from '@rh/ui-mobile';
import { formatOnlineDuration } from '@rh/tokens';
import { type CityView, get, serviceTypeLabels } from '@rh/api';
import { availableTypes } from '../c-city/availability';
import { useWorkbench } from '../../stores/workbench';
import { usePosition } from '../../stores/position';
import { useTripTrace } from '../../services/tripTrace';
import TripMeter from './TripMeter.vue';
import DriverSettlement from './DriverSettlement.vue';
import PaymentFollowUp from './PaymentFollowUp.vue';
import DevicePosition from './DevicePosition.vue';
import PassengerCard from '../../components/PassengerCard.vue';
import { integrated } from '../../stores/session';
import { usePersonal, useOfferAlerts } from '../../services/personal';

/**
 * 司机工作台（C 核心页面）。
 *
 * 桌面并排显示地图和操作，手机上操作区位于地图下方。
 * 逻辑：状态全部来自服务端（work-status / dispatch task / order），页面只做投影。
 */
const router = useRouter();
const workbench = useWorkbench();
const position = usePosition();
const { profile, wishes, routeOptions } = usePersonal(() => workbench.order);
const { track, tracePath, loadTrack } = useTripTrace(() => workbench.order);
useOfferAlerts(
  () => profile.value,
  () => workbench.task?.attemptId,
);

const polyline = ref<[number, number][]>([]);
const routeLoading = ref(false);
const driverNote = computed(() => {
  const d = workbench.eligibility;
  if (!d) return '';
  if (d.disabled) return '运营已暂停' + (d.disabledReason ? '　' + d.disabledReason : '');
  if (d.reviewState === 'REJECTED') return '审核未通过，' + (d.feedback || '请修改资料后重新提交');
  if (d.reviewState === 'EXPIRED') return '驾驶证已到期，请更新证件';
  if (d.reviewState === 'PENDING') return '证件已提交，等待管理员审核';
  if (!d.approved) return '请先提交驾驶资质与车辆资料';
  if (d.vehicleProblem === 'MISSING') return '车牌已绑定，缺少车辆档案，请联系管理员补建档案';
  if (d.vehicleProblem) return '车辆档案与绑定信息不符或已归档，请联系管理员核对';
  if (!d.eligible) return '审核已通过，请联系管理员绑定车辆';
  const extra = d.additionalServiceTypes?.map((t) => serviceTypeLabels[t]).join('、');
  return [d.plateNo, serviceTypeLabels[d.vehicleType || ''], extra && '兼接' + extra].filter(Boolean).join('　');
});
const showBackground = ref(false);
const cities = ref<CityView[]>([]);
const cityNames = computed(() => {
  const codes = workbench.workStatus?.operatingCityCodes ?? [];
  return cities.value
    .filter((city) => codes.includes(city.cityCode) && availableTypes(city, workbench.eligibility).length)
    .map((city) => city.name)
    .join(' / ');
});

const unsettled = computed(() => workbench.backgroundOrders.filter((o) => o.status === 6).length);
const visibleBills = computed(() => {
  const list = workbench.backgroundOrders.filter((o) => !integrated || o.status !== 8);
  const pos = position.current;
  if (profile.value.order_sort === 'RECENT') return list.sort((a, b) => Number(b.orderId) - Number(a.orderId));
  if (!pos || profile.value.order_sort !== 'NEAR') return list;
  const distance = (o: (typeof list)[number]) =>
    o.originLng == null || o.originLat == null
      ? Infinity
      : Math.hypot(
          (Number(o.originLng) - pos.lng) * Math.cos((pos.lat * Math.PI) / 180),
          Number(o.originLat) - pos.lat,
        );
  return list.sort((a, b) => distance(a) - distance(b));
});
watch(
  () => workbench.pendingCount,
  (count, previous) => {
    if (count > (previous ?? 0)) showBackground.value = true;
  },
  { immediate: true },
);

const backgroundLabel = computed(() => {
  const waiting = workbench.pendingCount - unsettled.value;
  if (workbench.pendingCount)
    return [unsettled.value && `${unsettled.value} 单历史账单待处理`, waiting && `${waiting} 单待乘客支付`]
      .filter(Boolean)
      .join('　');
  const done = visibleBills.value.filter((o) => o.status === 8).length;
  return done > 0 ? `${done} 单已完成` : '';
});

function backgroundStatus(o: { status: number }): string {
  if (o.status === 6) return '历史账单待处理';
  if (o.status === 7) return '待乘客支付';
  if (o.status === 8) return '已支付';
  return '已完成';
}

const markers = computed(() => {
  const list = position.current
    ? [
        {
          id: 'self',
          lng: position.current.lng,
          lat: position.current.lat,
          label: position.simulation?.active ? '模拟车辆' : '我的位置',
          kind: 'driver',
        },
      ]
    : [];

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

const onlineLabel = computed(() =>
  formatOnlineDuration(workbench.statistics?.onlineSeconds ?? workbench.workStatus?.onlineSecondsToday),
);
const orderAmount = computed(() => workbench.order?.estimatedAmountFen ?? workbench.task?.estimatedAmountFen ?? null);
const orderSteps = ['已接单', '前往上车点', '到达上车点', '行程中', '到达目的地'];
const orderStepIndex = computed(() => {
  const status = workbench.order?.status ?? 0;
  if (status <= 2) return 0;
  if (status === 3) return 1;
  if (status === 4) return 2;
  if (status === 5) return 3;
  return 4;
});
const orderTips = computed(() => {
  switch (workbench.phase) {
    case 'TRIP':
      return [
        '请按实际路线把乘客送达目的地，到达后点击「到达目的地」。',
        '确认到达前系统会校验定位与终点的距离，请到终点附近再确认。',
      ];
    case 'SETTLE':
      return [
        '已到达终点并自动发起收款，等待乘客核对账单支付。',
        '支付结果会自动刷新；如有异议可打开行程详情查看计费依据并反馈。',
      ];
    case 'ARRIVED':
      return ['已到达上车点，请核对乘客后点击「接到乘客」开始行程。', '行程全程将记录行驶轨迹。'];
    default:
      return [
        '请驶往乘客上车点，到达后点击「到达上车点」。',
        '确认到达时系统会校验定位与上车点的距离，请到上车点附近再确认。',
      ];
  }
});
let routeVersion = 0;
async function loadRoute() {
  const version = ++routeVersion;
  const target = targetPoint.value;
  if (position.simulation?.active || !target || !position.current || !amapConfigured()) {
    routeLoading.value = false;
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
      ...routeOptions.value,
    });
    if (version === routeVersion) polyline.value = route.polyline;
  } catch {
    // 地图失败不影响接单与行程操作：只是没有线
    if (version === routeVersion) polyline.value = [];
  } finally {
    if (version === routeVersion) routeLoading.value = false;
  }
}

onMounted(() => {
  void loadRoute();
  // 城市名称只用于展示，获取失败仍保留原始城市编号和设置入口。
  void get<CityView[]>('/api/cities')
    .catch(() => [])
    .then((list) => {
      cities.value = list ?? [];
    });
});

watch(
  () => [targetPoint.value?.lng, targetPoint.value?.lat, position.located, routeOptions.value.strategy].join(','),
  () => void loadRoute(),
);

function onDeviceUpdate() {
  void loadRoute();
  void loadTrack();
}

async function onPrimary() {
  const action = workbench.primaryAction;
  if (!action || action.disabled) return;
  await workbench.performAction(action.action);
  if (workbench.phase === 'DONE') {
    toast('订单已完成', 'success');
  }
}
</script>

<template>
  <div class="page road-view" :class="{ driving: driving && workbench.order }">
    <MapCanvas
      v-if="position.current || targetPoint"
      class="map"
      :center="
        position.current
          ? [position.current.lng, position.current.lat]
          : targetPoint
            ? [targetPoint.lng, targetPoint.lat]
            : undefined
      "
      :zoom="15"
      :markers="markers"
      :polyline="position.simulation?.active ? position.simulation.line : polyline"
      :trace-path="tracePath"
      :overview="position.simulation?.active ? 'plan' : undefined"
      :fit-view="markers.length > 1"
    />
    <div v-else class="map inactive-map">
      <RhIcon name="locate" :size="26" />
      <span>{{ workbench.isOnline ? '启用设备定位后显示当前位置' : '出车并定位后显示地图' }}</span>
    </div>

    <section class="controls">
      <div class="row heading">
        <button v-if="workbench.order" class="locate" @click="focusDrive">{{
          driving ? '退出驾驶' : '驾驶模式'
        }}</button>
        <h1 class="title"><RhIcon name="car" /> {{ workbench.order ? '当前行程' : '今日出车' }}</h1>
        <button class="locate" :disabled="workbench.loading || workbench.actionPending" @click="workbench.refresh()">
          {{ workbench.loading ? '刷新中…' : '刷新订单' }}
        </button>
      </div>
      <div v-if="!workbench.order" class="summary">
        <div class="row">
          <div>
            <p class="muted">今日在线</p>
            <strong>{{ onlineLabel }}</strong>
          </div>
          <img src="../../../../d/src/brand/car.webp" alt="" width="110" />
        </div>
        <div v-if="workbench.statistics" class="row daily">
          <span>接单 {{ workbench.statistics.todayOrderCount }}　取消 {{ workbench.statistics.cancelledCount }}</span>
          <span>今日收入 ¥{{ (workbench.statistics.todayIncomeFen / 100).toFixed(2) }}</span>
        </div>
        <div v-if="workbench.statistics" class="row daily">
          <span>退款 ¥{{ (workbench.statistics.todayRefundFen / 100).toFixed(2) }}</span>
          <strong>净收入 ¥{{ (workbench.statistics.todayNetFen / 100).toFixed(2) }}</strong>
        </div>
        <p v-if="driverNote" class="muted vehicle" :class="{ blocked: !workbench.eligibility?.eligible }">{{
          driverNote
        }}</p>
        <a v-if="integrated && !workbench.eligibility?.eligible" href="/drivers-docs.html" class="locate"
          >查看与提交司机资质</a
        >
        <button
          class="row city"
          :disabled="workbench.actionPending || position.sending"
          @click="router.push('/cities')"
        >
          <RhIcon name="pin" :size="16" /> 运营城市
          <b>{{ cityNames || '去设置' }}</b>
          <RhIcon name="chevron" :size="15" />
        </button>
      </div>
      <DevicePosition v-if="!workbench.order" @update="loadRoute" />
      <p v-if="workbench.taskError" role="alert" class="muted">
        暂时无法获取新派单，{{ workbench.taskError }}
        <button class="locate" @click="workbench.refresh()">重新获取派单</button>
      </p>
      <p v-if="workbench.backgroundError" role="alert" class="muted">
        收款列表暂不可用，{{ workbench.backgroundError }}
        <button class="locate" @click="workbench.refreshBackground()">重新加载收款列表</button>
      </p>
      <button
        v-else-if="backgroundLabel"
        class="row balance"
        :aria-expanded="showBackground"
        @click="showBackground = !showBackground"
      >
        {{ backgroundLabel }}<span>{{ showBackground ? '收起' : '查看' }}</span>
      </button>
      <div v-if="!workbench.backgroundError && showBackground && visibleBills.length" class="background-list">
        <div v-for="o in visibleBills" :key="o.orderId" :data-order-id="o.orderId">
          <div class="row">
            <a v-if="integrated" :href="'/history.html?orderId=' + o.orderId + '#detail'">订单 {{ o.orderId }}</a>
            <span v-else>订单 {{ o.orderId }}</span>
            <RhAmount v-if="o.status !== 6" :fen="o.estimatedAmountFen" />
            <span>{{ backgroundStatus(o) }}</span>
          </div>
          <DriverSettlement v-if="o.status === 6" :order="o" />
          <PaymentFollowUp v-if="o.status === 7" :order-id="o.orderId" />
        </div>
        <p class="muted">支付结果会自动刷新，等待收款不影响接单。</p>
      </div>
      <p v-if="workbench.lastError && workbench.phase !== 'BOOT'" role="alert" class="muted">
        更新失败，暂时保留上次数据。{{ workbench.lastError }}
        <button class="locate" @click="workbench.refresh()">重新加载</button>
      </p>
      <section class="dock" :class="{ 'dock--active': !!workbench.order }">
        <template v-if="workbench.phase === 'BOOT'">
          <span role="status" class="muted" :aria-busy="!workbench.lastError">{{
            workbench.lastError || '正在加载出车信息…'
          }}</span>
          <RhButton v-if="workbench.lastError" :loading="workbench.loading" @click="workbench.refresh()"
            >重新加载</RhButton
          >
        </template>
        <template v-else-if="workbench.phase === 'OFFLINE'">
          <p v-if="workbench.workStatus?.lastCloseReason === 'DISCONNECTED'" role="status">
            连接中断后已自动收车。请检查网络，重新出车并更新定位。
          </p>
          <p
            v-else-if="workbench.workStatus?.lastCloseReason === 'SIGNED_OUT' && workbench.eligibility?.eligible"
            role="status"
          >
            账号上次已退出运营，请确认工作状态后重新出车。
          </p>
          <p v-else-if="!cityNames" class="muted">请先选择并保存运营城市。</p>
          <p v-else class="muted">出车后请开启定位，接收附近派单。</p>
          <RhButton v-if="!cityNames" @click="router.push('/cities')">设置运营城市</RhButton>
          <RhButton
            v-else
            :disabled="workbench.eligibility?.eligible === false"
            :loading="workbench.actionPending"
            @click="workbench.goOnline()"
          >
            出车接单 <RhIcon name="arrow" />
          </RhButton>
        </template>
        <template v-else-if="workbench.phase === 'IDLE'">
          <OrderHall v-if="integrated" />
          <RhButton
            type="ghost"
            :disabled="position.sending"
            :loading="workbench.actionPending"
            @click="workbench.goOffline()"
            >收车</RhButton
          >
        </template>
        <!-- 有订单 -->
        <template v-else-if="workbench.order">
          <div class="dock__order">
            <div class="dock__order-head">
              <div>
                <p class="muted"> 订单 #{{ workbench.order.orderId }} </p>
                <p class="dock__title">
                  {{
                    workbench.phase === 'TRIP'
                      ? '前往目的地'
                      : workbench.phase === 'ARRIVED'
                        ? '已到达上车点'
                        : workbench.phase === 'SETTLE'
                          ? '等待乘客支付'
                          : '前往乘客上车点'
                  }}
                </p>
              </div>
              <span class="muted">预估 <RhAmount :fen="orderAmount" size="large" /></span>
            </div>

            <PassengerCard :order-id="workbench.order.orderId" :status="workbench.order.status" :wishes="wishes" />
            <p v-if="tracePath.length > 1" class="trace-legend">
              <i />蓝线为上报轨迹　{{ track?.totalPoints ?? tracePath.length }} 个上报点
            </p>
            <TripMeter
              v-if="workbench.order.status === 5"
              :key="workbench.order.orderId"
              :order-id="workbench.order.orderId"
            />
            <RhStops>
              <template #origin>{{ displayStop(workbench.order.originAddress) || '上车点' }}</template>
              <template #destination>{{ displayStop(workbench.order.destAddress) || '目的地' }}</template>
            </RhStops>
            <p v-if="workbench.order.status === 6 || workbench.order.status === 7" class="muted">已到达终点</p>
            <div v-else class="row">
              <router-link
                v-if="workbench.primaryAction && workbench.order.originLng != null"
                class="details"
                :to="workbench.phase === 'TRIP' ? '/trip/onboard' : '/trip/pickup'"
              >
                {{ workbench.phase === 'TRIP' ? '查看行程与导航' : '打开接驾导航' }}
                <RhIcon name="chevron" :size="14" />
              </router-link>
              <p v-else-if="workbench.order.originLng == null" class="muted">订单缺少路线坐标，请联系管理员核对。</p>
              <button
                v-if="workbench.order.status < 5"
                class="cancel"
                :disabled="workbench.actionPending || position.sending"
                @click="workbench.cancelCurrent()"
                >取消订单</button
              >
            </div>
          </div>

          <div class="order-progress">
            <p class="block-title">行程进度</p>
            <ol>
              <li
                v-for="(step, i) in orderSteps"
                :key="step"
                :class="{ done: i < orderStepIndex, current: i === orderStepIndex }"
              >
                <span class="dot"><RhIcon v-if="i < orderStepIndex" name="check" :size="12" /></span>
                <span>{{ step }}</span>
              </li>
            </ol>
          </div>
          <div v-if="!position.simulation || workbench.phase !== 'TRIP'" class="order-tips">
            <p class="block-title"
              ><RhIcon name="shield" :size="15" /> {{ workbench.phase === 'TRIP' ? '行程提示' : '接驾提示' }}</p
            >
            <ul
              ><li v-for="tip in orderTips" :key="tip">{{ tip }}</li></ul
            >
          </div>

          <DevicePosition @update="onDeviceUpdate" />
          <RhButton
            v-if="workbench.primaryAction"
            id="driver-primary"
            :loading="workbench.actionPending"
            :disabled="workbench.primaryAction.disabled || position.sending"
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
    </section>
  </div>
</template>

<style scoped>
.heading .title,
.locate,
.details {
  display: flex;
  align-items: center;
  gap: 6px;
}
.locate,
.details,
.balance {
  color: var(--rh-primary-press);
  font-size: 13px;
  text-decoration: none;
}
.summary {
  background: var(--rh-bg-page);
  padding: 18px 18px 0;
  border-radius: var(--rh-radius-m);
}
.summary strong {
  display: block;
  font-size: 22px;
  margin-top: 5px;
  font-variant-numeric: tabular-nums;
}
.daily,
.vehicle {
  margin-top: 10px;
  font-size: 13px;
  flex-wrap: wrap;
}
.summary .vehicle {
  margin-top: 8px;
  color: var(--rh-text-2);
}
.summary .blocked {
  color: var(--rh-primary-press);
}
.cancel {
  font-size: 13px;
  padding: 8px 0;
  color: var(--rh-text-2);
}
.background-list a {
  color: inherit;
  text-underline-offset: 3px;
}
.city {
  width: 100%;
  margin-top: 16px;
  min-height: 46px;
  border-top: 1px dashed var(--rh-text-4);
  font-size: 13px;
}
.city b {
  margin-left: auto;
  max-width: 55%;
}
.background-list {
  display: grid;
  gap: 14px;
}
.background-list > div {
  border-block-start: 1px solid var(--rh-line);
  padding-top: 14px;
}
.balance {
  min-height: 40px;
  background: var(--rh-primary-weak);
  padding: 8px 12px;
  border-radius: 9px;
}
.background-list .row {
  font-size: 13px;
  margin-bottom: 8px;
}
.background-list .row > :first-child {
  flex: 1;
}
.dock,
.dock__order {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.dock {
  margin-top: auto;
}
.dock--active {
  margin-top: 0;
}
.dock--active .dock__order {
  padding: 14px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
}
.block-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--rh-text-2);
}
.order-progress,
.order-tips {
  padding: 12px 14px;
  background: var(--rh-bg-page);
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
  font-size: 13px;
}
.order-progress ol {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
}
.order-progress li {
  display: flex;
  align-items: center;
  gap: 5px;
  color: var(--rh-text-2);
}
.order-progress .dot {
  width: 18px;
  height: 18px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  border: 1px solid var(--rh-line);
  background: #fff;
}
.order-progress li.done {
  color: var(--rh-text-1);
}
.order-progress li.done .dot {
  background: var(--rh-success);
  border-color: var(--rh-success);
  color: #fff;
}
.order-progress li.current {
  color: var(--rh-primary-press);
  font-weight: 600;
}
.order-progress li.current .dot {
  background: var(--rh-primary-weak);
  border-color: var(--rh-primary);
}
.order-tips ul {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 6px;
  color: var(--rh-text-2);
  line-height: 1.6;
}
.dock__order-head {
  display: flex;
  align-items: center;
  gap: 10px;
  justify-content: space-between;
}
.dock__title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}
.trace-legend {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: 12px;
  color: #32628b;
}
.trace-legend i {
  display: inline-block;
  width: 16px;
  height: 4px;
  flex: 0 0 16px;
  border-radius: 2px;
  background: #32628b;
}
</style>

<style scoped>
.driving .order-tips,
.driving .dock__order-head small {
  display: none;
}
.driving #driver-primary {
  font-size: 24px;
  min-height: 76px;
}
.driving .dock__title,
.driving :deep(.rh-stops) {
  font-size: 21px;
  line-height: 1.45;
}
.driving .dock__order {
  border-left: 5px solid #15826d;
  padding-left: 12px;
}
</style>
