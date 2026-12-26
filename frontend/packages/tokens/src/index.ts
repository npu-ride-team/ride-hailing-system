/** 金额与状态展示的统一口径：前端只做"分 → 元"的展示换算，绝不参与金额计算。 */

// 只调整历史站名与地址之间的留白，保留地名本身。
export function displayStop(value?: string | null): string {
  return (value ?? '').replace(/ \u00b7 /g, '　');
}

export function fenToYuan(fen?: number | null): string {
  if (fen === null || fen === undefined) return '—';
  return (fen / 100).toFixed(2);
}

export function fenToYuanWithSymbol(fen?: number | null): string {
  if (fen === null || fen === undefined) return '—';
  return `¥${fenToYuan(fen)}`;
}

/** 距离展示：<1km 用米，否则公里保留 1 位。 */
export function formatDistance(meters?: number | null): string {
  if (meters === null || meters === undefined) return '—';
  if (meters < 1000) return `${Math.round(meters)}米`;
  return `${(meters / 1000).toFixed(1)}公里`;
}

export function formatDuration(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) return '—';
  const minutes = Math.max(1, Math.round(seconds / 60));
  if (minutes < 60) return `${minutes}分钟`;
  return `${Math.floor(minutes / 60)}小时${minutes % 60}分钟`;
}

/** 在线时长（今日统计）用 h m 形式。 */
export function formatOnlineDuration(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) return '—';
  const h = Math.floor(seconds / 3600);
  const m = Math.round((seconds % 3600) / 60);
  return h > 0 ? `${h}小时${m}分` : `${m}分钟`;
}

export const ORDER_STATUS: Record<number, string> = {
  1: '等待接单',
  2: '已接单',
  3: '去接乘客',
  4: '到达起点',
  5: '行程中',
  6: '待支付',
  7: '待支付',
  8: '已完成',
  9: '已取消',
};

export function orderStatusName(status?: number | null, fallback?: string | null): string {
  if (status === null || status === undefined) return fallback || '—';
  return ORDER_STATUS[status] || fallback || '—';
}
