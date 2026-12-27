<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { http } from '@rh/api';
import { vehicleNames, type Order } from '../useBooking';

interface DriverProfile {
  displayName: string;
  plateNo: string;
  vehicleInfo: string;
  vehicleType: string;
  avatarId: string;
  canChat: boolean;
}
interface JourneyView {
  order?: { id?: number | string; driver_id?: number | string | null; status?: string };
  canChat?: boolean;
  parties?: {
    id?: number | string;
    role?: string;
    display_name?: string;
    plate_no?: string;
    vehicle_info?: string;
    vehicle_type?: string;
    avatar_id?: number | string | null;
  }[];
}

// Whitelist public driver fields only. Never render phone, real name or account.
const props = defineProps<{ order: Order }>();
const order = computed(() => props.order);
const driverId = computed(() => order.value?.driver_id ?? null);
const hasDriver = computed(() => driverId.value != null && String(driverId.value) !== '');
const contactStatuses = ['ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS'];

type LoadState = 'idle' | 'loading' | 'ready' | 'failed';
const state = ref<LoadState>('idle');
const profile = ref<DriverProfile | null>(null);
const avatarUrl = ref('');
let requestSeq = 0;
let hiddenByPage = false;

function contactAllowed(status?: string): boolean {
  return contactStatuses.includes(status || '');
}

function displayNameFrom(raw: string, driver: unknown): string {
  const value = raw.trim();
  if (!value) return driver != null && String(driver) !== '' ? '司机 #' + driver : '司机';
  return value.startsWith('#') ? '司机 ' + value : value;
}

// Accept only the current order, driver and DRIVER party, so stale responses never leak across trips.
function profileFromJourney(
  payload: JourneyView | null,
  orderId: unknown,
  expectedDriver: unknown,
): DriverProfile | null {
  if (!payload || typeof payload !== 'object' || orderId == null || expectedDriver == null) return null;
  if (String(expectedDriver) === '') return null;
  const top = payload.order;
  if (!top || top.id == null || String(top.id) !== String(orderId)) return null;
  if (top.driver_id == null || String(top.driver_id) !== String(expectedDriver)) return null;
  const parties = Array.isArray(payload.parties) ? payload.parties : [];
  const driver = parties.find(
    (item) => item && item.role === 'DRIVER' && item.id != null && String(item.id) === String(expectedDriver),
  );
  if (!driver) return null;
  const text = (value: unknown) => (typeof value === 'string' ? value.trim() : '');
  return {
    displayName: text(driver.display_name),
    plateNo: text(driver.plate_no),
    vehicleInfo: text(driver.vehicle_info),
    vehicleType: text(driver.vehicle_type),
    avatarId: driver.avatar_id == null ? '' : String(driver.avatar_id).trim(),
    canChat: payload.canChat === true,
  };
}

function revokeAvatar(): void {
  const url = avatarUrl.value;
  avatarUrl.value = '';
  if (url) URL.revokeObjectURL(url);
}

async function loadAvatar(avatarKey: string, loadSeq: number): Promise<void> {
  try {
    const response = await fetch('/api/identity/avatars/' + encodeURIComponent(avatarKey), {
      headers: { Authorization: 'Bearer ' + (sessionStorage.getItem('ride.token') || '') },
    });
    if (loadSeq !== requestSeq) return;
    if (!response.ok || !response.headers.get('content-type')?.startsWith('image/')) return;
    const blob = await response.blob();
    if (loadSeq !== requestSeq) return;
    const next = URL.createObjectURL(blob);
    if (loadSeq !== requestSeq) {
      URL.revokeObjectURL(next);
      return;
    }
    revokeAvatar();
    avatarUrl.value = next;
  } catch {
    if (loadSeq === requestSeq) revokeAvatar();
  }
}

async function load(): Promise<void> {
  const seq = ++requestSeq;
  const current = order.value;
  const id = current?.id;
  const driver = current?.driver_id ?? null;
  profile.value = null;
  revokeAvatar();
  if (id == null || driver == null || String(driver) === '') {
    state.value = 'idle';
    return;
  }
  state.value = 'loading';
  try {
    const headers = { Authorization: 'Bearer ' + (sessionStorage.getItem('ride.token') || '') };
    const { data: raw } = await http.get<JourneyView>('/api/journeys/' + id, { headers });
    if (seq !== requestSeq) return;
    const latest = order.value;
    if (!latest || String(latest.id) !== String(id) || String(latest.driver_id ?? '') !== String(driver)) return;
    const next = profileFromJourney(raw, id, driver);
    if (!next) {
      state.value = 'failed';
      return;
    }
    profile.value = next;
    state.value = 'ready';
    if (next.avatarId) void loadAvatar(next.avatarId, seq);
  } catch {
    if (seq === requestSeq) {
      profile.value = null;
      state.value = 'failed';
    }
  }
}

function onAvatarError(): void {
  revokeAvatar();
}
function onPageHide(): void {
  hiddenByPage = true;
  ++requestSeq;
  revokeAvatar();
}
function onPageShow(): void {
  if (!hiddenByPage) return;
  hiddenByPage = false;
  void load();
}

watch(
  [() => order.value?.id, () => order.value?.driver_id, () => order.value?.status],
  () => {
    void load();
  },
  { immediate: true },
);

onMounted(() => {
  window.addEventListener('pagehide', onPageHide);
  window.addEventListener('pageshow', onPageShow);
});

onBeforeUnmount(() => {
  ++requestSeq;
  revokeAvatar();
  window.removeEventListener('pagehide', onPageHide);
  window.removeEventListener('pageshow', onPageShow);
});

const snapshotName = computed(() => order.value?.driver_display || '');
const driverName = computed(() => displayNameFrom(profile.value?.displayName || snapshotName.value, driverId.value));
const monogram = computed(() => driverName.value.trim().slice(0, 1) || '司');
const plateNo = computed(() => profile.value?.plateNo || order.value?.plate_no || '');
const vehicleInfo = computed(() => profile.value?.vehicleInfo || order.value?.vehicle_info || '');
const vehicleTypeCode = computed(() => profile.value?.vehicleType || order.value?.vehicle_type || '');
const vehicleTypeLabel = computed(() => {
  const code = vehicleTypeCode.value;
  return code ? vehicleNames[code] || code : '';
});
const closedNote = computed(() => {
  const status = order.value?.status || '';
  if (status === 'CANCELLED') return '行程已取消，联系入口已关闭。';
  if (['FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(status)) return '行程已结束，联系入口已关闭。';
  return '';
});
const canContact = computed(
  () =>
    state.value === 'ready' && !!profile.value && profile.value.canChat === true && contactAllowed(order.value?.status),
);
const contactHref = computed(() => '/journey.html?id=' + (order.value?.id ?? '') + '#chatPanel');
const detailHref = computed(() => '/journey.html?id=' + (order.value?.id ?? ''));
</script>

<template>
  <section v-if="hasDriver" class="driver-card" aria-label="司机信息" :aria-busy="state === 'loading'">
    <div class="driver-avatar" aria-hidden="true">
      <img v-if="avatarUrl" :src="avatarUrl" :alt="driverName + '的头像'" @error="onAvatarError" />
      <span v-else class="driver-monogram">{{ monogram }}</span>
    </div>
    <div class="driver-main">
      <div class="plate-row">
        <b class="plate-no">{{ plateNo || '车牌暂不可用' }}</b>
      </div>
      <strong class="driver-name">{{ driverName }}</strong>
      <p class="vehicle-info">
        <span v-if="vehicleInfo">{{ vehicleInfo }}</span>
        <span v-else class="vehicle-muted">车辆品牌与颜色暂不可用</span>
        <span v-if="vehicleInfo && vehicleTypeLabel" class="vehicle-sep">　</span>
        <span v-if="vehicleTypeLabel" class="vehicle-type">{{ vehicleTypeLabel }}</span>
      </p>
      <p v-if="closedNote" class="driver-note" role="status">{{ closedNote }}</p>
      <p v-else-if="state === 'failed'" class="driver-note driver-note--warn" role="alert">
        联系入口暂不可用，仍可查看行程详情。
        <button type="button" class="driver-retry" @click="load">重试</button>
      </p>
      <p v-else-if="state === 'loading'" class="driver-note" role="status">正在确认联系入口…</p>
      <p v-else-if="state === 'ready' && profile && !profile.canChat" class="driver-note" role="status">
        当前无法联系司机，仍可查看行程详情。
      </p>
    </div>
    <div class="driver-actions">
      <a v-if="canContact" class="contact-driver" :href="contactHref" role="button">联系司机</a>
      <a class="driver-detail" :href="detailHref">查看行程详情</a>
    </div>
  </section>
</template>

<style scoped>
.driver-card {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 14px 16px;
  padding: 16px 18px;
  background: #fff7ef;
  border: 1px solid #f0d5c6;
  border-left: 4px solid var(--rh-primary);
  border-radius: 16px;
  box-shadow: 0 4px 16px rgba(135, 63, 37, 0.09);
  color: var(--rh-text-1);
}
.driver-avatar {
  display: grid;
  place-items: center;
  width: 62px;
  height: 62px;
  overflow: hidden;
  flex-shrink: 0;
  border: 2px solid #f3cbbb;
  border-radius: 50%;
  background: var(--rh-primary-weak);
  color: var(--rh-primary-press);
}
.driver-avatar img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.driver-monogram {
  font-size: 25px;
  font-weight: 700;
  line-height: 1;
}
.driver-main {
  display: grid;
  gap: 5px;
  min-width: 0;
}
.plate-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.plate-no {
  display: inline-flex;
  align-items: center;
  padding: 5px 13px 6px;
  background: var(--rh-primary);
  color: #fff;
  border-radius: 9px;
  box-shadow: 0 2px 0 #9f3626;
  font-family: var(--rh-number);
  font-size: clamp(23px, 3.4vw, 31px);
  font-weight: 800;
  letter-spacing: 1.5px;
  line-height: 1.15;
  white-space: nowrap;
}
.driver-name {
  font-size: 17px;
  font-weight: 650;
  line-height: 1.35;
  color: var(--rh-text-1);
  overflow-wrap: anywhere;
}
.vehicle-info {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px 4px;
  margin: 0;
  color: var(--rh-text-2);
  font-size: 13px;
  line-height: 1.5;
}
.vehicle-muted {
  color: var(--rh-text-3);
}
.vehicle-type {
  color: var(--rh-primary-press);
  font-weight: 600;
}
.vehicle-sep {
  white-space: pre;
}
.driver-note {
  margin: 2px 0 0;
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.55;
}
.driver-note--warn {
  color: #8a4b15;
}
.driver-retry {
  display: inline-flex;
  align-items: center;
  margin-left: 4px;
  padding: 2px 10px;
  background: #fff;
  border: 1px solid #e4b8a7;
  border-radius: 999px;
  color: var(--rh-primary-press);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.driver-actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
}
.contact-driver {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 46px;
  padding: 0 22px;
  background: var(--rh-primary);
  color: #fff;
  border-radius: 12px;
  box-shadow: 0 5px 13px rgba(201, 76, 54, 0.26);
  font-size: 15px;
  font-weight: 700;
  text-align: center;
  text-decoration: none;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background 0.15s ease,
    transform 0.08s ease;
}
.contact-driver:hover {
  background: var(--rh-primary-press);
}
.contact-driver:active {
  transform: scale(0.985);
}
.driver-detail {
  display: block;
  padding: 4px 2px;
  color: var(--rh-primary-press);
  font-size: 13px;
  font-weight: 500;
  text-align: center;
  text-decoration: underline;
  white-space: nowrap;
}
@media (max-width: 680px) {
  .driver-card {
    grid-template-columns: auto minmax(0, 1fr);
    align-items: start;
    gap: 12px;
    padding: 14px;
  }
  .driver-avatar {
    width: 54px;
    height: 54px;
  }
  .driver-monogram {
    font-size: 22px;
  }
  .plate-no {
    font-size: 24px;
  }
  .driver-actions {
    grid-column: 1 / -1;
    width: 100%;
  }
  .contact-driver {
    width: 100%;
    box-sizing: border-box;
    min-height: 48px;
  }
}
</style>
