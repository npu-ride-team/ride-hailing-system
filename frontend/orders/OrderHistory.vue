<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { get, humanize } from '@rh/api';
import { cancelRide, channels, dateText, money, pay, type Ride } from './orders';

const props = defineProps<{ admin?: boolean; driver?: boolean }>();
const filters = reactive({ statusGroup: 'ALL', orderNo: '', startDate: '', endDate: '', passenger: '', driver: '' });
const groups = { ALL:'全部状态', PENDING:'待接单', ACCEPTED:'接驾中', IN_PROGRESS:'进行中', UNPAID:'待付款', PAID:'支付完成', CANCELLED:'已取消' };
const actions: Record<string,string> = {
  NO_DRIVER_AVAILABLE:'暂无可用司机', CREATE:'创建订单', accept:'司机接单', depart:'出发接驾', arrive:'到达上车点', start:'开始行程',
  finish:'到达目的地', 'request-payment':'发起收款', PAYMENT_CONFIRMED:'支付成功', pay:'已支付',
  REFUND_CONFIRMED:'退款成功', cancel:'已取消',
};
const list = ref<Ride[]>([]);
const selected = ref<Ride>();
const page = ref(1);
const total = ref(0);
const more = ref(false);
const busy = ref(false);
const error = ref('');
const channel = ref('ALIPAY');

async function load(target = 1) {
  const params = Object.fromEntries(Object.entries(filters).filter(([, value]) => value));
  const data = await get<{ items: Ride[]; hasMore: boolean; total: number }>(
    props.admin ? '/dev-api/order/list' : '/api/order/get-all-orders', { ...params, page: target, size: 10 });
  list.value = data.items;
  total.value = data.total;
  page.value = target;
  more.value = data.hasMore;
  selected.value = undefined;
}
async function open(id: string) {
  selected.value = await get<Ride>(props.admin ? '/dev-api/order/detail' : '/api/order/' + id + '/detail', { orderId: id });
}
async function run(task: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try { await task(); }
  catch (e) { error.value = humanize(e); }
  finally { busy.value = false; }
}
async function change(ride: Ride, payment: boolean) {
  if (payment) await pay(ride, channel.value);
  else if (!await cancelRide(ride, props.admin, props.admin || (props.driver && ride.status >= 3))) return;
  await load(page.value);
  await open(ride.orderId);
}
onMounted(() => run(() => load()));
</script>

<template>
  <section class="history">
    <header>
      <h1>{{ admin ? '订单管理' : '我的行程' }}</h1>
      <router-link v-if="!admin" :to="driver ? '/workbench' : '/'">{{ driver ? '回工作台' : '返回叫车' }}</router-link>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <article v-if="selected">
      <header>
        <button :disabled="busy" @click="run(() => load(page))">‹ 返回列表</button>
        <button :disabled="busy" @click="run(() => open(selected!.orderId))">刷新详情</button>
      </header>
      <h2>#{{ selected.orderId }} · {{ selected.statusName }}</h2>
      <strong>{{ selected.originAddress }} → {{ selected.destAddress }}</strong>
      <router-link v-if="!admin && !driver" :to="'/order/' + selected.orderId">查看行程轨迹 ›</router-link>
      <p>{{ dateText(selected.createdAt) }} · {{ selected.distanceMeters / 1000 }} 公里</p>
      <p>乘客 {{ selected.passengerName || selected.passengerId }}　司机 {{ selected.driverName || selected.driverId || '未接单' }}</p>
      <p>{{ selected.status === 9 ? '取消费用 ¥0.00' : (selected.status < 6 ? '预估 ' : '行程费用 ') + money(selected.amountFen) }}</p>
      <p v-if="selected.routeId" class="sub">{{ selected.routeId.startsWith('demo-') ? '演示路线' : '规划路线' }} · 按绑定路线里程和时长结算 · {{ selected.durationMinutes }} 分钟</p>
      <p v-if="selected.cancellation?.reason">取消原因 · {{ selected.cancellation.reason }}</p>
      <p v-for="p in selected.payments" :key="p.id">模拟支付 · {{ channels[p.channel] }} ¥{{ p.amount }} · {{ p.status }}<br/>凭证 {{ p.id }}</p>
      <p v-for="r in selected.refunds" :key="r.id">退款 ¥{{ r.amount }} · {{ r.status }}<br/>凭证 {{ r.id }}</p>
      <button v-if="selected.canCancel" :disabled="busy" @click="run(() => change(selected!, false))">{{ admin ? '异常取消并记录原因' : '免费取消' }}</button>
      <div v-if="!admin && !driver && selected.status === 7">
        <p v-if="!selected.routeId">旧版演示订单，仅模拟付款，不计入钱包</p>
        <select v-else v-model="channel" aria-label="支付方式"><option v-for="(label,c) in channels" :key="c" :value="c">{{ label }}</option></select>
        <button class="go" :disabled="busy" @click="run(() => change(selected!, true))">模拟支付</button>
      </div>
      <ol><li v-for="(e,i) in selected.events" :key="i">{{ actions[e.action] || e.action }}　<small>{{ dateText(e.created_at) }}</small></li></ol>
    </article>
    <template v-else>
      <form @submit.prevent="run(() => load())">
        <select v-model="filters.statusGroup" aria-label="状态"><option v-for="(label,key) in groups" :key="key" :value="key">{{ label }}</option></select>
        <input v-model="filters.orderNo" placeholder="订单号" inputmode="numeric" pattern="[0-9]+" />
        <input v-if="admin" v-model.trim="filters.passenger" placeholder="乘客账号" />
        <input v-if="admin" v-model.trim="filters.driver" placeholder="司机账号" />
        <input v-model="filters.startDate" type="date" aria-label="开始日期" />
        <input v-model="filters.endDate" type="date" aria-label="结束日期" />
        <button class="go" :disabled="busy">查询</button>
      </form>
      <p class="sub">{{ admin ? '全部订单' : '近 12 个月' }} · 共 {{ total }} 条</p>
      <p v-if="!busy && !list.length && !error">暂无符合条件的订单</p>
      <button v-for="ride in list" :key="ride.orderId" class="trip" :disabled="busy" @click="run(() => open(ride.orderId))">
        <span><small>#{{ ride.orderId }}　{{ dateText(ride.createdAt) }}</small>
          <strong>{{ ride.originAddress }} → {{ ride.destAddress }}</strong>
          <small v-if="admin">乘客 {{ ride.passengerName }} · 司机 {{ ride.driverName || '未接单' }}</small>
        </span>
        <span>{{ ride.statusName }} ›<b v-if="ride.status !== 9">{{ money(ride.amountFen) }}</b></span>
      </button>
      <footer>
        <button :disabled="page === 1 || busy" @click="run(() => load(page - 1))">上一页</button>
        {{ page }}
        <button :disabled="!more || busy" @click="run(() => load(page + 1))">下一页</button>
      </footer>
    </template>
  </section>
</template>

<style scoped>
.history { background: white; width: min(100%, 1000px); margin: 0 auto; padding: clamp(16px,3vw,32px); min-width: 0; overflow-wrap: anywhere; color: var(--rh-text-1); font-size: 14px; line-height: 1.65; }
header, form, footer, .trip { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
form,footer { flex-wrap: wrap; justify-content: flex-start; margin: 18px 0; }
h1 { font-size: 22px; margin: 0; }
h2 { margin: 20px 0 6px; font-size: 19px; }
p { margin: 9px 0; }
a,.error { color: var(--rh-primary); }
button,select,input { font: inherit; background: white; color: inherit; border: 1px solid var(--rh-line); border-radius: 8px; padding: 8px 12px; min-width: 0; }
input { width: 150px; flex: 1 1 130px; }
button:disabled { opacity: .48; }
.go { background: var(--rh-primary); color: white; }
article { margin-top: 18px; }
.trip { text-align: left; width: 100%; padding: 16px 0; border: 0; border-bottom: 1px solid var(--rh-line); border-radius: 0; }
.trip span:last-child { text-align: right; flex: none; }
.trip strong,.trip b { display: block; font-size: 16px; margin-top: 4px; }
small,.sub { color: var(--rh-text-2); font-size: 13px; }
ol { padding: 8px 20px; line-height: 2; }
li::marker { color: var(--rh-primary); }
</style>
