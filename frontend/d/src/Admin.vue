<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { money, orderPath, parseFen, withdrawalStatus } from './api.js'
import FareDetails from './components/FareDetails.vue'
import PricePolicies from './components/PricePolicies.vue'
import FinanceReview from './components/FinanceReview.vue'
import FinanceDashboard from './components/FinanceDashboard.vue'
import FinanceIncidents from './components/FinanceIncidents.vue'
import RefundPanel from './components/RefundPanel.vue'
import { useAction } from './action.js'
const props = defineProps({ client: Object, orderId: String })
const section = ref('pricing'),
  order = ref(props.orderId || ''),
  city = reactive({ code: '', name: '', enabled: true }),
  cities = ref([]),
  page = ref(0),
  sort = ref('code')
const rule = reactive({
    cityCode: '',
    vehicleType: 'STANDARD',
    baseFen: 1000,
    includedMeters: 3000,
    perKmFen: 200,
    perMinuteFen: 10,
  }),
  rules = ref([]),
  bill = ref(null)
const password = ref(''),
  paymentId = ref(''),
  withdrawals = ref([]),
  differences = ref(null),
  payee = ref(''),
  topup = ref(''),
  topped = ref(false)
const { busy, failed, message, run } = useAction()
const submittedStop = ref('')
const selectedCity = computed(() =>
  cities.value.find((item) => item.code === city.code),
)
const checkingCity = computed(
  () => !!submittedStop.value || selectedCity.value?.status === 'CHECKING',
)
function cityLabel(item) {
  if (item.status === 'CHECKING' || item.code === submittedStop.value)
    return '停用核验中'
  return item.enabled ? '开通' : '停用'
}
async function listCities() {
  const wasChecking = selectedCity.value?.status === 'CHECKING'
  cities.value = await props.client.price(
    '/cities?page=' + page.value + '&size=20&sort=' + sort.value,
  )
  if (selectedCity.value) city.enabled = selectedCity.value.enabled
  else if (wasChecking) Object.assign(city, { code: '', name: '', enabled: true })
}
onMounted(() => run(listCities))
function changeSort() {
  page.value = 0
  return run(listCities)
}
function editCity({ code, name, enabled }) {
  Object.assign(city, { code, name, enabled })
  rule.cityCode = code
  rules.value = []
}
async function movePage(change) {
  const prior = page.value
  page.value += change
  try {
    await listCities()
  } catch (e) {
    page.value = prior
    throw e
  }
}
async function saveCity() {
  if (checkingCity.value) return
  if (
    !city.enabled &&
    !window.confirm(
      '确认停用 ' + city.name + '？系统将检查订单、司机及车辆占用。',
    )
  )
    return
  if (!city.enabled) submittedStop.value = city.code
  try {
    await props.client.price('/cities', 'POST', { ...city })
  } catch (error) {
    // Another admin may have started a check since this page last loaded.
    try {
      await listCities()
    } catch {
      throw new Error(error.message + '。城市状态未更新，请稍后刷新。')
    }
    throw error
  } finally {
    submittedStop.value = ''
  }
  await listCities()
}
async function listRules() {
  rules.value = await props.client.price(
    '/rules?cityCode=' + encodeURIComponent(rule.cityCode.trim()),
  )
}
async function publish() {
  await props.client.price('/rules', 'POST', { ...rule })
  await listRules()
}
async function settle() {
  bill.value = null
  bill.value = await props.client.price(
    orderPath(order.value) + '/bill',
    'POST',
  )
}
async function financeAction(path, data) {
  if (!password.value) throw new Error('请填写资金操作二次验证密码')
  try {
    return await props.client.finance(path, 'POST', {
      ...data,
      password: password.value,
    })
  } finally {
    password.value = ''
  }
}
async function listWithdrawals() {
  withdrawals.value = await props.client.finance('/withdrawals')
}
async function review(id, approved) {
  await financeAction('/withdrawals/' + encodeURIComponent(id) + '/review', {
    approved,
  })
  await listWithdrawals()
}
async function resolve(approved) {
  await financeAction(
    '/payments/' + encodeURIComponent(paymentId.value.trim()) + '/resolve',
    { approved },
  )
}
async function credit() {
  await financeAction('/topups', {
    ownerId: Number(payee.value),
    amountFen: parseFen(topup.value),
    requestKey: props.client.requestKey('/topups/' + payee.value),
  })
  topped.value = true
}
function nextTopup() {
  props.client.newIntent('/topups/' + payee.value)
  topped.value = false
  topup.value = ''
}
</script>
<template>
  <nav class="tabs" aria-label="管理功能">
    <button
      :class="{ selected: section === 'pricing' }"
      @click="section = 'pricing'"
    >
      城市与计价</button
    ><button
      :class="{ selected: section === 'finance' }"
      @click="section = 'finance'"
    >
      资金审核
    </button>
    <button
      :class="{ selected: section === 'review' }"
      @click="section = 'review'"
    >
      资金核查
    </button>
    <button :class="{ selected: section === 'dashboard' }" @click="section = 'dashboard'">
      财务报表
    </button>
    <button :class="{ selected: section === 'incidents' }" @click="section = 'incidents'">
      异常处理
    </button>
  </nav>
  <div v-if="section === 'pricing'" class="grid">
    <section class="card">
      <h2>服务城市</h2>
      <form @submit.prevent="run(saveCity)">
        <label>城市编码<input v-model.trim="city.code" :disabled="busy" required /></label>
        <label>城市名称<input v-model.trim="city.name" :disabled="busy || checkingCity" required /></label>
        <p v-if="checkingCity" role="status">停用核验中</p>
        <label v-else
          >状态<select v-model="city.enabled" :disabled="busy">
            <option :value="true">开通</option>
            <option :value="false">停用</option>
          </select></label
        ><button :disabled="busy || checkingCity">保存城市</button>
      </form>
      <label
        >排序<select
          v-model="sort"
          :disabled="busy"
          @change="changeSort"
        >
          <option value="code">按编码</option>
          <option value="name">按名称</option>
        </select></label
      >
      <ul>
        <li v-for="c in cities" :key="c.code">
          <button
            class="text"
            :disabled="busy"
            @click="editCity(c)"
          >
            {{ c.name }} · {{ c.code }} · {{ cityLabel(c) }}
          </button>
        </li>
      </ul>
      <p v-if="!cities.length">本页无城市</p>
      <div class="actions">
        <button class="secondary" :disabled="busy" @click="run(listCities)">刷新城市</button>
        <button
          class="secondary"
          :disabled="busy || !page"
          @click="run(() => movePage(-1))"
        >
          上一页</button
        ><span>第 {{ page + 1 }} 页</span
        ><button
          class="secondary"
          :disabled="busy || cities.length < 20"
          @click="run(() => movePage(1))"
        >
          下一页
        </button>
      </div>
    </section>
    <section class="card">
      <h2>价格规则</h2>
      <form @submit.prevent="run(publish, '价格规则已发布')">
        <label
          >城市编码<input
            v-model.trim="rule.cityCode"
            required
            @input="rules = []" /></label
        ><label>车型<input v-model.trim="rule.vehicleType" required /></label>
        <div class="fields">
          <label
            >起步价（分）<input
              type="number"
              min="0"
              step="1"
              v-model.number="rule.baseFen"
              required /></label
          ><label
            >含里程（米）<input
              type="number"
              min="0"
              step="1"
              v-model.number="rule.includedMeters"
              required /></label
          ><label
            >每公里（分）<input
              type="number"
              min="0"
              step="1"
              v-model.number="rule.perKmFen"
              required /></label
          ><label
            >每分钟（分）<input
              type="number"
              min="0"
              step="1"
              v-model.number="rule.perMinuteFen"
              required
          /></label>
        </div>
        <div class="actions">
          <button :disabled="busy">发布新版本</button
          ><button
            class="secondary"
            type="button"
            :disabled="busy || !rule.cityCode"
            @click="run(listRules)"
          >
            查询历史版本
          </button>
        </div>
      </form>
      <ul>
        <li v-for="r in rules" :key="r.id">
          <b>{{ r.vehicleType }} · 版本 {{ r.version ?? r.ruleVersion }}</b
          ><small
            >起步 {{ money(r.baseFen) }} · {{ r.includedMeters }} 米 · 每公里
            {{ money(r.perKmFen) }} · 每分钟 {{ money(r.perMinuteFen) }}</small
          >
        </li>
      </ul>
    </section>
    <section class="card">
      <h2>行程结算</h2>
      <form @submit.prevent="run(settle)">
        <label
          >已完成行程的订单编号<input
            v-model.trim="order"
            @input="bill = null"
            required
            inputmode="numeric" /></label
        ><button :disabled="busy">按实际行程出账</button>
      </form>
      <FareDetails v-if="bill" :fare="bill" />
    </section>
    <PricePolicies :client="client" :rate="rule" @changed="run(listRules)" />
  </div>
  <div v-else-if="section === 'finance'">
    <label class="order-selector"
      >订单编号<input v-model.trim="order" inputmode="numeric"
    /></label>
    <div class="grid">
      <RefundPanel :key="order" :client="client" :order-id="order" />
      <section class="card">
        <h2>资金审核</h2>
        <label
          >资金操作二次验证密码<input
            v-model="password"
            autocomplete="current-password"
            type="password" /></label
        ><label>未知支付单号<input v-model.trim="paymentId" /></label>
        <div class="actions">
          <button
            :disabled="busy || !paymentId"
            @click="run(() => resolve(true), '支付已确认成功')"
          >
            核实成功</button
          ><button
            class="secondary"
            :disabled="busy || !paymentId"
            @click="run(() => resolve(false), '支付已确认失败')"
          >
            核实失败
          </button>
        </div>
        <h3>提现审核</h3>
        <button
          class="secondary"
          :disabled="busy"
          @click="run(listWithdrawals)"
        >
          查询申请
        </button>
        <ul>
          <li v-for="w in withdrawals" :key="w.id">
            <b>{{ money(w.amountFen) }} · {{ withdrawalStatus(w.status) }}</b
            ><small>{{ w.id }}</small>
            <div class="actions" v-if="w.status === 'PENDING'">
              <button :disabled="busy" @click="run(() => review(w.id, true))">
                批准</button
              ><button
                class="secondary"
                :disabled="busy"
                @click="run(() => review(w.id, false))"
              >
                驳回
              </button>
            </div>
          </li>
        </ul>
      </section>
      <section class="card">
        <h2>钱包对账</h2>
        <button
          :disabled="busy"
          @click="
            run(async () => {
              differences = await client.finance('/reconciliation')
            })
          "
        >
          核对余额与流水
        </button>
        <p v-if="differences?.length === 0">本次核对无差额</p>
        <ul v-if="differences?.length">
          <li v-for="r in differences" :key="r.ownerId">
            账户 {{ r.ownerId }} · 差额 {{ money(r.differenceFen) }}
          </li>
        </ul>
      </section>
      <section class="card">
        <h2>模拟充值</h2>
        <form @submit.prevent="run(credit, '模拟充值已登记')">
          <label
            >用户编号<input
              v-model="payee"
              required
              type="number"
              min="1" /></label
          ><label
            >金额（元）<input
              v-model="topup"
              required
              inputmode="decimal" /></label
          ><button :disabled="busy">确认充值</button
          ><button
            v-if="topped"
            type="button"
            class="secondary"
            @click="nextTopup"
          >
            开始另一笔充值
          </button>
        </form>
      </section>
    </div>
  </div>
  <FinanceDashboard v-else-if="section === 'dashboard'" :client="client" />
  <FinanceIncidents v-else-if="section === 'incidents'" :client="client" />
  <FinanceReview v-else :client="client" />
  <p v-if="section === 'pricing' || section === 'finance'" class="notice" role="status" :class="{ error: failed }">
    {{ submittedStop ? '正在核验订单、司机及车辆占用…' : busy ? '正在获取结果…' : message }}
  </p>
</template>
