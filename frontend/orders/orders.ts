import { http, post, put, type OrderBrief } from '@rh/api';

export interface Ride extends OrderBrief {
  createdAt: string;
  amountFen: number;
  distanceMeters: number;
  durationMinutes?: number;
  passengerName?: string;
  driverName?: string;
  dispatchStatus?: 'PUSHED' | 'REASSIGNING' | 'FAILED';
  routeId?: string;
  canCancel: boolean;
  cancellation?: { reason: string };
  events?: { action: string; created_at: string }[];
  payments?: { id: string; status: string; amount: number; channel: string }[];
  refunds?: { id: string; status: string; amount: number }[];
}
export const money = (fen: number) => '¥' + (fen / 100).toFixed(2);
export const dateText = (value: string) => new Date(value).toLocaleString('zh-CN', { hour12: false });
export const channels: Record<string, string> = { ALIPAY: '支付宝', WECHAT: '微信', BALANCE: '余额' };
export async function cancelRide(ride: OrderBrief, admin = false, reasonRequired = false) {
  const reason = window.prompt('确认免费取消订单 #' + ride.orderId + '？请输入原因' + (reasonRequired ? '（必填）' : '（选填）'));
  if (reason === null) return false;
  if (reasonRequired && !reason.trim()) throw new Error('请填写取消原因');
  const body = { expectedVersion: ride.version, reason: reason.trim() };
  if (admin) await put('/dev-api/order/status', { ...body, orderId: ride.orderId, targetStatus: 9 });
  else await post('/api/order/' + ride.orderId + '/cancel', body);
  return true;
}

export async function pay(ride: Ride, channel: string) {
  if (ride.status !== 7) throw new Error('请确认订单已生成账单');
  if (!ride.routeId) {
    // 兼容旧工作台无报价订单，沿用其模拟付款接口，不进入 D 的账本。
    await http.post('/api/orders/' + ride.orderId + '/pay');
    return;
  }
  const { data } = await http.post('/api/finance/orders/' + ride.orderId + '/payments', {
    requestKey: 'ride-' + ride.orderId + '-' + channel + '-' + (ride.payments?.length ?? 0),
    channel, outcome: 'SUCCESS',
  });
  if (String(data.status ?? data.STATUS) !== 'SUCCESS') throw new Error('支付尚未成功，请刷新订单确认');
}
