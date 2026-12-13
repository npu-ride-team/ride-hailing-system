<script setup>
import { ref, onMounted, watch } from 'vue'
import CitySearch from './components/CitySearch.vue'
import { useCityPages } from './cityPages.js'
import FareDetails from './components/FareDetails.vue'
import FareComparison from './components/FareComparison.vue'
import FareAssistant from './components/FareAssistant.vue'
import PaymentPanel from './components/PaymentPanel.vue'
import TripDownloads from './components/TripDownloads.vue'
import { channels, orderPath } from './api.js'
import { useAction } from './action.js'
const props = defineProps({ client: Object, orderId: String })
const { busy, failed, message, run } = useAction()
const city = ref(''),
  vehicle = ref('STANDARD'),
  route = ref(new URLSearchParams(location.search).get('routeId') || ''),
  quote = ref(null),
  explanation = ref(null)
const order = ref(props.orderId || props.client.lastPaymentOrder?.() || ''),
  saved = ref(''),
  choice = ref('WECHAT')
const { cities, page, load } = useCityPages(props.client, true)
async function listCities(selectFirst = false, next, query) {
  await load(next, query)
  if (selectFirst) city.value = cities.value[0]?.code || ''
  if (city.value && !cities.value.some((item) => item.code === city.value)) {
    city.value = ''
    throw new Error('原城市暂不可用，请重新选择服务城市')
  }
}
async function init() {
  const [, wallet] = await Promise.all([
    listCities(true),
    props.client.finance('/wallet'),
  ])
  saved.value = wallet.defaultChannel || 'WECHAT'
  choice.value = saved.value
}
onMounted(() => run(init))
const quoting = ref(false)
const quoteError = ref('')
const remaining = ref(null)
let revision = 0
watch([city, vehicle, route], () => {
  revision++
  quote.value = null
  quoting.value = false
  quoteError.value = ''
}, { flush: 'sync' })

// Recalculate against the server deadline on resume, even after a suspended browser tab.
watch(quote, (fare, _, onCleanup) => {
  remaining.value = null
  if (!fare?.expiresAt) return
  const deadline = Date.parse(fare.expiresAt)
  let timer
  function tick() {
    const ms = deadline - Date.now()
    remaining.value = ms > 0 ? Math.ceil(ms / 1000) : 0
    clearTimeout(timer)
    if (remaining.value) timer = setTimeout(tick, ms % 1000 || 1000)
  }
  tick()
  document.addEventListener('visibilitychange', tick)
  onCleanup(() => {
    clearTimeout(timer)
    document.removeEventListener('visibilitychange', tick)
  })
}, { flush: 'sync' })

async function quoteFare() {
  if (busy.value || quoting.value || !city.value) return
  const request = ++revision
  quoting.value = true
  quoteError.value = ''
  quote.value = null
  try {
    const fare = await props.client.price('/quotes', 'POST', {
      cityCode: city.value,
      vehicleType: vehicle.value.trim(),
      routeId: route.value.trim(),
    })
    if (revision === request) quote.value = fare
  } catch (error) {
    if (revision === request) quoteError.value = error.message || '暂时无法获取报价'
  } finally {
    if (revision === request) quoting.value = false
  }
}
async function getBill() {
  explanation.value = null
  const requestedOrder = order.value
  const result = await props.client.price(orderPath(requestedOrder) + '/fare-explanation')
  if (order.value === requestedOrder) explanation.value = result
}
async function savePreference() {
  await props.client.finance('/preference', 'PUT', { channel: choice.value })
  saved.value = choice.value
}
</script>
<template>
  <div class="grid">
    <section class="card">
      <h2>预估车费</h2>
      <CitySearch :busy="busy" @search="(query) => run(() => listCities(true, 0, query))" />
      <form @submit.prevent="quoteFare">
        <label
          >服务城市<select v-model="city" required :disabled="busy">
            <option disabled value="">请选择城市</option>
            <option v-for="c in cities" :key="c.code" :value="c.code">
              {{ c.name }}
            </option>
          </select></label
        >
        <p v-if="!busy && !cities.length">本页无可用城市</p>
        <label>车型<input v-model="vehicle" required /></label
        ><label>路线编号<input v-model="route" required /></label>
        <div class="actions">
          <button :disabled="busy || !city || quoting">
            {{ quoting ? '报价中…' : remaining === 0 ? '重新报价' : '获取报价' }}
          </button
          ><button
            type="button"
            class="secondary"
            :disabled="busy"
            @click="run(listCities)"
          >
            刷新城市
          </button>
        </div>
      </form>
      <div v-if="page || cities.length === 20" class="actions">
        <button class="secondary" :disabled="busy || !page"
          @click="run(() => listCities(true, page - 1))">上一页城市</button>
        <span>第 {{ page + 1 }} 页</span>
        <button class="secondary" :disabled="busy || cities.length < 20"
          @click="run(() => listCities(true, page + 1))">下一页城市</button>
      </div>
      <p v-if="quoteError" role="alert" class="error">{{ quoteError }}</p>
      <p v-else-if="remaining === 0" role="status">报价已过期，请重新报价。</p>
      <template v-else-if="quote">
        <p v-if="remaining" role="timer">报价剩余 {{ remaining }} 秒</p>
        <FareDetails :fare="quote" />
      </template>
    </section>
    <section class="card">
      <h2>支付设置</h2>
      <label
        >默认方式<select v-model="choice">
          <option v-for="(v, k) in channels" :key="k" :value="k">
            {{ v }}
          </option>
        </select></label
      ><button
        :disabled="busy"
        @click="run(savePreference, '默认支付方式已保存')"
      >
        保存设置
      </button>
    </section>
    <section class="card">
      <h2>实际账单</h2>
      <label
        >订单编号<input
          v-model.trim="order"
          inputmode="numeric"
          @input="explanation = null"
          required /></label
      ><button :disabled="busy || !order" @click="run(getBill)">查询账单</button
      ><FareComparison v-if="explanation" :explanation="explanation" />
      <FareAssistant v-if="explanation" :key="explanation.bill.id" :order="order" :client="client" />
      <TripDownloads v-if="explanation" :explanation="explanation" />
    </section>
    <PaymentPanel
      :key="order"
      :client="client"
      :order-id="order"
      :default-channel="saved"
    />
  </div>
  <p class="notice" role="status" :class="{ error: failed }">
    {{ busy ? '正在获取结果…' : message }}
  </p>
</template>
