<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { http } from '@rh/api';
import { integrated } from '../stores/session';

/** Shows only the passenger fields public to the assigned driver for an active order. */
const props = defineProps<{ orderId?: string | number | null; status?: number | null; wishes?: string | null }>();

interface JourneyParty {
  id?: string | number | null;
  role?: string;
  display_name?: string;
  avatar_id?: string | number | null;
}
interface JourneyView {
  canChat?: boolean;
  order?: { id?: string | number | null; passenger_id?: string | number | null } | null;
  parties?: JourneyParty[];
}
interface PassengerData {
  orderId: string;
  displayName: string;
  canChat: boolean;
}

const data = ref<PassengerData | null>(null);
const loading = ref(false);
const failed = ref(false);
const avatarUrl = ref('');

let revision = 0;
let avatarRevision = 0;
let loadedFor = '';

function keyOf(value: unknown): string {
  if (typeof value === 'string') return value.trim();
  if (typeof value === 'number' && Number.isFinite(value)) return String(value);
  return '';
}

const currentId = computed(() => String(props.orderId ?? '').trim());
const validId = computed(() => /^[1-9]\d{0,18}$/.test(currentId.value));
const active = computed(() => {
  const status = Number(props.status);
  return integrated && validId.value && status >= 2 && status <= 5;
});
const validWishes = computed(() => {
  if (!active.value) return '';
  return typeof props.wishes === 'string' ? props.wishes.trim() : '';
});
const cardState = computed(() => (loading.value ? 'loading' : failed.value ? 'failed' : data.value ? 'ready' : 'idle'));
const chatHref = computed(() => {
  const current = data.value;
  if (!active.value || !current || !current.canChat) return '';
  return '/journey.html?id=' + current.orderId + '#chatPanel';
});
const detailHref = computed(() => (validId.value ? '/journey.html?id=' + currentId.value : ''));
const monogram = computed(() => {
  const name = data.value?.displayName;
  if (!name) return '乘';
  const first = Array.from(name)[0];
  return first && first !== '#' ? first : '乘';
});

function releaseAvatar() {
  ++avatarRevision;
  const url = avatarUrl.value;
  avatarUrl.value = '';
  if (url) URL.revokeObjectURL(url);
}

function reset() {
  ++revision;
  releaseAvatar();
  data.value = null;
  loading.value = false;
  failed.value = false;
}

async function loadAvatar(orderId: string, avatarId: string, orderTurn: number) {
  const turn = ++avatarRevision;
  try {
    // Fetch through the authorized avatar endpoint, then create an object URL to release later.
    const { data: blob } = await http.get<Blob>('/api/identity/avatars/' + encodeURIComponent(avatarId), {
      responseType: 'blob',
    });
    if (turn !== avatarRevision || orderTurn !== revision || currentId.value !== orderId || !active.value) return;
    if (!blob || typeof blob.type !== 'string' || !blob.type.startsWith('image/')) return;
    const candidate = URL.createObjectURL(blob);
    if (turn !== avatarRevision || orderTurn !== revision || currentId.value !== orderId || !active.value) {
      URL.revokeObjectURL(candidate);
      return;
    }
    avatarUrl.value = candidate;
  } catch {
    // Keep the monogram placeholder when the avatar is hidden or unreadable.
  }
}

function onAvatarError() {
  const url = avatarUrl.value;
  avatarUrl.value = '';
  if (url) URL.revokeObjectURL(url);
}

async function read(id: string) {
  const turn = ++revision;
  releaseAvatar();
  data.value = null;
  failed.value = false;
  loading.value = true;
  try {
    const { data: response } = await http.get<JourneyView>('/api/journeys/' + id);
    if (turn !== revision || currentId.value !== id || !active.value) return;
    if (!response || !response.order || String(response.order.id ?? '') !== id) throw Error('行程信息不匹配');
    const parties = Array.isArray(response.parties) ? response.parties : [];
    const passengerId = keyOf(response.order.passenger_id);
    if (!passengerId) throw Error('行程乘客信息缺失');
    const party = parties.find(
      (item) => item?.role === 'PASSENGER' && keyOf(item?.id) !== '' && keyOf(item?.id) === passengerId,
    );
    const displayName = party && typeof party.display_name === 'string' ? party.display_name.trim() : '';
    if (!displayName) throw Error('乘客公开资料暂不可用');
    data.value = { orderId: id, displayName, canChat: response.canChat === true };
    const avatarId = party ? keyOf(party.avatar_id) : '';
    if (avatarId) void loadAvatar(id, avatarId, turn);
  } catch {
    if (turn !== revision || currentId.value !== id) return;
    data.value = null;
    failed.value = true;
  } finally {
    if (turn === revision) loading.value = false;
  }
}

function sync() {
  const id = active.value ? currentId.value : '';
  if (!id) {
    loadedFor = '';
    reset();
    return;
  }
  if (loadedFor === id) return;
  loadedFor = id;
  void read(id);
}

function retry() {
  if (!active.value || loading.value) return;
  const id = currentId.value;
  loadedFor = id;
  void read(id);
}

watch([() => props.orderId, () => props.status], () => sync(), { immediate: true });
onBeforeUnmount(() => {
  ++revision;
  releaseAvatar();
});
</script>

<template>
  <section
    v-if="integrated && validId"
    id="passenger-card"
    class="passenger-card"
    :data-order-id="currentId"
    :data-state="cardState"
    :aria-busy="loading"
  >
    <div class="avatar" aria-hidden="true">
      <img v-if="avatarUrl" :src="avatarUrl" alt="" @error="onAvatarError" />
      <span v-else>{{ monogram }}</span>
    </div>
    <div class="info">
      <p class="label">乘客</p>
      <p v-if="loading" class="name loading" role="status">正在读取乘客称呼…</p>
      <p v-else-if="failed" class="name" role="alert">乘客资料暂不可用</p>
      <p v-else-if="active && data" class="name">{{ data.displayName }}</p>
      <p v-else class="name">当前不在可查看乘客资料的阶段</p>
      <p v-if="validWishes" class="wishes">乘客偏好　{{ validWishes }}</p>
    </div>
    <div class="act">
      <a v-if="chatHref" id="passenger-contact" class="contact" :href="chatHref">联系乘客</a>
      <button v-else-if="active && failed" type="button" class="retry" :disabled="loading" @click="retry">
        重试
      </button>
      <span v-else-if="active && !loading && data" class="hint">当前暂不可联系</span>
      <a v-if="detailHref" id="passenger-detail" class="detail-link" :href="detailHref">行程详情</a>
    </div>
  </section>
</template>

<style scoped>
.passenger-card {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px 12px;
  min-width: 0;
  padding: 12px;
  background: #fffaf5;
  border: 1px solid #f2d8c8;
  border-radius: 14px;
}
.avatar {
  width: 48px;
  height: 48px;
  flex: 0 0 48px;
  display: grid;
  place-items: center;
  overflow: hidden;
  border-radius: 50%;
  background: #fbe7da;
  color: #a73826;
  font-size: 18px;
  font-weight: 700;
}
.avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.info {
  flex: 1 1 116px;
  min-width: 0;
  display: grid;
  gap: 2px;
}
.label {
  margin: 0;
  font-size: 11px;
  color: #8a6a5b;
}
.name {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #202b35;
  overflow-wrap: anywhere;
}
.name.loading {
  font-size: 13px;
  font-weight: 400;
  color: #67727c;
}
.wishes {
  margin: 3px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: #505c66;
  overflow-wrap: anywhere;
}
.act {
  flex: 0 0 auto;
  margin-left: auto;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 4px 10px;
}
.contact {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: 10px 16px;
  background: var(--rh-primary);
  color: white;
  border-radius: 10px;
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
  text-decoration: none;
}
.contact:hover,
.contact:active {
  background: var(--rh-primary-press);
}
.retry {
  min-height: 44px;
  padding: 8px 14px;
  color: var(--rh-primary-press);
  border: 1px solid #d9a895;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  background: #fff;
}
.hint {
  font-size: 12px;
  color: #67727c;
}
.detail-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: 8px 6px;
  color: var(--rh-primary-press);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  text-underline-offset: 3px;
}
.passenger-card [role='alert'] {
  color: var(--rh-primary-press);
}
@media (max-width: 360px) {
  .act {
    width: 100%;
  }
  .contact {
    width: 100%;
  }
}
</style>
