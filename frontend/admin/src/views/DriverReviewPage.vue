<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { http, humanize } from '@rh/api';
import LineIcon from '../../../d/src/brand/LineIcon.vue';

const vehicleNames = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
const platePattern = /^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-HJ-NP-Z][A-HJ-NP-Z0-9]{5,6}$/;
type Action = 'approve' | 'bind' | 'unbind' | 'disable' | 'restore';
type Vehicle = keyof typeof vehicleNames;
interface Driver {
  id: number;
  username: string;
  approved: boolean;
  online: boolean;
  disabled: boolean;
  disabledReason: string | null;
  eligible: boolean;
  plateNo: string | null;
  vehicleType: Vehicle | null;
}

const drivers = ref<Driver[]>([]);
const keyword = ref('');
const filter = ref<'all' | 'pending' | 'approved' | 'unbound' | 'disabled'>('all');
const loading = ref(false);
const submitting = ref(false);
const selected = ref<Driver | null>(null);
const action = ref<Action>('approve');
const dialog = ref<HTMLDialogElement>();
const plateNo = ref('');
const vehicleType = ref<Vehicle>('ECONOMY');
const bindLater = ref(false);
const reason = ref('');
const error = ref('');
const success = ref('');
const formError = ref('');
const busy = computed(() => loading.value || submitting.value);
const pending = computed(() => drivers.value.filter(driver => !driver.approved).length);
const rows = computed(() => {
  const search = keyword.value.trim().toLowerCase();
  return drivers.value.filter(driver => {
    if (filter.value === 'pending' && driver.approved) return false;
    if (filter.value === 'approved' && !driver.approved) return false;
    if (filter.value === 'unbound' && (!driver.approved || driver.plateNo)) return false;
    if (filter.value === 'disabled' && !driver.disabled) return false;
    return driver.username.toLowerCase().includes(search) || driver.plateNo?.toLowerCase().includes(search);
  });
});
const showVehicle = computed(() => action.value === 'bind' || (action.value === 'approve' && !bindLater.value));
const actionLabel = computed(() => ({
  approve: '通过司机审核',
  bind: selected.value?.plateNo ? '换绑车辆' : '绑定车辆',
  unbind: '解绑车辆',
  disable: '禁止运营',
  restore: '恢复运营',
})[action.value]);

async function load() {
  if (busy.value) return;
  error.value = success.value = '';
  loading.value = true;
  try {
    const { data } = await http.get<Driver[]>('/api/admin/drivers');
    drivers.value = data;
  } catch (err) {
    error.value = '加载司机列表失败。' + humanize(err);
  } finally {
    loading.value = false;
  }
}

async function review(driver: Driver, operation: Action) {
  if (busy.value) return;
  selected.value = driver;
  action.value = operation;
  plateNo.value = driver.plateNo || '';
  vehicleType.value = driver.vehicleType || 'ECONOMY';
  bindLater.value = false;
  reason.value = formError.value = success.value = error.value = '';
  await nextTick();
  dialog.value?.showModal();
}

function updateDriver(id: number, vehicle?: { plateNo: string; vehicleType: Vehicle }) {
  const path = `/api/admin/drivers/${id}`;
  switch (action.value) {
    case 'approve': return http.post<Driver>(path + '/approve', vehicle);
    case 'bind': return http.put<Driver>(path + '/vehicle', vehicle);
    case 'unbind': return http.delete<Driver>(path + '/vehicle');
    case 'disable': return http.put<Driver>(path + '/disabled', { disabled: true, reason: reason.value.trim() });
    case 'restore': return http.put<Driver>(path + '/disabled', { disabled: false });
  }
}

async function save() {
  const driver = selected.value;
  if (!driver || busy.value) return;
  const plate = plateNo.value.trim().toUpperCase();
  if (showVehicle.value && !platePattern.test(plate)) {
    formError.value = '请填写省份简称、1 位字母和 5 至 6 位字母或数字。车牌不含 I 和 O。';
    return;
  }
  const body = showVehicle.value ? { plateNo: plate, vehicleType: vehicleType.value } : undefined;
  submitting.value = true;
  formError.value = '';
  try {
    const label = actionLabel.value;
    const { data: updated } = await updateDriver(driver.id, body);
    if (updated.id !== driver.id || typeof updated.eligible !== 'boolean') {
      throw new Error('未收到司机的最新状态');
    }
    drivers.value = drivers.value.map(row => row.id === updated.id ? updated : row);
    const hint = updated.disabled ? '司机暂不可上线。'
      : !updated.approved ? '请先完成审核。'
      : !updated.plateNo ? '绑定车辆后才能上线。'
      : `当前车辆 ${updated.plateNo}，司机选择已开通的运营城市后可上线。`;
    success.value = `${driver.username} 已${label}。${hint}`;
    dialog.value?.close();
  } catch (err) {
    formError.value = humanize(err) + '。如状态有变化，请关闭窗口并刷新列表。';
  } finally {
    submitting.value = false;
  }
}

function refreshVisible() {
  // 登录页新注册的司机切回本页即可审核，不打断正在填写的车辆信息。
  if (!document.hidden && !dialog.value?.open) void load();
}
onMounted(() => {
  void load();
  document.addEventListener('visibilitychange', refreshVisible);
});
onBeforeUnmount(() => document.removeEventListener('visibilitychange', refreshVisible));
</script>

<template>
  <div class="review">
    <header>
      <h1>司机审核</h1>
      <button class="refresh" :disabled="busy" @click="load">
        <LineIcon name="refresh" />{{ loading ? '刷新中…' : '刷新' }}
      </button>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="success" class="success" role="status">{{ success }}</p>
    <section>
      <div class="toolbar">
        <label class="search">
          <LineIcon name="search" />
          <input v-model="keyword" type="search" aria-label="按用户名或车牌查找" placeholder="查找用户名或测试车牌" />
        </label>
        <select v-model="filter" aria-label="审核状态">
          <option value="all">全部（{{ drivers.length }}）</option>
          <option value="pending">待审核（{{ pending }}）</option>
          <option value="approved">已通过（{{ drivers.length - pending }}）</option>
          <option value="unbound">已审核未绑车</option>
          <option value="disabled">禁止运营</option>
        </select>
      </div>
      <table v-if="rows.length" aria-label="司机账号" :aria-busy="busy">
        <thead>
          <tr><th>司机账号</th><th>审核状态</th><th>绑定车辆</th><th>接单状态</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="driver in rows" :key="driver.id" :data-driver-id="driver.id">
            <th scope="row">{{ driver.username }}<small>#{{ driver.id }}</small></th>
            <td :class="driver.approved ? 'approved' : 'waiting'">{{ driver.approved ? '已通过' : '待审核' }}</td>
            <td>
              {{ driver.plateNo || '未绑定车辆' }}
              <small v-if="driver.vehicleType">{{ vehicleNames[driver.vehicleType] }}</small>
            </td>
            <td>
              <template v-if="driver.disabled">
                <span class="danger">禁止运营</span>
                <small v-if="driver.disabledReason">{{ driver.disabledReason }}</small>
              </template>
              <span v-else-if="driver.online" class="approved">在线</span>
              <span v-else>{{ driver.eligible ? '离线' : '暂不可上线' }}</span>
            </td>
            <td>
              <div class="actions">
                <button v-if="!driver.approved" class="primary" :disabled="busy" @click="review(driver, 'approve')">
                  审核通过
                </button>
                <template v-else>
                  <button :class="driver.plateNo ? 'refresh' : 'primary'" :disabled="busy || driver.online"
                    @click="review(driver, 'bind')">{{ driver.plateNo ? '换绑' : '绑定车辆' }}</button>
                  <button v-if="driver.plateNo" class="refresh" :disabled="busy || driver.online"
                    @click="review(driver, 'unbind')">解绑</button>
                </template>
                <button v-if="driver.disabled" class="refresh" :disabled="busy"
                  @click="review(driver, 'restore')">恢复运营</button>
                <button v-else class="refresh danger" :disabled="busy || driver.online"
                  @click="review(driver, 'disable')">禁止运营</button>
              </div>
              <small v-if="driver.online">先完成行程并收车，再管理车辆或禁止运营</small>
            </td>
          </tr>
        </tbody>
      </table>
      <p v-else-if="loading" class="empty" role="status">正在加载司机列表…</p>
      <p v-else-if="!error" class="empty" role="status">
        {{ drivers.length ? '没有符合条件的司机' : '暂无司机账号' }}
      </p>
    </section>
    <dialog ref="dialog" aria-labelledby="review-title" @close="selected = null"
      @cancel="submitting && $event.preventDefault()">
      <form v-if="selected" @submit.prevent="save">
        <h2 id="review-title">{{ actionLabel }}</h2>
        <p>{{ selected.username }} · #{{ selected.id }}</p>
        <label v-if="action === 'approve'" class="later">
          <input v-model="bindLater" type="checkbox" name="bindLater" :disabled="busy" @change="formError = ''" />
          稍后绑定车辆
        </label>
        <template v-if="showVehicle">
          <label>测试车牌
            <input v-model="plateNo" name="plateNo" placeholder="例如 陕A12345" required
              autocomplete="off" :disabled="busy" aria-describedby="plate-hint" @input="formError = ''" />
          </label>
          <small id="plate-hint">只填写测试车牌。省份简称后填 1 位字母和 5 至 6 位字母或数字，不含 I、O。</small>
          <label>车型
            <select v-model="vehicleType" name="vehicleType" :disabled="busy">
              <option v-for="(name, code) in vehicleNames" :key="code" :value="code">{{ name }}</option>
            </select>
          </label>
          <p v-if="selected.plateNo">提交后将替换原绑定车辆 {{ selected.plateNo }}。</p>
        </template>
        <p v-else-if="action === 'approve'">仅通过审核。司机绑定车辆并选择运营城市后才能上线。</p>
        <p v-else-if="action === 'unbind'">解除与 {{ selected.plateNo }} 的绑定后，司机需重新绑定车辆才能上线。</p>
        <template v-else-if="action === 'disable'">
          <p>禁止运营后，司机无法上线接单。管理员可在此恢复运营。</p>
          <label>原因（选填）
            <input v-model="reason" name="reason" maxlength="120" :disabled="busy" placeholder="最多 120 字" />
          </label>
        </template>
        <template v-else>
          <p v-if="selected.disabledReason">原禁止原因 · {{ selected.disabledReason }}</p>
          <p>恢复运营后仍需通过审核、绑定车辆并选择有效运营城市，才能上线。</p>
        </template>
        <p v-if="formError" class="error" role="alert">{{ formError }}</p>
        <footer>
          <button type="button" class="refresh" :disabled="busy" @click="dialog?.close()">取消</button>
          <button type="submit" class="primary" :disabled="busy">
            {{ submitting ? '提交中…' : action === 'approve' ? '确认通过' : '确认' + actionLabel }}
          </button>
        </footer>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.review { display: grid; gap: 16px; }
header, .toolbar, footer, button, .search, .actions, .later {
  display: flex;
  align-items: center;
  gap: 8px;
}
header { justify-content: space-between; }
h1, h2 { margin: 0; font-size: 18px; }
section, dialog {
  border-radius: 14px;
  border: 1px solid var(--rh-line);
  background: white;
}
section { overflow: hidden; }
button, .search, select, form input:not([type='checkbox']) {
  min-height: 36px;
  padding: 0 12px;
  border-radius: 8px;
  color: var(--rh-text-2);
  font-size: 13px;
  background: white;
  border: 1px solid var(--rh-line);
}
.toolbar { padding: 16px 20px; flex-wrap: wrap; }
.search { flex: 1; max-width: 320px; min-width: 160px; }
.search input { flex: 1; min-width: 0; border: 0; background: transparent; outline: none; }
.search:focus-within { border-color: var(--rh-primary); }
button:disabled { opacity: .55; cursor: not-allowed; }
.refresh:hover:enabled { color: var(--rh-primary-press); border-color: currentColor; }
.primary { color: white; background: var(--rh-primary); border: 0; }
.primary:enabled:hover { background: var(--rh-primary-press); }
table { width: 100%; border-spacing: 0; font-size: 14px; text-align: left; }
th, td { padding: 12px clamp(8px, 1.3vw, 20px); font-weight: 500; }
thead { background: #faf9f6; font-size: 13px; color: var(--rh-text-3); white-space: nowrap; }
tbody tr + tr > * { border-top: 1px solid var(--rh-line); }
tbody th, td:nth-child(4) { max-width: 200px; overflow-wrap: anywhere; }
tbody tr:hover { background: #fcfbf8; }
small { display: block; color: var(--rh-text-3); font-size: 13px; line-height: 1.5; }
td:last-child, th:last-child { text-align: right; }
.actions { justify-content: flex-end; flex-wrap: wrap; }
.actions button { white-space: nowrap; padding-inline: 10px; }
.actions + small { margin-top: 5px; }
.waiting { color: var(--rh-warning); }
.approved, .success { color: var(--rh-success); }
.success, .error { margin: 0; padding: 12px; font-size: 14px; background: #e8f6f1; border-radius: 8px; }
.danger, .error { color: var(--rh-danger); }
.error { background: var(--rh-primary-weak); }
.empty { padding-block: 28px; text-align: center; color: var(--rh-text-3); }
dialog { width: min(92%, 400px); color: inherit; padding: 24px; }
dialog::backdrop { background: var(--rh-bg-mask); }
form { display: grid; gap: 12px; color: var(--rh-text-2); font-size: 14px; }
form p { overflow-wrap: anywhere; line-height: 1.65; margin: 0; }
form label:not(.later) { display: grid; gap: 6px; }
form input, form select { min-width: 0; accent-color: var(--rh-primary); }
form small { margin-top: -6px; }
footer { justify-content: flex-end; margin-top: 8px; }
@media (max-width: 780px) {
  .toolbar { padding: 12px; }
  thead { display: none; }
  table, tbody { display: block; }
  tbody tr { display: grid; grid-template-columns: 1fr auto; align-items: center; gap: 8px; padding: 14px; }
  tbody tr + tr > * { border: 0; }
  tbody tr { border-top: 1px solid var(--rh-line); }
  th, td { padding: 0; }
  tbody th, td:nth-child(4) { max-width: none; }
  td:nth-child(even) { text-align: right; max-width: 46vw; }
  td:last-child { grid-column: span 2; }
  button, .search, select { padding-inline: 8px; }
  h1 { font-size: 16px; }
}
</style>
