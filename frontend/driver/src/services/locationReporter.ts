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

// 手动与定时定位共用序号。重传不修改采集时间，也不允许落后的采样覆盖新位置。
export async function uploadPosition({ timestamp, ...point }: Point, orderId?: string): Promise<UploadResult> {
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
