const $ = (id) => document.getElementById(id);
let token = sessionStorage.getItem('ride.token'),
  user;
const node = (tag, text) => {
  const n = document.createElement(tag);
  if (text !== undefined) n.textContent = text;
  return n;
};
async function api(path, method = 'GET', data) {
  const r = await fetch('/api' + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
    },
    ...(data ? { body: JSON.stringify(data) } : {}),
  });
  const d = await r.json();
  if (!r.ok) {
    if (r.status === 401 && path !== '/auth/login') {
      sessionStorage.removeItem('ride.token');
      token = null;
      ui.identity(null);
    }
    throw Error(d.message || '操作失败');
  }
  return d;
}
async function run(fn, button) {
  if (button) button.disabled = true;
  try {
    await fn();
    ui.notice(button ? '操作完成，请核对记录' : '');
  } catch (e) {
    ui.notice(e.message, true);
  } finally {
    if (button) button.disabled = false;
  }
}
const labels = {
  ALIPAY: '支付宝',
  WECHAT: '微信支付',
  BALANCE: '钱包余额',
  SUCCESS: '成功',
  FAILURE: '失败',
  UNKNOWN: '未知',
  DEMO_TOPUP: '演示充值',
  PAYMENT: '支付',
  INCOME: '行程收入',
  WITHDRAW_HOLD: '提现冻结',
  WITHDRAW_RELEASE: '提现解冻',
  REFUND_DEBIT: '退款扣款',
  REFUND_CREDIT: '退款到账',
  PAID: '已到账',
  REJECTED: '已拒绝',
  PENDING: '待审核',
};
async function refresh() {
  $('balance').replaceChildren();
  $('ledger').replaceChildren();
  const w = await api('/finance/wallet');
  const summary = await api('/finance/summary');
  for (const [title, value] of [
    ['可用余额', ui.money(w.balance)],
    ['累计收入', ui.money(summary.income)],
    ['已退款', ui.money(summary.refunded)],
    ['默认支付', labels[w.default_channel] || w.default_channel],
  ]) {
    const item = node('div');
    item.append(node('dt', title), node('dd', value));
    $('balance').append(item);
  }
  const rows = await api('/finance/ledger');
  ui.table(
    'ledger',
    ['时间', '项目', '变动金额', '业务编号'],
    rows.map((r) => [
      ui.date(r.created_at),
      labels[r.kind] || r.kind,
      ui.money(r.delta),
      r.reference_id,
    ]),
    '暂无资金流水',
  );
}

function form(title, fields, callback, withKey = false) {
  const article = node('article'),
    f = node('form');
  article.append(node('h2', title), f);
  let key = crypto.randomUUID();
  for (const [name, label, type = 'text', options] of fields) {
    const l = node('label', label);
    let input;
    if (options) {
      input = node('select');
      for (const value of options) {
        const o = node('option', labels[value] || value);
        o.value = value;
        input.append(o);
      }
    } else {
      input = node('input');
      input.type = type;
      if (type === 'number') {
        input.min = '0.01';
        input.step = '0.01';
        input.max = '9999999.99';
      }
      if (type === 'password') input.autocomplete = 'current-password';
    }
    input.name = name;
    input.required = true;
    input.maxLength = name === 'reason' ? 200 : 80;
    l.append(input);
    f.append(l);
  }
  const b = node('button', '确认操作');
  f.append(b);
  if (withKey) {
    const next = node('button', '开始另一笔操作');
    next.type = 'button';
    next.className = 'secondary';
    next.onclick = () => {
      key = crypto.randomUUID();
      ui.notice('已开始新操作，请确认填写的信息');
    };
    f.append(next);
  }
  f.onsubmit = (e) => {
    e.preventDefault();
    run(async () => {
      $('result').textContent = '';
      const d = Object.fromEntries(new FormData(f));
      for (const k of ['amount', 'ownerId']) if (k in d) d[k] = Number(d[k]);
      if ('approved' in d) d.approved = d.approved === '同意';
      if (withKey) d.requestKey = key;
      const result = await callback(d);
      $('result').textContent = JSON.stringify(result, null, 2);
      $('resultPanel').scrollIntoView({ block: 'nearest' });
      for (const i of f.querySelectorAll('input[type=password]')) i.value = '';
      await refresh();
    }, b);
  };
  $('forms').append(article);
}
function build() {
  $('forms').replaceChildren();
  const order = ['orderId', '订单编号', 'number'],
    password = ['password', '再次输入登录密码', 'password'];
  form('查询订单支付与退款', [order], async (d) => ({
    payments: await api(`/finance/orders/${d.orderId}/payments`),
    refunds: await api(`/finance/orders/${d.orderId}/refunds`),
  }));
  if (user.role === 'PASSENGER') {
    form('默认支付方式', [['channel', '支付方式', 'text', ['ALIPAY', 'WECHAT', 'BALANCE']]], (d) =>
      api('/finance/preference', 'PUT', d),
    );
    form(
      '支付账单',
      [
        order,
        ['channel', '支付方式（微信支付宝均为模拟）', 'text', ['ALIPAY', 'WECHAT', 'BALANCE']],
        ['outcome', '模拟支付结果', 'text', ['SUCCESS', 'FAILURE', 'UNKNOWN']],
      ],
      (d) => {
        const id = d.orderId;
        delete d.orderId;
        return api(`/finance/orders/${id}/payments`, 'POST', d);
      },
      true,
    );
  }
  if (user.role === 'DRIVER')
    form(
      '申请模拟提现',
      [
        ['amount', '提现金额 元', 'number'],
        ['accountLabel', '演示收款账户标识（勿填真实银行卡）'],
        password,
      ],
      (d) => api('/finance/withdrawals', 'POST', d),
      true,
    );
  if (user.role === 'ADMIN') {
    form(
      '演示余额充值',
      [['ownerId', '用户编号', 'number'], ['amount', '金额 元', 'number'], password],
      (d) => api('/finance/topups', 'POST', d),
      true,
    );
    form(
      '核对未知支付',
      [['id', '支付编号'], ['approved', '核对结果 成功选同意', 'text', ['同意', '拒绝']], password],
      (d) => {
        const id = d.id;
        delete d.id;
        return api(`/finance/payments/${encodeURIComponent(id)}/resolve`, 'POST', d);
      },
    );
    form(
      '审核模拟提现',
      [['id', '提现编号'], ['approved', '处理结果', 'text', ['同意', '拒绝']], password],
      (d) => {
        const id = d.id;
        delete d.id;
        return api(`/finance/withdrawals/${encodeURIComponent(id)}/review`, 'POST', d);
      },
    );
    form(
      '订单退款',
      [order, ['amount', '退款金额 元', 'number'], ['reason', '退款原因'], password],
      (d) => {
        const id = d.orderId;
        delete d.orderId;
        return api(`/finance/orders/${id}/refunds`, 'POST', d);
      },
      true,
    );
  }
}
async function identity() {
  user = await api('/auth/me');
  ui.identity(user);
  build();
  const order = new URLSearchParams(location.search).get('orderId');
  if (order && /^\d+$/.test(order))
    for (const input of document.querySelectorAll('[name=orderId]')) input.value = order;
  await refresh();
}
$('login').onsubmit = (e) => {
  e.preventDefault();
  run(async () => {
    const r = await api('/auth/login', 'POST', Object.fromEntries(new FormData(e.target)));
    token = r.token;
    sessionStorage.setItem('ride.token', token);
    e.target.reset();
    // 首次登录保留订单跳转，切换账号不能带入上一位用户的订单编号。
    if (user) location.replace(location.pathname);
    else location.reload();
  }, e.submitter);
};
$('refresh').onclick = (e) => run(refresh, e.target);
$('withdrawals').onclick = (e) =>
  run(async () => {
    const rows = await api('/finance/withdrawals');
    ui.table(
      'withdrawalList',
      ['用户', '金额', '状态', '提现编号'],
      rows.map((w) => ['#' + w.owner_id, ui.money(w.amount), labels[w.status] || w.status, w.id]),
      '暂无提现记录',
    );
  }, e.target);
if (token) run(identity);
