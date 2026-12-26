export function createClient(token, owner, storage = sessionStorage) {
  async function request(path, method = 'GET', data) {
    const headers = {
      Authorization: 'Bearer ' + token,
      Accept: 'application/json',
    };
    const options = { method, headers, cache: 'no-store' };
    if (data !== undefined) {
      headers['Content-Type'] = 'application/json';
      options.body = JSON.stringify(data);
    }
    // Read back a timed-out payment before attempting any retry. Also bound that read.
    if (/\/(payments|payment-attempts)(\?|$)/.test(path)) options.signal = AbortSignal.timeout(15000);
    let response, body;
    try {
      response = await fetch(path, options);
      body = await response.text();
    } catch {
      if (options.signal?.aborted) throw new Error('支付请求超时');
      throw new Error('网络连接中断。资金操作请先查询记录，再重试原请求。');
    }
    let result;
    try {
      result = body ? JSON.parse(body) : null;
    } catch {
      throw new Error('服务暂时无法返回业务结果，请稍后查询。');
    }
    if (!response.ok) {
      const error = new Error(
        result?.message || (response.status === 403 ? '当前身份无权操作' : '请求失败（' + response.status + '）'),
      );
      error.status = response.status;
      throw error;
    }
    return result;
  }
  const price = (path, method, data) => request('/pricing/api/pricing' + path, method, data);
  const finance = (path, method, data) => request('/payment/api/finance' + path, method, data);
  const keySlot = (scope) => 'ride.d.intent.' + owner + '.' + scope;
  function requestKey(scope) {
    const slot = keySlot(scope);
    const existing = storage.getItem(slot);
    if (existing) return existing;
    const key = crypto.randomUUID();
    storage.setItem(slot, key);
    return key;
  }
  const lastOrder = keySlot('last-payment-order');
  function paymentIntent(order, details) {
    const scope = orderPath(order) + '/payments';
    const slot = keySlot(scope) + '.details';
    const current = storage.getItem(slot);
    if (current) return JSON.parse(current);
    if (!details) return null;
    const intent = { ...details, requestKey: requestKey(scope) };
    storage.setItem(slot, JSON.stringify(intent));
    storage.setItem(lastOrder, String(order));
    return intent;
  }
  return {
    request,
    price,
    finance,
    requestKey,
    paymentIntent,
    lastPaymentOrder: () => storage.getItem(lastOrder),
    newIntent(scope) {
      storage.removeItem(keySlot(scope));
      storage.removeItem(keySlot(scope) + '.details');
    },
  };
}

export function money(fen) {
  return fen == null
    ? '—'
    : new Intl.NumberFormat('zh-CN', {
        style: 'currency',
        currency: 'CNY',
      }).format(fen / 100);
}
export function parseFen(value) {
  const input = String(value).trim();
  if (!/^\d+(\.\d{1,2})?$/.test(input)) throw new Error('请填写正数金额，最多两位小数');
  const [whole, cents = ''] = input.split('.');
  const fen = Number(whole) * 100 + Number(cents.padEnd(2, '0'));
  if (!Number.isSafeInteger(fen) || fen <= 0) throw new Error('金额超出有效范围');
  return fen;
}
export function orderPath(id) {
  const value = String(id || '').trim();
  if (!/^[1-9]\d*$/.test(value)) throw new Error('请填写有效订单编号');
  return '/orders/' + value;
}
export const channels = {
  WECHAT: '模拟微信',
  ALIPAY: '模拟支付宝',
  BALANCE: '余额',
};
const states = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  UNKNOWN: '结果待核实',
  SUCCESS: '成功',
  FAILED: '失败',
  PAID: '已到账',
  REJECTED: '已驳回',
};
export const statusLabel = (code) => states[code] || code;

export function withdrawalStatus(code) {
  if (code === 'PROCESSING') return '打款中';
  if (code === 'FAILED') return '打款失败，金额已退回';
  return statusLabel(code);
}

const ledgerKinds = {
  DEMO_TOPUP: '模拟充值',
  PAYMENT: '余额支付',
  PAYMENT_DEBIT: '支付冻结',
  PAYMENT_RELEASE: '支付解冻',
  PAYMENT_CAPTURE: '支付扣款',
  INCOME: '行程收入',
  REFUND_HOLD: '退款冻结',
  REFUND_RELEASE: '退款解冻',
  REFUND_CAPTURE: '退款扣款',
  REFUND_DEBIT: '退款扣款',
  REFUND_CREDIT: '退款到账',
  WITHDRAW_HOLD: '提现冻结',
  WITHDRAW_RELEASE: '提现退回',
  WITHDRAW_CAPTURE: '提现打款',
};
export const ledgerLabel = (kind) => ledgerKinds[kind] || kind;
