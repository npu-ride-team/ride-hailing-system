<script setup>
import { ref, onMounted, watch } from 'vue';
import LineIcon from './brand/LineIcon.vue';
import CitySearch from './components/CitySearch.vue';
import { useCityPages } from './cityPages.js';
import FareDetails from './components/FareDetails.vue';
import FareComparison from './components/FareComparison.vue';
import FareAssistant from './components/FareAssistant.vue';
import PaymentPanel from './components/PaymentPanel.vue';
import TripDownloads from './components/TripDownloads.vue';
import { channels, orderPath } from './api.js';
import { useAction } from './action.js';
const props = defineProps({ client: Object, orderId: String, active: { type: String, default: 'quote' } });
const { busy, failed, message, run } = useAction();
const city = ref(''),
  vehicle = ref('STANDARD'),
  route = ref(new URLSearchParams(location.search).get('routeId') || ''),
  quote = ref(null),
  explanation = ref(null);
const order = ref(props.orderId || props.client.lastPaymentOrder?.() || ''),
  saved = ref(''),
  choice = ref('WECHAT');
const { cities, page, load } = useCityPages(props.client, true);
async function listCities(selectFirst = false, next, query) {
  await load(next, query);
  if (selectFirst) city.value = cities.value[0]?.code || '';
  if (city.value && !cities.value.some((item) => item.code === city.value)) {
    city.value = '';
    throw new Error('原城市暂不可用，请重新选择服务城市');
  }
}
async function init() {
  const [, wallet] = await Promise.all([listCities(true), props.client.finance('/wallet')]);
  saved.value = wallet.defaultChannel || 'WECHAT';
  choice.value = saved.value;
}
onMounted(() => run(init));
const quoting = ref(false);
const quoteError = ref('');
const remaining = ref(null);
let revision = 0;
watch(
  [city, vehicle, route],
  () => {
    revision++;
    quote.value = null;
    quoting.value = false;
    quoteError.value = '';
  },
  { flush: 'sync' },
);

// Recalculate against the server deadline on resume, even after a suspended browser tab.
watch(
  quote,
  (fare, _, onCleanup) => {
    remaining.value = null;
    if (!fare?.expiresAt) return;
    const deadline = Date.parse(fare.expiresAt);
    let timer;
    function tick() {
      const ms = deadline - Date.now();
      remaining.value = ms > 0 ? Math.ceil(ms / 1000) : 0;
      clearTimeout(timer);
      if (remaining.value) timer = setTimeout(tick, ms % 1000 || 1000);
    }
    tick();
    document.addEventListener('visibilitychange', tick);
    onCleanup(() => {
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', tick);
    });
  },
  { flush: 'sync' },
);

async function quoteFare() {
  if (busy.value || quoting.value || !city.value) return;
  const request = ++revision;
  quoting.value = true;
  quoteError.value = '';
  quote.value = null;
  try {
    const fare = await props.client.price('/quotes', 'POST', {
      cityCode: city.value,
      vehicleType: vehicle.value.trim(),
      routeId: route.value.trim(),
    });
    if (revision === request) quote.value = fare;
  } catch (error) {
    if (revision === request) quoteError.value = error.message || '暂时无法获取报价';
  } finally {
    if (revision === request) quoting.value = false;
  }
}
async function getBill() {
  explanation.value = null;
  const requestedOrder = order.value;
  const result = await props.client.price(orderPath(requestedOrder) + '/fare-explanation');
  if (order.value === requestedOrder) explanation.value = result;
}
async function savePreference() {
  await props.client.finance('/preference', 'PUT', { channel: choice.value });
  saved.value = choice.value;
}
</script>
<template>
  <section v-show="active === 'quote'" class="quote" aria-label="车费试算">
    <div class="booking">
      <div class="booking-title">
        <h2><LineIcon name="navigate" />行程信息</h2>
        <details class="search">
          <summary><LineIcon name="search" />查找城市</summary>
          <CitySearch :busy="busy" @search="(query) => run(() => listCities(true, 0, query))" />
        </details>
      </div>
      <form @submit.prevent="quoteFare">
        <label class="pickup"
          >服务城市
          <select v-model="city" required :disabled="busy">
            <option disabled value="">请选择城市</option>
            <option v-for="c in cities" :key="c.code" :value="c.code">{{ c.name }}</option>
          </select>
        </label>
        <p v-if="!busy && !cities.length">本页无可用城市</p>
        <label class="drop"
          >路线编号
          <input v-model="route" name="routeId" required placeholder="输入选定的路线编号" />
        </label>
        <label class="model">
          <img src="./brand/car.webp" alt="" />
          <span>{{ vehicle.trim() === 'STANDARD' ? '车型　标准型' : '车型' }}</span>
          <input v-model="vehicle" name="vehicleType" required placeholder="输入车型编码" />
        </label>
        <button class="get-quote" :disabled="busy || !city || quoting">
          {{ quoting ? '报价中…' : remaining === 0 ? '重新报价' : '获取报价' }}<LineIcon name="arrow" />
        </button>
        <button type="button" class="secondary refresh" :disabled="busy" @click="run(listCities)">
          <LineIcon name="refresh" />刷新城市
        </button>
      </form>
      <div v-if="page || cities.length === 20" class="actions">
        <button class="text" :disabled="busy || !page" @click="run(() => listCities(true, page - 1))"
          >上一页城市</button
        >
        <small>第 {{ page + 1 }} 页</small>
        <button class="text" :disabled="busy || cities.length < 20" @click="run(() => listCities(true, page + 1))"
          >下一页城市</button
        >
      </div>
      <p v-if="quoteError" role="alert" class="error">{{ quoteError }}</p>
    </div>
    <div class="scene">
      <img src="./brand/xian.webp" alt="西安城墙与朱砂红出租车插画" />
      <div class="ticket">
        <FareDetails v-if="quote && remaining !== 0" ticket :fare="quote" :remaining="remaining" />
        <div v-else class="unticketed">
          <LineIcon name="bill" />
          <div>
            <b>预估车费</b>
            <p v-if="remaining === 0" role="status">报价已过期，请重新报价。</p>
            <p v-else>{{ quoting ? '正在计算车费…' : '获取报价后，这里会显示里程、时长和费用明细。' }}</p>
          </div>
        </div>
      </div>
    </div>
    <footer><LineIcon name="shield" /> 行程结束后按实际里程和时长结算</footer>
  </section>

  <section v-show="active === 'settings'" class="card preferences">
    <h2>默认支付方式</h2>
    <label v-for="(name, key) in channels" :key="key">
      <LineIcon :name="key === 'BALANCE' ? 'wallet' : 'card'" />
      {{ name }}
      <small v-if="saved === key">当前默认</small>
      <input v-model="choice" type="radio" name="channel" :value="key" :disabled="busy" />
    </label>
    <button :disabled="busy || choice === saved" @click="run(savePreference, '默认支付方式已保存')">保存设置</button>
  </section>

  <div v-show="active === 'bill'" class="grid bill">
    <section class="card">
      <h2><LineIcon name="bill" />实际账单</h2>
      <form aria-label="查询行程账单" @submit.prevent="run(getBill)">
        <label
          >订单编号
          <input
            v-model.trim="order"
            inputmode="numeric"
            placeholder="输入要查询的订单编号"
            @input="explanation = null"
            required
          />
        </label>
        <button :disabled="busy || !order">查询账单</button>
      </form>
      <FareComparison v-if="explanation" :explanation="explanation" />
      <FareAssistant v-if="explanation" :key="explanation.bill.id" :order="order" :client="client" />
      <TripDownloads v-if="explanation" :explanation="explanation" />
    </section>
    <PaymentPanel :key="order" :client="client" :order-id="order" :default-channel="saved" />
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在获取结果…' : message }}
  </p>
</template>
<style scoped>
.quote {
  display: grid;
  grid-template-columns: 39% minmax(0, 1fr);
  border: 1px solid var(--rh-line);
  border-radius: 16px;
  overflow: hidden;
  background: white;
  box-shadow: 0 8px 30px rgb(47 44 36 / 4%);
}
.booking {
  display: flex;
  flex-direction: column;
  padding: clamp(22px, 3vw, 38px);
  min-width: 0;
}
h2,
summary,
.get-quote,
.refresh,
.unticketed,
footer,
.preferences label {
  display: flex;
  align-items: center;
  gap: 8px;
}
.booking-title {
  position: relative;
  margin-bottom: 22px;
}
.booking h2 {
  font-size: 16px;
  margin: 0;
}
.search summary {
  position: absolute;
  right: 0;
  top: 2px;
  list-style: none;
  font-size: 13px;
}
.search summary::-webkit-details-marker {
  display: none;
}
.search summary:hover {
  color: var(--rh-primary-press);
}
.search svg,
.refresh svg,
footer svg {
  width: 15px;
}
.booking form {
  display: flex;
  flex: 1;
  flex-direction: column;
}
.booking label {
  position: relative;
  gap: 0;
  padding: 11px 18px 8px 38px;
  margin: 0;
  font-size: 12px;
  color: var(--rh-text-3);
  background: #f6f6f4;
}
.booking input,
.booking select {
  background-color: transparent;
  border: 0;
  border-radius: 2px;
  min-height: 31px;
  padding: 2px 0;
  font-size: 15px;
  font-weight: 600;
}
.pickup {
  border-radius: 11px 11px 0 0;
  border-bottom: 1px solid var(--rh-line);
}
.drop {
  border-radius: 0 0 11px 11px;
}
.pickup::before,
.drop::before {
  content: '';
  position: absolute;
  box-sizing: border-box;
  width: 10px;
  height: 10px;
  top: 44%;
  left: 16px;
  border: 3px solid var(--rh-success);
  border-radius: 50%;
}
.pickup::after {
  content: '';
  position: absolute;
  left: 20px;
  top: calc(44% + 14px);
  height: calc(100% - 19px);
  border-left: 1px dashed #aaafb2;
  z-index: 1;
}
.drop::before {
  border-radius: 2px;
  border-color: var(--rh-primary);
}
.booking .model {
  display: grid;
  grid-template-columns: 33% minmax(0, 1fr);
  align-items: center;
  margin: 18px 0;
  padding: 11px 18px;
  border: 1px solid #de826e;
  border-radius: 11px;
  background: var(--rh-primary-weak);
}
.model img {
  width: 88%;
  max-width: 92px;
  grid-row: span 2;
}
.booking .model input {
  font: 600 15px/1.4 var(--rh-number);
}
.get-quote {
  margin-top: auto;
  min-height: 48px;
  justify-content: center;
  font-size: 16px;
  font-weight: 600;
}
.booking .refresh {
  align-self: center;
  margin-top: 14px;
  padding: 3px 10px;
  font-size: 13px;
  color: var(--rh-text-2);
  border: 0;
}
.booking .error {
  margin-top: 12px;
  overflow-wrap: anywhere;
}
.scene {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  background: linear-gradient(#788c92 45%, #a8b1aa);
}
.scene > img {
  width: 100%;
  display: block;
}
.ticket {
  --gutter: clamp(12px, 2vw, 24px);
  background: white;
  border-radius: 15px;
  margin: 14px 6% 24px;
  padding: 0 var(--gutter) 12px;
  box-shadow: 0 7px 22px rgb(26 39 45 / 11%);
  overflow-wrap: anywhere;
}
.unticketed {
  gap: 16px;
  min-height: 130px;
  padding-top: 12px;
}
.unticketed p {
  margin-top: 4px;
  font-size: 13px;
  color: var(--rh-text-3);
}
.unticketed svg {
  width: 30px;
  height: 30px;
  flex-shrink: 0;
  color: var(--rh-primary);
}
footer {
  grid-column: 1 / -1;
  padding: 12px 3%;
  font-size: 13px;
  color: var(--rh-text-2);
  border-top: 1px solid var(--rh-line);
}
.preferences {
  max-width: 510px;
  margin: auto;
}
.preferences label {
  cursor: pointer;
  font-size: 15px;
  padding: 14px;
  border-radius: 10px;
  border: 1px solid var(--rh-line);
}
.preferences label:has(:checked) {
  border-color: var(--rh-primary);
  background: var(--rh-primary-weak);
}
.preferences input {
  width: 18px;
  min-height: 18px;
  margin-left: auto;
  accent-color: var(--rh-primary);
}
.preferences button {
  margin-top: 6px;
  width: 100%;
}
.bill form {
  display: flex;
  gap: 12px;
  align-items: end;
}
.bill form label {
  flex: 1;
  margin: 0;
}
@media (max-width: 780px) {
  .quote {
    grid-template-columns: 100%;
  }
  .booking {
    padding: 18px;
  }
  .booking-title {
    margin-bottom: 12px;
  }
  .booking label {
    padding-block: 6px;
  }
  .booking .model {
    margin: 10px 0;
  }
  .booking .refresh {
    margin-top: 6px;
  }
  .booking input,
  .booking select {
    font-size: 16px;
  }
  .ticket {
    margin: 10px 4% 15px;
  }
  .unticketed {
    min-height: 94px;
  }
  footer {
    padding: 9px 16px;
    font-size: 12px;
  }
}
</style>
