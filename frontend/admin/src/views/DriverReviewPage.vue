<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ApiError, http, humanize } from '@rh/api';
import LineIcon from '../../../d/src/brand/LineIcon.vue';

const names: Record<string, string> = {
  DRAFT: '待提交',
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  LEGACY: '历史已审',
  EXPIRED: '已过期',
};
const pages: Record<string, string> = {
  identityFront: '身份证人像面',
  identityBack: '身份证国徽面',
  licenceMain: '驾驶证正页',
  licenceCopy: '驾驶证副页',
  registrationMain: '行驶证正页',
  registrationCopy: '行驶证副页',
};
interface Vehicle {
  plateNo: string;
  vehicleType: string;
  cityCode: string;
  color: string;
  brand: string;
  model: string;
}
interface ServiceCity {
  code: string;
  name: string;
  enabled: boolean;
  archived: boolean;
  carTypes: string[];
}
interface Driver {
  vehicleProblem?: string | null;
  id: number;
  username: string;
  realName?: string;
  phone?: string;
  reviewState: string;
  approved: boolean;
  online: boolean;
  busy: boolean;
  disabled: boolean;
  disabledReason?: string;
  registeredAt?: string;
  plateNo?: string;
  vehicleType?: string;
  cityCode?: string;
  brand?: string;
  color?: string;
  model?: string;
}
interface Application {
  applicationId?: string;
  state: string;
  realName: string;
  identityNumber: string;
  licenceNumber: string;
  registrationNumber: string;
  identityExpiry: string;
  licenceExpiry: string;
  registrationExpiry: string;
  vehicle?: Vehicle;
  photos?: Record<string, string>;
  feedback?: string;
  submittedAt?: string;
  reviews?: Array<{ state: string; feedback: string; created_at: string }>;
}
interface Photo {
  key: string;
  label: string;
  id: string;
  state: 'loading' | 'ready' | 'error' | 'missing';
  src?: string;
  problem?: string;
}
type Mode = 'details' | 'review' | 'bind' | 'unbind' | 'disable' | 'restore';
const labels = {
  details: '司机详情',
  review: '审核证件',
  bind: '绑定车辆',
  unbind: '解绑车辆',
  disable: '禁止运营',
  restore: '恢复运营',
};
const defaults = { keyword: '', review: '', work: '', from: '', to: '' };
const filters = reactive({ ...defaults });
const params = new URLSearchParams(location.search);
if (params.get('review') === 'PENDING') filters.review = 'PENDING';
filters.keyword = (params.get('plate') || '').slice(0, 20);
function resetSearch(review = '') {
  Object.assign(filters, defaults, { review });
  window.history.replaceState(window.history.state, '', location.pathname + (review ? '?review=PENDING' : ''));
  void load(1);
}
const drivers = ref<Driver[]>([]);
const total = ref(0);
const page = ref(1);
const error = ref('');
const success = ref('');
const busy = ref(false);
const dialog = ref<HTMLDialogElement>();
const selected = ref<Driver>();
const mode = ref<Mode>('details');
const app = ref<Application>();
const photos = ref<Photo[]>([]);
const reading = ref(false);
const readError = ref('');
const stale = ref(false);
let documents: AbortController | undefined;
const imageUrls = new Set<string>();
const readyCount = computed(() => photos.value.filter((photo) => photo.state === 'ready').length);
const pendingPhotos = computed(() => photos.value.some((photo) => photo.state === 'loading'));
const failedPhotos = computed(() => photos.value.some((photo) => photo.state === 'error'));
const missingPhotos = computed(() => photos.value.some((photo) => photo.state === 'missing'));
const hasVehicle = computed(() =>
  Boolean(app.value?.vehicle?.plateNo?.trim() && app.value.vehicle.vehicleType?.trim()),
);
const invalidExpiry = computed(() => {
  const data = app.value;
  if (!data) return false;
  const today = new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
  return [data.identityExpiry, data.licenceExpiry, data.registrationExpiry].some(
    (day) => !day || !/^\d{4}-\d{2}-\d{2}$/.test(day) || day < today,
  );
});
const canReview = computed(
  () =>
    mode.value === 'review' &&
    !reading.value &&
    !readError.value &&
    !stale.value &&
    app.value?.state === 'PENDING' &&
    Boolean(app.value.applicationId?.trim()) &&
    !pendingPhotos.value &&
    !failedPhotos.value,
);
const canApprove = computed(
  () => canReview.value && hasVehicle.value && !invalidExpiry.value && readyCount.value === Object.keys(pages).length,
);
const message = ref('');
const formError = ref('');
const vehicles = ref<Vehicle[]>([]);
const vehicleSearch = ref('');
const plate = ref('');
const types = ref<Record<string, string>>({});
const areas = ref<Record<string, string>>({});
const serviceCities = ref<ServiceCity[]>([]);
const serviceStatus = computed(() => {
  const vehicle =
    mode.value === 'bind'
      ? vehicles.value.find((v) => v.plateNo === plate.value)
      : mode.value === 'review'
        ? app.value?.vehicle
        : undefined;
  if (!vehicle) return null;
  const city = serviceCities.value.find((c) => c.code === vehicle.cityCode);
  if (!city) return { ok: false, text: '无法核实运营状态，请在「城市计价」确认后再绑定。' };
  if (!city.enabled || city.archived) return { ok: false, text: city.name + '暂未开通，当前不能在该市接单。' };
  const type = types.value[vehicle.vehicleType] || vehicle.vehicleType;
  if (city.carTypes.includes(vehicle.vehicleType)) return { ok: true, text: city.name + '已开通' + type + '服务。' };
  const tiers = ['ECONOMY', 'STANDARD', 'PREMIUM'];
  const lower = tiers
    .slice(0, Math.max(0, tiers.indexOf(vehicle.vehicleType)))
    .filter((t) => city.carTypes.includes(t));
  const hint = lower.length
    ? '司机可自愿选择兼接' + lower.map((t) => types.value[t]).join('、') + '订单。'
    : '当前无可接车型，请先在「城市计价」中开通。';
  return { ok: false, text: city.name + '暂未开通' + type + '服务。' + hint };
});
const date = (value?: string) => (value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '历史账号');

async function load(next = page.value) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try {
    if (filters.from && filters.to && filters.from > filters.to) {
      error.value = '注册开始日期不能晚于结束日期';
      return;
    }
    const result = await http.get<{ items: Driver[]; total: number }>('/api/admin/drivers/page', {
      params: { ...filters, page: next },
    });
    drivers.value = result.data.items;
    total.value = result.data.total;
    page.value = next;
  } catch (e) {
    error.value = humanize(e);
  } finally {
    busy.value = false;
  }
}
async function options() {
  const { data } = await http.get<{ types: Record<string, string>; cities: Array<{ code: string; name: string }> }>(
    '/api/identity/options',
  );
  types.value = data.types;
  areas.value = Object.fromEntries(data.cities.map((c) => [c.code, c.name]));
}
function release(url: string) {
  if (imageUrls.delete(url)) URL.revokeObjectURL(url);
}
function cleanup() {
  documents?.abort();
  documents = undefined;
  imageUrls.forEach(release);
  photos.value = [];
  app.value = undefined;
  reading.value = stale.value = false;
  readError.value = '';
}
function onClose() {
  // 原生 close 事件可能晚于下一次打开。
  if (dialog.value?.open) return;
  cleanup();
  selected.value = undefined;
  message.value = '';
}
function current(signal: AbortSignal) {
  return !signal.aborted && documents?.signal === signal && dialog.value?.open;
}
async function loadPhoto(photo: Photo) {
  const signal = documents?.signal;
  if (!signal || !current(signal) || !photo.id || busy.value) return;
  photo.state = 'loading';
  photo.problem = '';
  let candidate = '';
  let timer: number | undefined;
  const timeout = new Error('图片解码超时');
  try {
    const { data } = await http.get<Blob>('/api/identity/documents/' + encodeURIComponent(photo.id), {
      responseType: 'blob',
      signal,
      timeout: 10000,
    });
    if (!current(signal)) return;
    candidate = URL.createObjectURL(data);
    imageUrls.add(candidate);
    const image = new Image();
    image.src = candidate;
    await Promise.race([
      image.decode(),
      new Promise<never>((_, reject) => {
        timer = window.setTimeout(() => reject(timeout), 8000);
      }),
    ]);
    if (!current(signal)) return;
    if (!image.naturalWidth || !image.naturalHeight) throw Error('图片无效');
    photo.src = candidate;
    photo.state = 'ready';
    candidate = '';
  } catch (e) {
    if (!current(signal)) return;
    photo.state = 'error';
    photo.problem =
      e === timeout || (e instanceof ApiError && e.code === 'UPSTREAM_TIMEOUT')
        ? '图片加载超时'
        : candidate
          ? '图片无法解码'
          : '图片加载失败';
  } finally {
    window.clearTimeout(timer);
    if (candidate) release(candidate);
  }
}
async function readDocuments() {
  const row = selected.value;
  if (!row || busy.value || reading.value || !dialog.value?.open) return;
  cleanup();
  documents = new AbortController();
  const { signal } = documents;
  reading.value = true;
  serviceCities.value = [];
  if (mode.value === 'review') {
    void http
      .get<ServiceCity[]>('/api/pricing/cities', { signal })
      .then(({ data }) => {
        if (current(signal)) serviceCities.value = data;
      })
      .catch(() => {});
  }
  try {
    const { data } = await http.get<Application>('/api/admin/drivers/' + row.id + '/documents', { signal });
    if (!current(signal)) return;
    if (!data?.state) throw Error('服务返回的申请信息无效。');
    if (mode.value === 'review' && (data.state !== 'PENDING' || !data.applicationId?.trim())) {
      readError.value = '申请状态已更新，请重新读取或关闭窗口刷新司机列表。';
      return;
    }
    app.value = data;
    if (data.state === 'DRAFT' || data.state === 'LEGACY') return;
    // 使用固定的六个证件槽，不能用服务返回的键数量判断资料齐全。
    photos.value = Object.entries(pages).map(([key, label]) => {
      const id = data.photos?.[key]?.trim() || '';
      return { key, label, id, state: id ? 'loading' : 'missing' };
    });
    for (const photo of photos.value) if (photo.id) void loadPhoto(photo);
  } catch (e) {
    if (current(signal)) readError.value = '证件资料读取失败。' + humanize(e);
  } finally {
    if (current(signal)) reading.value = false;
  }
}
async function searchCars() {
  const { data } = await http.get<{ items: Array<{ vehicle: Vehicle }> }>('/api/admin/vehicles', {
    params: { binding: 'FREE', keyword: vehicleSearch.value, size: 100 },
  });
  vehicles.value = data.items.map((item) => item.vehicle);
  plate.value = '';
}
async function open(row: Driver, operation: Mode) {
  if (busy.value || dialog.value?.open) return;
  cleanup();
  selected.value = row;
  mode.value = operation;
  message.value = error.value = success.value = formError.value = vehicleSearch.value = '';
  if (operation === 'details' || operation === 'review') {
    await nextTick();
    dialog.value?.showModal();
    void readDocuments();
    return;
  }
  busy.value = true;
  try {
    if (operation === 'bind') {
      await searchCars();
      serviceCities.value = await http
        .get<ServiceCity[]>('/api/pricing/cities')
        .then((r) => r.data)
        .catch(() => []);
    }
    await nextTick();
    dialog.value?.showModal();
  } catch (e) {
    error.value = humanize(e);
    cleanup();
  } finally {
    busy.value = false;
  }
}
async function save(reject = false) {
  const row = selected.value;
  if (!row || busy.value) return;
  busy.value = true;
  formError.value = '';
  const path = '/api/admin/drivers/' + row.id;
  let saved = false;
  try {
    if (mode.value === 'review') {
      const applicationId = app.value?.applicationId;
      if (!applicationId || !canReview.value) throw Error('资料尚未核验完成，请先检查证件读取状态。');
      if (reject) {
        if (!message.value.trim()) throw Error('请说明需要修改的内容。');
        await http.post(path + '/reject', { applicationId, feedback: message.value });
      } else {
        const vehicle = app.value?.vehicle;
        if (!vehicle || !canApprove.value) throw Error('请先核对六张证件、有效期和车辆资料。');
        await http.post(path + '/approve', {
          applicationId,
          plateNo: vehicle.plateNo,
          vehicleType: vehicle.vehicleType,
          feedback: message.value,
        });
      }
    } else if (mode.value === 'bind') {
      const vehicle = vehicles.value.find((v) => v.plateNo === plate.value);
      if (!vehicle) throw Error('请选择已建档的车辆');
      await http.put(path + '/vehicle', { plateNo: vehicle.plateNo, vehicleType: vehicle.vehicleType });
    } else if (mode.value === 'unbind') await http.delete(path + '/vehicle');
    else if (mode.value === 'disable' || mode.value === 'restore')
      await http.put(path + '/disabled', { disabled: mode.value === 'disable', reason: message.value });
    else return;
    success.value =
      row.username +
      '　' +
      (mode.value === 'review' ? (reject ? '已驳回' : '已通过审核并绑定车辆') : labels[mode.value] + '成功');
    dialog.value?.close();
    saved = true;
  } catch (e) {
    formError.value = e instanceof Error && e.name === 'Error' ? e.message : humanize(e);
    if (
      mode.value === 'review' &&
      e instanceof ApiError &&
      e.isConflict &&
      /申请已变更|重新查看本次申请/.test(e.message)
    )
      stale.value = true;
  } finally {
    busy.value = false;
  }
  if (saved) await load(page.value > 1 && drivers.value.length === 1 ? page.value - 1 : page.value);
}
function refreshVisible() {
  if (!document.hidden && !dialog.value?.open) void load();
}
onMounted(() => {
  options().catch((e) => {
    error.value = humanize(e);
  });
  void load();
  document.addEventListener('visibilitychange', refreshVisible);
});
onBeforeUnmount(() => {
  cleanup();
  document.removeEventListener('visibilitychange', refreshVisible);
});
</script>

<template>
  <div class="review">
    <header>
      <h1>司机审核</h1>
      <button class="refresh" :disabled="busy" @click="load()"><LineIcon name="refresh" />刷新</button>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="success" class="success" role="status">{{ success }}</p>
    <section>
      <div class="review-tools">
        <button :disabled="busy" @click="resetSearch('PENDING')">待审核司机</button>
        <a href="/vehicles.html">车辆档案 →</a>
        <a href="/pricing.html">核对城市与车型 →</a>
      </div>
      <form class="toolbar" @submit.prevent="load(1)">
        <input type="search" v-model="filters.keyword" placeholder="账号、姓名、手机或车牌" aria-label="搜索司机" />
        <select v-model="filters.review" aria-label="审核状态">
          <option value="">全部审核状态</option>
          <option v-for="(value, key) in names" :key="key" :value="key">{{ value }}</option>
        </select>
        <select v-model="filters.work" aria-label="运营状态">
          <option value="">全部运营状态</option>
          <option value="ONLINE">在线空闲</option
          ><option value="BUSY">行程中</option>
          <option value="OFFLINE">已收车</option
          ><option value="DISABLED">禁止运营</option>
        </select>
        <label class="range">注册自<input type="date" v-model="filters.from" aria-label="注册开始日期" /></label>
        <label class="range">截至<input type="date" v-model="filters.to" aria-label="注册结束日期" /></label>
        <button class="primary" type="submit" :disabled="busy">查询</button>
        <button type="button" :disabled="busy" @click="resetSearch()">重置</button>
      </form>
      <table v-if="drivers.length" aria-label="司机账号" :aria-busy="busy">
        <thead
          ><tr><th>司机账号</th><th>审核状态</th><th>车辆</th><th>运营状态</th><th>操作</th></tr></thead
        >
        <tbody
          ><tr v-for="driver in drivers" :key="driver.id" :data-driver-id="driver.id">
            <th scope="row"
              >{{ driver.username }}<small>#{{ driver.id }}　{{ date(driver.registeredAt) }}</small></th
            >
            <td
              ><span
                class="review-state"
                :class="driver.approved ? 'approved' : 'waiting'"
                :data-state="driver.reviewState"
                >{{ names[driver.reviewState] }}</span
              ></td
            >
            <td
              >{{ driver.plateNo || '未绑定' }}
              <small v-if="driver.vehicleType"
                >{{ types[driver.vehicleType] }} {{ areas[driver.cityCode || ''] || driver.cityCode }}</small
              >
              <small v-if="driver.vehicleProblem === 'MISSING'" class="danger"
                >缺少车辆档案　<a :href="'/vehicles.html?driverId=' + driver.id">补建档案</a></small
              >
              <small v-else-if="driver.vehicleProblem" class="danger">{{
                driver.vehicleProblem === 'ARCHIVED' ? '车辆已归档' : '请核对车牌和车型'
              }}</small>
            </td>
            <td
              ><span v-if="driver.disabled" class="danger">禁止运营</span
              ><small>{{ driver.busy ? '行程中' : driver.online ? '在线空闲' : '已收车' }}</small></td
            >
            <td
              ><div class="actions">
                <button :disabled="busy" @click="open(driver, 'details')">详情</button>
                <button
                  v-if="driver.reviewState === 'PENDING'"
                  :disabled="busy"
                  class="primary"
                  @click="open(driver, 'review')"
                  >审核证件</button
                >
                <button
                  v-if="driver.approved"
                  :disabled="busy || driver.online || driver.busy"
                  @click="open(driver, 'bind')"
                  >{{ driver.plateNo ? '换绑' : '绑定' }}车辆</button
                >
                <button
                  v-if="driver.plateNo"
                  :disabled="busy || driver.online || driver.busy"
                  @click="open(driver, 'unbind')"
                  >解绑</button
                >
                <button :disabled="busy" @click="open(driver, driver.disabled ? 'restore' : 'disable')"
                  >{{ driver.disabled ? '恢复' : '禁止' }}运营</button
                >
              </div></td
            >
          </tr></tbody
        >
      </table>
      <p class="empty" v-else :aria-busy="busy" role="status">{{ busy ? '读取中…' : '暂无匹配的司机' }}</p>
      <footer class="paging">
        共 {{ total }} 人　第 {{ page }} 页
        <button :disabled="busy || page === 1" @click="load(page - 1)">上一页</button>
        <button :disabled="busy || page * 12 >= total" @click="load(page + 1)">下一页</button>
      </footer>
    </section>
    <dialog ref="dialog" aria-labelledby="driverDialogTitle" @cancel="busy && $event.preventDefault()" @close="onClose">
      <form v-if="selected" @submit.prevent="save()" :aria-busy="busy">
        <h2 id="driverDialogTitle">{{ labels[mode] }}　{{ selected.username }}</h2>
        <p
          >{{ selected.phone || '未绑定手机' }}　{{ names[selected.reviewState] }}　{{ date(selected.registeredAt) }}</p
        >
        <template v-if="mode === 'details' || mode === 'review'">
          <a :href="busy ? undefined : '/history.html?participant=' + selected.id">查看关联订单 →</a>
          <p v-if="selected.plateNo"
            >当前车辆 {{ selected.plateNo }}　{{ selected.brand }} {{ selected.model }} {{ selected.color }}</p
          >
          <p v-if="selected.disabledReason">禁止原因　{{ selected.disabledReason }}</p>
          <p v-if="reading || readError" id="reviewStatus" role="status" :class="{ error: readError }">
            {{ reading ? '正在读取证件资料…' : readError }}
          </p>
          <button id="retryReview" v-if="readError" type="button" @click="readDocuments">重新读取资料</button>
          <template v-if="app && photos.length">
            <p>{{ app.realName }}　{{ date(app.submittedAt) }} 提交</p>
            <p
              >身份证 {{ app.identityNumber }}　有效期至 {{ app.identityExpiry }}<br />
              驾驶证 {{ app.licenceNumber }}　有效期至 {{ app.licenceExpiry }}<br />
              行驶证 {{ app.registrationNumber }}　有效期至 {{ app.registrationExpiry }}</p
            >
            <p v-if="app.vehicle && hasVehicle"
              >{{ app.vehicle.plateNo }}　{{ areas[app.vehicle.cityCode] || app.vehicle.cityCode }}　{{
                types[app.vehicle.vehicleType] || app.vehicle.vehicleType
              }}
              　{{ app.vehicle.brand }} {{ app.vehicle.model }} {{ app.vehicle.color }}</p
            >
            <p v-else class="danger">缺少车辆资料，无法通过审核。</p>
            <p v-if="invalidExpiry" class="danger">证件已过期或缺少有效期，请核对后再处理。</p>
            <p id="photoProgress" role="status">
              <strong>证件照片 {{ readyCount }}/{{ photos.length }}</strong>
              <span v-if="failedPhotos" class="danger">部分图片读取异常。请重试，勿据此驳回申请。</span>
              <span v-else-if="pendingPhotos">正在读取照片…</span>
              <span v-else-if="missingPhotos" class="danger">申请中缺少部分照片，请核对标注的证件。</span>
              <span v-else>点击照片查看原图</span>
            </p>
            <div class="photos" :aria-busy="pendingPhotos">
              <div
                v-for="photo in photos"
                :key="photo.key"
                class="photo"
                :data-photo="photo.key"
                :data-state="photo.state"
              >
                <strong>{{ photo.label }}</strong>
                <a v-show="photo.state === 'ready'" :href="photo.src" target="_blank" rel="noopener">
                  <img :src="photo.src" :alt="photo.label" />
                </a>
                <div v-if="photo.state !== 'ready'" class="photo-status">
                  <span v-if="photo.state === 'loading'">加载中…</span>
                  <span v-else-if="photo.state === 'missing'">未提交照片</span>
                  <template v-else>
                    <span>{{ photo.problem }}</span>
                    <button
                      type="button"
                      class="retry-photo"
                      :disabled="busy"
                      :aria-label="'重试加载' + photo.label"
                      @click="loadPhoto(photo)"
                      >重试</button
                    >
                  </template>
                </div>
              </div>
            </div>
            <p v-for="item in app.reviews" :key="item.created_at"
              >{{ date(item.created_at) }}　{{ names[item.state] }}　{{ item.feedback || '无附加意见' }}</p
            >
          </template>
          <p v-else-if="app">暂无电子证件记录。</p>
          <template v-if="mode === 'review'">
            <label
              >审核意见<input
                name="feedback"
                v-model="message"
                @keydown.enter.prevent
                :disabled="busy || !app || stale"
                maxlength="240"
                placeholder="驳回时必填"
            /></label>
            <p>请核验六张证件、有效期和车辆档案。通过后将登记并绑定本次车辆。</p>
            <p v-if="busy" role="status">正在提交审核结果，请稍候…</p>
          </template>
        </template>
        <template v-else-if="mode === 'bind'">
          <div class="actions">
            <input name="vehicleSearch" v-model="vehicleSearch" placeholder="车牌或品牌" />
            <button type="button" @click="searchCars().catch((e) => (formError = humanize(e)))">搜索空闲车辆</button>
            <a href="/vehicles.html">新建车辆</a>
          </div>
          <select name="plateNo" v-model="plate" required aria-label="可绑定车辆">
            <option value="">请选择已建档的车辆</option>
            <option v-for="v in vehicles" :key="v.plateNo" :value="v.plateNo"
              >{{ v.plateNo }}　{{ types[v.vehicleType] }}　{{ v.brand }} {{ v.model }}　{{ areas[v.cityCode] }}</option
            >
          </select>
        </template>
        <p v-else-if="mode === 'unbind'">解绑 {{ selected.plateNo }} 后，司机需重新绑定车辆才能上线。</p>
        <template v-else-if="mode === 'disable'">
          <p>立即停止新派单。已接的行程仍可完成。</p>
          <label>原因（选填）<input name="reason" v-model="message" maxlength="120" /></label>
        </template>
        <p v-else>恢复运营后仍需有效证件、车辆、城市及上线状态。</p>
        <p v-if="serviceStatus" class="service-status" :class="{ warn: !serviceStatus.ok }" role="status">
          {{ serviceStatus.text }}
        </p>
        <p class="error" v-if="formError" role="alert">{{ formError }}</p>
        <footer>
          <button type="button" :disabled="busy" @click="dialog?.close()">关闭</button>
          <button v-if="mode === 'review'" type="button" :disabled="busy || !canReview" @click="save(true)"
            >驳回</button
          >
          <button
            v-if="mode !== 'details'"
            :disabled="busy || (mode === 'review' && !canApprove)"
            type="submit"
            class="primary"
            >{{ mode === 'review' ? '确认通过' : '确认' + labels[mode] }}</button
          >
        </footer>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.review {
  display: grid;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
header,
.toolbar,
footer,
button,
.search,
.actions,
.later {
  display: flex;
  align-items: center;
  gap: 8px;
}
header {
  justify-content: space-between;
}
h1,
h2 {
  margin: 0;
  font-size: 18px;
}
section,
dialog {
  border-radius: 14px;
  border: 1px solid var(--rh-line);
  background: white;
}
section {
  overflow: hidden;
}
button,
.search,
select,
form input:not([type='checkbox']) {
  min-height: 36px;
  padding: 0 12px;
  border-radius: 8px;
  color: var(--rh-text-2);
  font-size: 13px;
  background: white;
  border: 1px solid var(--rh-line);
}
.toolbar {
  padding: 16px 20px;
  flex-wrap: wrap;
}
.search {
  flex: 1;
  max-width: 320px;
  min-width: 160px;
}
.search input {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  outline: none;
}
.search:focus-within {
  border-color: var(--rh-primary);
}
button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.refresh:hover:enabled {
  color: var(--rh-primary-press);
  border-color: currentColor;
}
.primary {
  color: white;
  background: var(--rh-primary);
  border: 0;
}
.primary:enabled:hover {
  background: var(--rh-primary-press);
}
table {
  width: 100%;
  border-spacing: 0;
  font-size: 14px;
  text-align: left;
}
th,
td {
  padding: 12px clamp(8px, 1.3vw, 20px);
  font-weight: 500;
}
thead {
  background: #faf9f6;
  font-size: 13px;
  color: var(--rh-text-3);
  white-space: nowrap;
}
tbody tr + tr > * {
  border-top: 1px solid var(--rh-line);
}
tbody th,
td:nth-child(4) {
  max-width: 200px;
  overflow-wrap: anywhere;
}
tbody tr:hover {
  background: #fcfbf8;
}
small {
  display: block;
  color: var(--rh-text-3);
  font-size: 13px;
  line-height: 1.5;
}
td:last-child,
th:last-child {
  text-align: right;
}
.actions {
  justify-content: flex-end;
  flex-wrap: wrap;
}
.actions button {
  white-space: nowrap;
  padding-inline: 10px;
}
.actions + small {
  margin-top: 5px;
}
.waiting {
  color: var(--rh-warning);
}
.review-state {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border-radius: 8px;
  background: #fff1dc;
  font-size: 13px;
  font-weight: 550;
}
.review-state.approved {
  background: #e6f5ef;
}
.review-state[data-state='REJECTED'] {
  background: #fcebed;
  color: var(--rh-danger);
}
.approved,
.success {
  color: var(--rh-success);
}
.success,
.error {
  margin: 0;
  padding: 12px;
  font-size: 14px;
  background: #e8f6f1;
  border-radius: 8px;
}
.danger,
.error {
  color: var(--rh-danger);
}
.error {
  background: var(--rh-primary-weak);
}
.service-status {
  padding: 10px 12px;
  border-radius: 8px;
  color: var(--rh-success);
  background: #e8f6f1;
}
.service-status.warn {
  color: var(--rh-primary-press);
  background: var(--rh-primary-weak);
}
.empty {
  padding-block: 28px;
  text-align: center;
  color: var(--rh-text-3);
}
dialog {
  width: min(92%, 400px);
  color: inherit;
  padding: 24px;
}
dialog::backdrop {
  background: var(--rh-bg-mask);
}
form {
  display: grid;
  gap: 12px;
  color: var(--rh-text-2);
  font-size: 14px;
}
form p {
  overflow-wrap: anywhere;
  line-height: 1.65;
  margin: 0;
}
form label:not(.later) {
  display: grid;
  gap: 6px;
}
form input,
form select {
  min-width: 0;
  accent-color: var(--rh-primary);
}
form small {
  margin-top: -6px;
}
footer {
  justify-content: flex-end;
  margin-top: 8px;
}
@media (max-width: 780px) {
  .toolbar {
    padding: 12px;
  }
  thead {
    display: none;
  }
  table,
  tbody {
    display: block;
  }
  tbody tr {
    display: grid;
    grid-template-columns: 1fr auto;
    align-items: center;
    gap: 8px;
    padding: 14px;
  }
  tbody tr + tr > * {
    border: 0;
  }
  tbody tr {
    border-top: 1px solid var(--rh-line);
  }
  th,
  td {
    padding: 0;
  }
  tbody th,
  td:nth-child(4) {
    max-width: none;
  }
  td:nth-child(even) {
    text-align: right;
    max-width: 46vw;
  }
  td:last-child {
    grid-column: span 2;
  }
  button,
  .search,
  select {
    padding-inline: 8px;
  }
  h1 {
    font-size: 16px;
  }
}
header {
  flex-wrap: wrap;
}
header h1 {
  margin-right: auto;
}
a {
  color: var(--rh-primary-press);
  font-size: 14px;
  text-decoration: none;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
}
.toolbar .range {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}
.paging {
  padding: 12px 16px;
  color: var(--rh-text-3);
  font-size: 13px;
}
dialog {
  box-sizing: border-box;
  width: min(94vw, 680px);
  max-height: 90vh;
  overflow: auto;
}
dialog form {
  grid-template-columns: minmax(0, 1fr);
}
dialog :deep(#tang-xiaotian) {
  display: none;
}
dialog footer {
  flex-wrap: wrap;
  position: sticky;
  bottom: -24px;
  background: white;
  padding-block: 10px;
  border-top: 1px solid var(--rh-line);
}
dialog h2 {
  overflow-wrap: anywhere;
}
.actions {
  flex-wrap: wrap;
}
#photoProgress {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 12px;
  color: var(--rh-text-3);
  font-size: 13px;
}
#photoProgress strong {
  color: var(--rh-text);
}
.photos {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.photo {
  min-width: 0;
  display: grid;
  gap: 6px;
  text-align: center;
  font-size: 13px;
}
.photos img,
.photo-status {
  width: 100%;
  height: 104px;
  background: #f6f5f1;
  border-radius: 8px;
}
.photos img {
  display: block;
  object-fit: contain;
}
.photo-status {
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 8px;
  color: var(--rh-text-3);
}
.photo[data-state='error'] .photo-status,
.photo[data-state='missing'] .photo-status {
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
}
@media (max-width: 560px) {
  dialog {
    padding: 14px;
  }
  dialog footer {
    bottom: -14px;
  }
  .photos {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .toolbar {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }
  .toolbar .range {
    display: grid;
    gap: 4px;
    font-size: 12px;
    color: var(--rh-text-3);
  }
  .toolbar input[type='search'],
  .toolbar button {
    grid-column: 1/-1;
  }
  .toolbar input,
  .toolbar select {
    width: 100%;
    min-width: 0;
  }
  button,
  .toolbar select,
  .toolbar input:not([type='checkbox']) {
    min-height: 42px;
  }
  .toolbar .range input[type='date'] {
    padding-inline: 4px;
    font-size: 12px;
  }
  .paging {
    flex-wrap: wrap;
    padding-inline: 12px;
  }
  tbody tr {
    grid-template-columns: minmax(0, 1fr) auto;
  }
}
.review-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 18px;
  padding: 14px 20px;
  border-bottom: 1px solid var(--rh-border, #eee);
}
.review-tools a {
  color: var(--rh-primary-press);
  font-size: 14px;
}
tbody tr:hover {
  background: #fff8f4;
}
</style>
