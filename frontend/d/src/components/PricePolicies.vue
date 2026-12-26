<script setup>
import { computed, ref, reactive, watch } from 'vue';
import { money } from '../api.js';
import { useAction } from '../action.js';

const props = defineProps({ client: Object, rate: Object });
const emit = defineEmits(['changed']);
const { busy, message, failed, run } = useAction();
const schedule = reactive({ nightStart: 22, nightEnd: 6, nightFen: 0, holidayFen: 0 });
const holidayDates = ref('');
const effective = ref('');
const at = ref('');
const meters = ref(5000);
const seconds = ref(600);
const trial = ref(null);
const rows = ref(null);
const page = ref(0);
const ready = computed(() => !!props.rate.cityCode && !!props.rate.vehicleType);
const scope = computed(() =>
  new URLSearchParams({
    cityCode: props.rate.cityCode,
    vehicleType: props.rate.vehicleType,
  }).toString(),
);
const statuses = { DRAFT: '待审核', APPROVED: '已审核', PUBLISHED: '已发布', WITHDRAWN: '已撤回' };

watch(scope, () => {
  rows.value = null;
  page.value = 0;
  message.value = '';
});
let revision = 0;
watch(
  [() => props.rate, schedule, holidayDates, effective, at, meters, seconds],
  () => {
    trial.value = null;
    revision++;
  },
  { deep: true },
);

function moment(value) {
  return new Date(value + '+08:00').toISOString();
}
function time(value) {
  return new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
}
function draft() {
  const dates = holidayDates.value
    .trim()
    .split(/[，,\s]+/)
    .filter(Boolean);
  if (dates.some((d) => !/^\d{4}-\d{2}-\d{2}$/.test(d))) throw new Error('日期请用 YYYY-MM-DD 格式');
  if (schedule.holidayFen > 0 && !dates.length) throw new Error('加收节假日费用时需填写日期');
  if (schedule.nightFen > 0 && schedule.nightStart === schedule.nightEnd) throw new Error('夜间起止小时不能相同');
  return {
    rate: { ...props.rate },
    schedule: { ...schedule, holidayDates: dates },
    effectiveAt: effective.value ? moment(effective.value) : null,
  };
}
async function simulate() {
  const id = revision;
  trial.value = null;
  const result = await props.client.price('/policies/simulate', 'POST', {
    candidate: draft(),
    at: at.value ? moment(at.value) : new Date().toISOString(),
    distanceMeters: meters.value,
    durationSeconds: seconds.value,
  });
  if (id === revision) trial.value = result;
}
async function list(number = 0) {
  const key = scope.value;
  const result = await props.client.price('/policies?' + key + '&page=' + number);
  if (scope.value === key) {
    rows.value = result;
    page.value = number;
  }
}
async function save() {
  await props.client.price('/policies', 'POST', draft());
  await list();
}
async function change(item, action) {
  if (action === 'PUBLISH' && !window.confirm('发布后，此车型后续调价均需审批。是否确认发布？')) return;
  if (action === 'WITHDRAW' && !window.confirm('撤回此方案？已出报价仍按原方案结算。')) return;
  await props.client.price('/policies/' + encodeURIComponent(item.id) + '/' + action, 'POST');
  trial.value = null;
  if (action !== 'APPROVE') emit('changed');
  await list(page.value);
}
</script>
<template>
  <section class="card">
    <h2>调价方案</h2>
    <p class="meta">采用「价格规则」表单的城市、车型和单价。附加费按报价时刻一次收取，可叠加。以下均为北京时间。</p>
    <p v-if="!ready" class="meta">请先选择城市并填写车型。</p>
    <template v-else>
      <h3>{{ rate.cityCode }}　{{ rate.vehicleType }}　起步 {{ money(rate.baseFen) }}</h3>
      <form @submit.prevent="run(save, '草稿已保存，等待审核')">
        <div class="fields">
          <label
            >夜间开始小时（含）<input v-model.number="schedule.nightStart" type="number" min="0" max="23" required
          /></label>
          <label
            >夜间结束小时（不含）<input v-model.number="schedule.nightEnd" type="number" min="0" max="23" required
          /></label>
          <label
            >夜间加收（分）<input v-model.number="schedule.nightFen" type="number" min="0" max="99999" required
          /></label>
          <label
            >节假日加收（分）<input v-model.number="schedule.holidayFen" type="number" min="0" max="99999" required
          /></label>
        </div>
        <label>节假日日期（逗号分隔）<input v-model="holidayDates" placeholder="2027-01-01, 2027-01-02" /></label>
        <label>计划生效时刻（空白表示发布即生效）<input v-model="effective" type="datetime-local" /></label>
        <div class="actions">
          <button :disabled="busy">保存调价草稿</button>
          <button type="button" class="secondary" :disabled="busy" @click="run(list)">查询调价方案</button>
        </div>
      </form>
      <form @submit.prevent="run(simulate)">
        <h3>同程试算</h3>
        <div class="fields">
          <label>距离（米）<input v-model.number="meters" min="1" max="1000000" type="number" required /></label>
          <label>时长（秒）<input v-model.number="seconds" min="0" max="604800" type="number" required /></label>
        </div>
        <label>试算时刻（默认现在）<input v-model="at" type="datetime-local" /></label>
        <button class="secondary" :disabled="busy">比较调价前后</button>
        <dl v-if="trial" class="details">
          <dt>原方案　版本 {{ trial.currentVersion }}</dt
          ><dd>{{ money(trial.current.amountFen) }}</dd>

          <dt>拟定方案</dt><dd>{{ money(trial.proposed.amountFen) }}</dd>

          <dt>其中夜间 / 节假日</dt
          ><dd>{{ money(trial.supplements.nightFen) }} / {{ money(trial.supplements.holidayFen) }}</dd>
          <dt class="total">价差</dt><dd class="total">{{ money(trial.changeFen) }}</dd>
        </dl>
      </form>
      <p v-if="rows?.length === 0" class="meta">本页无调价方案</p>
      <ul v-if="rows">
        <li v-for="item in rows" :key="item.id">
          <b
            >{{ statuses[item.state] }}　{{
              item.ruleVersion ? '版本 ' + item.ruleVersion : '草稿 ' + item.id.slice(0, 8)
            }}</b
          >
          <small>拟生效 {{ item.draft.effectiveAt ? time(item.draft.effectiveAt) : '发布时' }}</small>
          <small
            >起步 {{ money(item.draft.rate.baseFen) }} 含 {{ item.draft.rate.includedMeters }} 米，超出每公里
            {{ money(item.draft.rate.perKmFen) }}，每分钟 {{ money(item.draft.rate.perMinuteFen) }}</small
          >
          <small
            >夜间 {{ item.draft.schedule.nightStart }} 时至 {{ item.draft.schedule.nightEnd }} 时加收
            {{ money(item.draft.schedule.nightFen) }}，节假日加收 {{ money(item.draft.schedule.holidayFen) }}</small
          >
          <small v-if="item.draft.schedule.holidayDates.length">{{
            item.draft.schedule.holidayDates.join('、')
          }}</small>
          <small>提交人 {{ item.createdBy }}　{{ time(item.createdAt) }}</small>
          <small v-if="item.approvedBy">审核人 {{ item.approvedBy }}　{{ time(item.approvedAt) }}</small>
          <small v-if="item.publishedBy">发布人 {{ item.publishedBy }}　{{ time(item.publishedAt) }}</small>
          <small v-if="item.withdrawnBy">撤回人 {{ item.withdrawnBy }}　{{ time(item.withdrawnAt) }}</small>
          <div v-if="item.state !== 'WITHDRAWN'" class="actions">
            <button v-if="item.state === 'DRAFT'" :disabled="busy" @click="run(() => change(item, 'APPROVE'))"
              >审核通过</button
            >
            <button v-if="item.state === 'APPROVED'" :disabled="busy" @click="run(() => change(item, 'PUBLISH'))"
              >发布方案</button
            >
            <button class="secondary" :disabled="busy" @click="run(() => change(item, 'WITHDRAW'))">撤回方案</button>
          </div>
        </li>
      </ul>
      <div v-if="rows && (page > 0 || rows.length === 20)" class="actions">
        <button class="secondary" :disabled="busy || !page" @click="run(() => list(page - 1))">前一页方案</button>
        <button class="secondary" :disabled="busy || rows.length < 20" @click="run(() => list(page + 1))"
          >后一页方案</button
        >
      </div>
    </template>
    <p v-if="message || busy" role="status" class="notice" :class="{ error: failed }">{{
      busy ? '正在处理…' : message
    }}</p>
  </section>
</template>

<style scoped>
.fields {
  align-items: end;
}
form + form {
  margin-top: 20px;
  border-top: 1px solid var(--rh-line);
}
li {
  line-height: 1.75;
}
li b {
  color: var(--rh-primary-press);
}
</style>
