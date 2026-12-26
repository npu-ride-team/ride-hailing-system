import { post } from '@rh/api';

interface Point {
  lng: number;
  lat: number;
  accuracyM: number;
  timestamp: number;
}
interface UploadResult {
  accepted: boolean;
  reason?: string;
  lastSeq: number;
}

const key = 'rh.location.seq';
const windowKey = 'rh.location.reporter';

function reporterId() {
  let id = sessionStorage.getItem(windowKey);
  if (!id) {
    const random = crypto.getRandomValues(new Uint32Array(4));
    id = Array.from(random, (part) => part.toString(16).padStart(8, '0')).join('');
    sessionStorage.setItem(windowKey, id);
  }
  return id;
}

// 手动与定时定位共用序号。重传不修改采集时间，也不允许落后的采样覆盖新位置。
export async function uploadPosition(
  { timestamp, ...point }: Point,
  orderId?: string,
  source: 'DEVICE' | 'SIMULATION' = 'DEVICE',
  takeover = false,
): Promise<UploadResult> {
  for (let attempt = 0; ; attempt++) {
    if (!Number.isFinite(timestamp) || Date.now() - timestamp > 60_000) {
      return { accepted: false, reason: 'STALE', lastSeq: 0 };
    }
    const seq = Math.max(Date.now(), Number(sessionStorage.getItem(key) || 0) + 1);
    sessionStorage.setItem(key, String(seq));
    const result = await post<UploadResult>('/api/point/upload', {
      ...point,
      orderId,
      collectedAt: new Date(timestamp).toISOString(),
      seq,
      reporterId: reporterId(),
      source,
      takeover,
    });
    if (
      attempt ||
      result.accepted ||
      result.reason !== 'SEQ_OUT_OF_ORDER' ||
      !Number.isSafeInteger(result.lastSeq) ||
      result.lastSeq < seq ||
      Number(sessionStorage.getItem(key)) !== seq
    )
      return result;
    sessionStorage.setItem(key, String(result.lastSeq));
  }
}
