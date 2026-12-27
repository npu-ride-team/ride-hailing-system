<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue';
import { tripStates, type Order } from '../useBooking';

interface TripCardFile {
  blob: Blob;
  file: File;
  fileName: string;
  canShareFile: boolean;
}

interface TripCardApi {
  safety(order: Order, options?: { generatedAt?: string; stateText?: string }): Promise<TripCardFile>;
  save(card: TripCardFile): void;
}

const props = defineProps<{ order: Order }>();

const busy = ref(false);
const status = ref('');
const preview = ref('');
const saveReady = ref(false);
const shareReady = ref(false);
let card: TripCardFile | null = null;
let objectUrl = '';
let epoch = 0;
let loading: Promise<TripCardApi> | null = null;

// The integrated app loads the shared classic renderer from the same origin only when the user asks for a card.
function cards(): TripCardApi | undefined {
  return (globalThis as any).TripCard;
}

function loadCards(): Promise<TripCardApi> {
  const ready = cards();
  if (ready) return Promise.resolve(ready);
  if (!loading) {
    loading = new Promise<TripCardApi>((resolve, reject) => {
      const script = document.createElement('script');
      script.src = '/trip-card.js?v=tripcard1';
      script.onload = () => {
        const loaded = cards();
        if (loaded) resolve(loaded);
        else reject(Error('行程卡片脚本不完整'));
      };
      script.onerror = () => reject(Error('行程卡片脚本加载失败'));
      document.head.append(script);
    });
    loading.catch(() => {
      loading = null;
    });
  }
  return loading;
}

function orderKey() {
  const order = props.order;
  return order ? [order.id, order.status, order.city ?? ''].join('/') : '';
}

function dropCard() {
  ++epoch;
  if (objectUrl) URL.revokeObjectURL(objectUrl);
  objectUrl = '';
  card = null;
  preview.value = '';
  saveReady.value = false;
  shareReady.value = false;
  busy.value = false;
  status.value = '';
}

async function generate() {
  if (busy.value) return;
  const order = props.order;
  if (!order) return;
  const ticket = ++epoch;
  const key = orderKey();
  if (objectUrl) URL.revokeObjectURL(objectUrl);
  objectUrl = '';
  card = null;
  preview.value = '';
  saveReady.value = false;
  shareReady.value = false;
  busy.value = true;
  status.value = '正在本地生成安全卡片…';
  try {
    const api = await loadCards();
    if (ticket !== epoch) return;
    const generatedAt = new Date().toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
    const next = await api.safety(order, { generatedAt, stateText: tripStates[order.status] });
    if (ticket !== epoch || key !== orderKey()) return;
    objectUrl = URL.createObjectURL(next.blob);
    card = next;
    preview.value = objectUrl;
    saveReady.value = true;
    shareReady.value = next.canShareFile;
    status.value = '安全卡片已生成，可预览、保存或分享图片。';
  } catch {
    if (ticket !== epoch) return;
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    objectUrl = '';
    card = null;
    preview.value = '';
    saveReady.value = false;
    shareReady.value = false;
    status.value = '安全卡片暂时无法生成，不影响文字信息和其他功能。';
  } finally {
    if (ticket === epoch) busy.value = false;
  }
}

function save() {
  if (!card) return;
  try {
    const api = cards();
    if (!api) throw Error('图片模块未加载');
    api.save(card);
    status.value = '已开始保存安全卡片图片。';
  } catch {
    status.value = '保存失败，可长按或右键预览图保存。';
  }
}

async function share() {
  if (!card) return;
  const ticket = epoch;
  const current = card;
  try {
    const navi = (globalThis as any).navigator;
    if (typeof navi?.share !== 'function') throw Error('分享不可用');
    await navi.share({ files: [current.file], title: '行间出行安全分享卡' });
  } catch (e) {
    if (ticket !== epoch || (e as { name?: string })?.name === 'AbortError') return;
    status.value = '分享图片不可用，可保存图片后发送。';
  }
}

watch(
  () => orderKey(),
  () => dropCard(),
);
onBeforeUnmount(() => dropCard());
</script>

<template>
  <section id="safety-card" class="safety-card" aria-label="安全分享卡">
    <h3>安全分享卡</h3>
    <p class="tip">
      在本机生成静态安全分享图，仅含城市、当前状态和生成时间，不含姓名、地点、车牌、订单号或链接，也不是实时位置。
    </p>
    <div class="actions">
      <button id="safetyCardGenerate" type="button" :disabled="busy" @click="generate">
        {{ busy ? '正在生成…' : preview ? '重新生成安全卡片' : '生成安全卡片' }}
      </button>
    </div>
    <figure v-if="preview" id="safetyCardPreview" class="preview">
      <img id="safetyCardImage" :src="preview" alt="安全分享卡片预览" />
    </figure>
    <div v-if="saveReady" class="actions">
      <button v-if="saveReady" id="safetyCardSave" type="button" @click="save">保存图片</button>
      <button v-if="shareReady" id="safetyCardShareFile" type="button" @click="share">分享图片</button>
    </div>
    <p v-if="status" id="safetyCardStatus" role="status">{{ status }}</p>
  </section>
</template>

<style scoped>
#safety-card {
  display: grid;
  gap: 8px;
  margin-top: 10px;
  padding-top: 11px;
  border-top: 1px dashed var(--rh-line);
  color: var(--rh-text-2);
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
h3 {
  margin: 0;
  color: #11494c;
  font-size: 14px;
  font-weight: 650;
}
.tip {
  margin: 0;
  font-size: 12.5px;
}
.actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
button {
  width: auto;
  min-height: 36px;
  padding: 7px 13px;
  border: 1px solid #b7d5d0;
  border-radius: 9px;
  background: #f4f9f7;
  color: #0f4a4d;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
#safetyCardGenerate {
  background: #11565a;
  border-color: #11565a;
  color: white;
}
button:disabled {
  cursor: wait;
  opacity: 0.6;
}
.preview {
  margin: 0;
  padding: 6px;
  width: 100%;
  max-width: 300px;
  box-sizing: border-box;
  background: #eef5f3;
  border: 1px solid #cfe1dd;
  border-radius: 10px;
}
#safetyCardImage {
  display: block;
  width: 100%;
  height: auto;
  border-radius: 6px;
}
#safetyCardStatus {
  margin: 0;
  color: #315f63;
  font-size: 12px;
}
</style>
