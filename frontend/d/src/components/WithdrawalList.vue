<script setup>
import { computed, onMounted, ref } from 'vue';
import { money, withdrawalStatus } from '../api.js';
import WithdrawalProgress from './WithdrawalProgress.vue';

const props = defineProps({ client: Object, admin: Boolean, busy: Boolean });
const emit = defineEmits(['review', 'loaded']);
const statuses = ['PENDING', 'PROCESSING', 'PAID', 'REJECTED', 'FAILED'];
const status = ref(props.admin ? 'PENDING' : '');
const id = ref('');
const appliedId = ref('');
const overdue = ref(false);
const alerts = ref(null);
const rows = ref([]);
const cursor = ref('');
const loading = ref(false);
const error = ref('');
const disabled = computed(() => props.busy || loading.value);
const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  dateStyle: 'short',
  timeStyle: 'medium',
  hour12: false,
});

// A wallet refresh after submitting a new application supersedes any in-flight page.
let revision = 0;
async function load(more = false) {
  const current = ++revision;
  loading.value = true;
  error.value = '';
  if (!more) {
    rows.value = [];
    cursor.value = '';
  }
  const params = new URLSearchParams();
  if (status.value) params.set('status', status.value);
  if (overdue.value) params.set('overdue', 'true');
  if (appliedId.value) params.set('id', appliedId.value);
  if (more) params.set('cursor', cursor.value);
  try {
    const page = await props.client.finance('/withdrawals/page' + (params.size ? '?' + params : ''));
    if (current !== revision) return;
    rows.value = more ? [...rows.value, ...page.items] : page.items;
    cursor.value = page.nextCursor;
    alerts.value = page.alerts;
    emit('loaded', rows.value.length > 0);
  } catch (e) {
    if (current === revision) error.value = e.message || '提现记录加载失败，请重试';
  } finally {
    if (current === revision) loading.value = false;
  }
}

function filter(value, late = false) {
  status.value = value;
  overdue.value = late;
  id.value = appliedId.value = '';
  return load();
}
function search() {
  appliedId.value = id.value;
  if (id.value) {
    status.value = '';
    overdue.value = false;
  }
  return load();
}
defineExpose({ refresh: () => load() });
onMounted(() => load());
</script>
<template>
  <div v-if="admin && alerts" class="queue" role="status">
    <small>全部申请　在当前环节停留满 {{ alerts.minutes }} 分钟</small>
    <div class="actions">
      <button
        v-for="[key, caption, count] in [
          ['PENDING', '超时待审核', alerts.pending],
          ['PROCESSING', '超时打款中', alerts.processing],
        ]"
        :key="key"
        :class="{ secondary: !count }"
        :aria-pressed="overdue && status === key"
        :disabled="disabled || !count"
        @click="filter(key, true)"
        >{{ caption }} {{ count }}</button
      >
    </div>
  </div>
  <form v-if="admin" @submit.prevent="search">
    <label
      >提现状态
      <select :value="status" :disabled="disabled" @change="filter($event.target.value)">
        <option value="">全部状态</option>
        <option v-for="code in statuses" :key="code" :value="code">
          {{ code === 'PENDING' ? '待审核' : withdrawalStatus(code) }}
        </option>
      </select>
    </label>
    <button v-if="overdue" class="text" type="button" :disabled="disabled" @click="filter(status)">
      仅看超时　取消
    </button>
    <label
      >按提现单号查全部状态
      <input v-model.trim="id" maxlength="36" :disabled="disabled" placeholder="填写完整单号" />
    </label>
    <button class="secondary" :disabled="disabled">查询申请</button>
  </form>
  <ul v-if="rows.length">
    <li v-for="row in rows" :key="row.id">
      <b>{{ money(row.amountFen) }}　{{ withdrawalStatus(row.status) }}</b>
      <small v-if="admin">司机 {{ row.ownerId }}</small>
      <small>提现单 {{ row.id }}</small>
      <small v-if="row.createdAt">{{ clock.format(new Date(row.createdAt)) }}（北京时间）</small>
      <div v-if="admin && row.status === 'PENDING'" class="actions">
        <button :disabled="disabled" @click="emit('review', row.id, true)">批准</button>
        <button class="secondary" :disabled="disabled" @click="emit('review', row.id, false)">驳回</button>
      </div>
      <WithdrawalProgress v-if="!admin" :key="row.status" :client="client" :id="row.id" />
    </li>
  </ul>
  <p v-else-if="!loading && !error">{{ admin ? '暂无符合条件的申请' : '暂无提现' }}</p>
  <p v-if="loading" role="status">正在查询提现…</p>
  <p v-if="error" class="error" role="alert">
    {{ error }} <button class="text" :disabled="disabled" @click="load(!!cursor)">重试</button>
  </p>
  <button v-else-if="cursor" class="secondary" :disabled="disabled" @click="load(true)"> 加载更多提现 </button>
</template>
<style scoped>
.queue {
  padding: 0.75rem;
  background: var(--rh-bg-page);
  border-radius: 0.65rem;
  margin-bottom: 0.75rem;
}
.queue .actions {
  margin: 0.5rem 0 0;
}
</style>
