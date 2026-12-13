<script setup>
import { ref, onMounted } from 'vue'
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
  cities = ref([]),
  quote = ref(null),
  explanation = ref(null)
const order = ref(props.orderId || ''),
  saved = ref(''),
  choice = ref('WECHAT')
async function listCities(initial = false) {
  const list = await props.client.price('/cities')
  cities.value = list.filter((c) => c.enabled)
  if (initial) city.value = cities.value[0]?.code || ''
  if (city.value && !cities.value.some((item) => item.code === city.value)) {
    city.value = ''
    quote.value = null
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
async function quoteFare() {
  quote.value = null
  quote.value = await props.client.price('/quotes', 'POST', {
    cityCode: city.value,
    vehicleType: vehicle.value.trim(),
    routeId: route.value.trim(),
  })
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
      <form @submit.prevent="run(quoteFare)">
        <label
          >服务城市<select v-model="city" required :disabled="busy" @change="quote = null">
            <option disabled value="">请选择城市</option>
            <option v-for="c in cities" :key="c.code" :value="c.code">
              {{ c.name }}
            </option>
          </select></label
        >
        <label>车型<input v-model="vehicle" required /></label
        ><label>路线编号<input v-model="route" required /></label>
        <div class="actions">
          <button :disabled="busy || !city">获取报价</button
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
      <FareDetails v-if="quote" :fare="quote" />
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
