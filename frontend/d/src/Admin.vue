<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { money, orderPath, parseFen, withdrawalStatus } from './api.js'
import FareDetails from './components/FareDetails.vue'
import PricePolicies from './components/PricePolicies.vue'
import RuleHistory from './components/RuleHistory.vue'
import CitySearch from './components/CitySearch.vue'
import { useCityPages } from './cityPages.js'
import FinanceReview from './components/FinanceReview.vue'
import FinanceDashboard from './components/FinanceDashboard.vue'
import FinanceIncidents from './components/FinanceIncidents.vue'
import RefundPanel from './components/RefundPanel.vue'
import WithdrawalList from './components/WithdrawalList.vue'
import { useAction } from './action.js'
import LineIcon from './brand/LineIcon.vue'
import './brand/admin.css'

const menus = [
  { key: 'pricing', label: '城市与计价', group: '运营' },
  { key: 'finance', label: '资金审核', group: '财务' },
  { key: 'review', label: '资金核查' },
  { key: 'dashboard', label: '财务报表' },
  { key: 'incidents', label: '异常处理' },
]

const props = defineProps({ client: Object, orderId: String })
const section = ref('pricing'),
  order = ref(props.orderId || ''),
  city = reactive({ code: '', name: '', enabled: true })
const { cities, page, sort, load } = useCityPages(props.client)
const rule = reactive({
    cityCode: '',
    vehicleType: 'STANDARD',
    baseFen: 1000,
    includedMeters: 3000,
    perKmFen: 200,
    perMinuteFen: 10,
  }),
  history = ref(null),
  bill = ref(null)
const password = ref(''),
  paymentId = ref(''),
  withdrawals = ref(null),
  reviewed = ref(null),
  differences = ref(null),
  payee = ref(''),
  topup = ref(''),
  topped = ref(false)
const { busy, failed, message, run } = useAction()
const submittedStop = ref('')
const selectedCity = computed(() => cities.value.find((item) => item.code === city.code))
const checkingCity = computed(() => !!submittedStop.value || selectedCity.value?.status === 'CHECKING')
function cityLabel(item) {
  if (item.status === 'CHECKING' || item.code === submittedStop.value) return '停用核验中'
  return item.enabled ? '开通' : '停用'
}
async function listCities(next, query) {
  const wasChecking = selectedCity.value?.status === 'CHECKING'
  await load(next, query)
  if (selectedCity.value) city.enabled = selectedCity.value.enabled
  else if (wasChecking) Object.assign(city, { code: '', name: '', enabled: true })
}
onMounted(() => run(listCities))
function editCity({ code, name, enabled }) {
  Object.assign(city, { code, name, enabled })
  rule.cityCode = code
}
async function saveCity() {
  if (checkingCity.value) return
  if (!city.enabled && !window.confirm('确认停用 ' + city.name + '？系统将检查订单、司机及车辆占用。')) return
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
async function publish() {
  await props.client.price('/rules', 'POST', { ...rule })
  history.value?.reload()
}
async function settle() {
  bill.value = null
  bill.value = await props.client.price(orderPath(order.value) + '/bill', 'POST')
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
async function review(id, approved) {
  reviewed.value = null
  reviewed.value = await financeAction('/withdrawals/' + encodeURIComponent(id) + '/review', {
    approved,
  })
  await withdrawals.value?.refresh()
}
async function resolve(approved) {
  await financeAction('/payments/' + encodeURIComponent(paymentId.value.trim()) + '/resolve', { approved })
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
  <div class="xj-console">
    <nav aria-label="管理功能">
      <template v-for="item in menus" :key="item.key">
        <span class="nav-label" v-if="item.group">{{ item.group }}</span>
        <button :aria-current="section === item.key ? 'page' : undefined" @click="section = item.key">
          <LineIcon :name="item.key" />{{ item.label }}
        </button>
      </template>
    </nav>
    <div class="workspace">
      <div v-if="section === 'pricing'" class="grid pricing">
        <section class="card">
          <div class="tools">
            <h2>服务城市</h2>
            <button class="text" :disabled="busy" @click="run(listCities)">
              <LineIcon name="refresh" />刷新城市
            </button>
          </div>
          <div class="filter">
            <CitySearch :busy="busy" @search="(query) => run(() => listCities(0, query))" />
            <select v-model="sort" aria-label="排序" :disabled="busy" @change="run(() => listCities(0))">
              <option value="code">按编码</option>
              <option value="name">按名称</option>
            </select>
          </div>
          <ul class="cities" aria-label="城市列表">
            <li v-for="c in cities" :key="c.code">
              <button
                :disabled="busy"
                :aria-label="[c.name, c.code, cityLabel(c)].join(' · ')"
                :aria-pressed="city.code === c.code"
                @click="editCity(c)"
              >
                <strong>{{ c.name }}</strong>
                <span>{{ c.code }}</span>
                <span class="state" :class="{ active: cityLabel(c) === '开通' }">{{ cityLabel(c) }}</span>
              </button>
            </li>
          </ul>
          <p v-if="!cities.length" class="meta">本页无城市</p>
          <div class="paging">
            <span>第 {{ page + 1 }} 页</span>
            <button class="secondary" :disabled="busy || !page" @click="run(() => listCities(page - 1))">
              上一页
            </button>
            <button
              class="secondary"
              :disabled="busy || cities.length < 20"
              @click="run(() => listCities(page + 1))"
            >
              下一页
            </button>
          </div>
          <form @submit.prevent="run(saveCity)">
            <div class="fields">
              <label
                >城市编码<input v-model.trim="city.code" placeholder="输入编码" :disabled="busy" required
              /></label>
              <label
                >城市名称<input
                  v-model.trim="city.name"
                  placeholder="输入名称"
                  :disabled="busy || checkingCity"
                  required
              /></label>
            </div>
            <div class="fields save">
              <p v-if="checkingCity" role="status">停用核验中</p>
              <label v-else
                >状态
                <select v-model="city.enabled" :disabled="busy">
                  <option :value="true">开通</option>
                  <option :value="false">停用</option>
                </select>
              </label>
              <button :disabled="busy || checkingCity">保存城市</button>
            </div>
          </form>
        </section>
        <div class="rates">
          <section class="card">
            <h2>价格规则</h2>
            <form @submit.prevent="run(publish, '价格规则已发布')">
              <div class="fields">
                <label
                  >城市编码<input v-model.trim="rule.cityCode" placeholder="选择或输入城市编码" required
                /></label>
                <label>车型<input v-model.trim="rule.vehicleType" required /></label>
              </div>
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
                  :disabled="busy || !rule.cityCode || !rule.vehicleType || history?.loading"
                  @click="history.reload()"
                >
                  查询历史版本
                </button>
              </div>
            </form>
            <RuleHistory
              ref="history"
              :key="rule.cityCode + ':' + rule.vehicleType"
              :client="client"
              :city-code="rule.cityCode"
              :vehicle-type="rule.vehicleType"
            />
          </section>
          <PricePolicies :client="client" :rate="rule" @changed="history?.reload()" />
        </div>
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
      </div>
      <div v-else-if="section === 'finance'" class="grid">
        <div class="refund">
          <label
            >订单编号<input v-model.trim="order" placeholder="输入需退款的订单号" inputmode="numeric"
          /></label>
          <RefundPanel :key="order" :client="client" :order-id="order" />
        </div>
        <section class="card">
          <h2>资金审核</h2>
          <label
            >资金操作二次验证密码<input
              v-model="password"
              autocomplete="current-password"
              type="password" /></label
          ><label>未知支付单号<input v-model.trim="paymentId" /></label>
          <div class="actions">
            <button :disabled="busy || !paymentId" @click="run(() => resolve(true), '支付已确认成功')">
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
          <p v-if="reviewed" role="status">
            上次审核结果 · {{ money(reviewed.amountFen) }} · {{ withdrawalStatus(reviewed.status) }}
            <small>{{ reviewed.id }}</small>
          </p>
          <WithdrawalList
            ref="withdrawals"
            admin
            :client="client"
            :busy="busy"
            @review="(id, approved) => run(() => review(id, approved))"
          />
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
            <label>用户编号<input v-model="payee" required type="number" min="1" /></label
            ><label>金额（元）<input v-model="topup" required inputmode="decimal" /></label
            ><button :disabled="busy">确认充值</button
            ><button v-if="topped" type="button" class="secondary" @click="nextTopup">开始另一笔充值</button>
          </form>
        </section>
      </div>
      <FinanceDashboard v-else-if="section === 'dashboard'" :client="client" />
      <FinanceIncidents v-else-if="section === 'incidents'" :client="client" />
      <FinanceReview v-else :client="client" />
      <p
        v-if="section === 'pricing' || section === 'finance'"
        class="notice"
        role="status"
        :class="{ error: failed }"
      >
        {{ submittedStop ? '正在核验订单、司机及车辆占用…' : busy ? '正在获取结果…' : message }}
      </p>
    </div>
  </div>
</template>
<style scoped>
.pricing {
  grid-template-rows: auto 1fr;
}
.rates {
  display: grid;
  gap: 16px;
  grid-column: 2;
  grid-row: span 2;
}
@media (max-width: 780px) {
  .pricing { grid-template-rows: auto; }
  .rates { display: contents; }
  .rates > :last-child { order: 1; }
}
@media (max-width: 580px) {
  .xj-console > nav {
    display: grid;
    grid-template-columns: 1.25fr repeat(4, 1fr);
    gap: 0;
  }
  .xj-console > nav button {
    padding-inline: 0;
    justify-content: center;
    font-size: clamp(12px, 3.5vw, 13px);
  }
}
.workspace {
  font-size: 14px;
}
.workspace :deep(.card) {
  padding: clamp(16px, 1.7vw, 24px);
}
.workspace :deep(.fields) {
  row-gap: 0;
}
.workspace :deep(.actions:last-child) {
  margin-bottom: 0;
}
.tools,
.tools button,
.paging,
.filter {
  display: flex;
  align-items: center;
  gap: 9px;
}
.tools {
  justify-content: space-between;
  margin-bottom: 18px;
}
.tools h2 {
  margin: 0;
}
.tools button {
  gap: 5px;
  font-size: 13px;
}
.filter {
  flex-wrap: wrap;
}
.filter select {
  width: auto;
  min-width: 98px;
}
.filter :deep(.actions) {
  flex: 1;
  margin: 0;
  gap: 8px;
}
.filter :deep(input) {
  flex-basis: 130px;
}
.cities {
  max-height: 230px;
  overflow: auto;
}
.cities li {
  padding: 0;
  border: 0;
}
.cities button {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  width: 100%;
  gap: 6px;
  align-items: center;
  text-align: left;
  color: var(--rh-text-2);
  background: var(--rh-bg-page);
  padding: 12px;
  margin-bottom: 4px;
}
.cities button:hover:enabled,
.cities button[aria-pressed='true'] {
  color: var(--rh-primary-press);
  background: var(--rh-primary-weak);
  border-color: #e7b5a8;
}
.cities button:focus-visible {
  outline-offset: -2px;
}
.cities strong {
  color: var(--rh-text-1);
}
.state {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}
.state.active {
  color: var(--rh-success);
}
.state::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.paging {
  font-size: 13px;
  color: var(--rh-text-3);
  margin-bottom: 18px;
  padding: 8px 0 14px;
  border-bottom: 1px solid var(--rh-line);
}
.paging span {
  margin-right: auto;
}
.paging button {
  padding: 5px 10px;
  font-size: 13px;
}
.save {
  align-items: end;
}
.save label {
  margin: 0;
}
.save button {
  justify-self: end;
}
.refund > label {
  grid-template-columns: max-content 1fr;
  align-items: center;
  gap: 12px;
}
@media (max-width: 520px) {
  .workspace :deep(button:not(.text)) {
    padding-inline: 11px;
  }
  .filter select {
    width: 100%;
  }
  .filter :deep(.actions) {
    min-width: 100%;
  }
}
</style>
