const $ = (id) => document.getElementById(id);
const { api, token, requestKey } = ui;
const paymentForm = $('paymentForm');
const pay = paymentForm.querySelector('[type=submit]');
const orderInput = paymentForm.elements.orderId;
let user;
const node = (tag, text) => {
  const n = document.createElement(tag);
  if (text !== undefined) n.textContent = text;
  return n;
};

async function run(fn, button) {
  if (button?.disabled) return;
  if (button) button.disabled = true;
  try {
    await fn();
  } catch (e) {
    if (e.name !== 'AbortError') ui.notice(e.message, true);
  } finally {
    if (button) button.disabled = false;
  }
}
const labels = {
  ALIPAY: '支付宝',
  WECHAT: '微信支付',
  BALANCE: '钱包余额',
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
  UNKNOWN: '待核对',
  SUCCESS: '成功',
  FAILED: '失败',
  UNPAID: '未支付',
};

function setChannel(channel) {
  $('preferenceForm').elements.channel.value = channel;
  paymentForm.elements.channel.value = channel;
}

async function refresh() {
  const [w, summary, rows] = await Promise.all([
    api('/finance/wallet'),
    api('/finance/summary'),
    api('/finance/ledger'),
  ]);
  $('balance').replaceChildren();
  const balances = [['可用余额', ui.money(w.balance)]];
  if (user.role === 'PASSENGER') {
    balances.push(['默认支付', labels[w.default_channel]]);
    if (!paymentForm.dataset.ready) {
      setChannel(w.default_channel);
      paymentForm.dataset.ready = 'true';
    }
  }
  if (user.role === 'DRIVER') {
    balances.push(['累计收入', ui.money(summary.income)], ['累计退回', ui.money(summary.refunded)]);
  }
  for (const [title, value] of balances) {
    const item = node('div');
    item.append(node('dt', title), node('dd', value));
    $('balance').append(item);
  }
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

async function withdrawals() {
  const rows = await api('/finance/withdrawals');
  ui.table(
    'withdrawalList',
    ['用户', '金额', '状态', '提现编号', '模拟收款账户'],
    rows.map((w) => [
      '#' + w.owner_id,
      ui.money(w.amount),
      labels[w.status] || w.status,
      w.id,
      w.account_label,
    ]),
    '暂无提现记录',
  );
}

function paymentStatus(message, state = '') {
  $('paymentStatus').textContent = message;
  $('paymentStatus').dataset.state = state;
}
function clearBill() {
  $('reportLink').hidden = true;
  $('reportLink').removeAttribute('href');
  pay.disabled = true;
  pay.textContent = '确认支付';
  $('billAmount').textContent = '¥ —';
  $('billDetail').textContent = '';
  $('receipt').textContent = '';
  paymentStatus('输入订单编号，核对账单后付款。');
}
function showBill(bill) {
  const report = $('reportLink');
  report.href = '/funds/?orderId=' + bill.orderId;
  ui.mode.then((integrated) => {
    if (report.search === '?orderId=' + bill.orderId)
      report.hidden = !integrated || bill.status !== 'SUCCESS';
  });
  $('billAmount').textContent = ui.money(bill.amount);
  $('billDetail').textContent =
    '订单 #' + bill.orderId + ' · ' + bill.distanceKm + ' 公里 · ' + bill.durationMinutes + ' 分钟';
  $('receipt').textContent = bill.paymentId
    ? labels[bill.channel] + ' · 支付编号 ' + bill.paymentId
    : '账单编号 ' + bill.billId;
  const status = {
    SUCCESS: '支付成功' + (bill.refunded ? '，已退回 ' + ui.money(bill.refunded) : ''),
    UNKNOWN: '支付结果未知，请等待管理员核对后查询，切勿重复支付。',
    PENDING: '支付处理中，请稍后查询。',
    FAILED: '本次模拟支付失败，未扣款。请确认渠道后重试。',
    UNPAID: bill.canPay ? '待支付，请核对最终金额。' : '暂不可支付，请等待司机发起收款。',
  };
  paymentStatus(status[bill.status] || '请核对订单状态。', bill.status);
  const last = $('resultText').dataset;
  if (bill.paymentId && last.paymentId === bill.paymentId && last.status !== bill.status) {
    // 异步核对已完成时，操作结果与账单保持一致。
    showResult('paymentForm', bill);
  }
  pay.disabled = !bill.canPay;
  pay.textContent = bill.canPay ? '确认支付 ' + ui.money(bill.amount) : '确认支付';
}

let revision = 0;
let timer;
let attempt;
async function checkPayment() {
  clearTimeout(timer);
  const current = ++revision;
  const id = orderInput.value;
  clearBill();
  if (!orderInput.validity.valid) return;
  paymentStatus('正在核对账单…');
  try {
    const bill = await api('/finance/orders/' + id + '/checkout');
    if (current !== revision) return;
    if (bill.status === 'FAILED' && attempt?.orderId === id) {
      // UNKNOWN 被后台确认为失败后，下一次支付应使用新的请求键。
      attempt = null;
      paymentForm.elements.outcome.value = 'SUCCESS';
    }
    showBill(bill);
    if (bill.status === 'SUCCESS') await run(refresh);
  } catch (e) {
    if (current === revision && e.name !== 'AbortError') paymentStatus(e.message, 'error');
  }
}
orderInput.oninput = () => {
  clearTimeout(timer);
  revision++;
  clearBill();
  if (orderInput.validity.valid) timer = setTimeout(checkPayment, 350);
};
$('checkPayment').onclick = () => {
  if (orderInput.reportValidity()) run(checkPayment, $('checkPayment'));
};
paymentForm.onsubmit = async (e) => {
  e.preventDefault();
  if (pay.disabled) return;
  const { orderId, channel, outcome } = Object.fromEntries(new FormData(paymentForm));
  // 未收到明确响应时保留请求键。只有明确失败后才允许以新请求键再试。
  if (!attempt || attempt.orderId !== orderId || attempt.channel !== channel)
    attempt = { orderId, channel, key: requestKey() };
  revision++;
  clearTimeout(timer);
  for (const control of paymentForm.elements) control.disabled = true;
  paymentStatus('正在提交支付…');
  ui.notice('');
  try {
    const result = await api('/finance/orders/' + orderId + '/payments', 'POST', {
      requestKey: attempt.key,
      channel,
      outcome,
    });
    showResult('paymentForm', result);
    await checkPayment();
  } catch (error) {
    if (error.name !== 'AbortError') {
      ui.notice(error.message, true);
      await checkPayment();
    }
  } finally {
    for (const control of paymentForm.elements) if (control !== pay) control.disabled = false;
  }
};

function bindAccount(label) {
  $('payoutStatus').textContent = label ? '已绑定 · ' + label : '请先绑定模拟收款账户';
  $('withdrawForm').elements.accountLabel.value = label;
  $('withdrawForm').querySelector('[type=submit]').disabled = !label;
}

function showResult(id, result) {
  $('resultPanel').hidden = false;
  const state = labels[result.status] || result.status;
  const paymentId = result.paymentId || result.id;
  const target = $('resultText');
  const text = {
    paymentForm: () =>
      '订单 #' +
      (result.orderId || result.order_id) +
      ' 支付' +
      state +
      ' · ' +
      ui.money(result.amount) +
      ' · 支付编号 ' +
      paymentId,
    preferenceForm: () => '已将默认支付方式设为' + labels[result.default_channel],
    payoutForm: () => '已绑定模拟收款账户 ' + result.accountLabel,
    withdrawForm: () =>
      '提现' + state + ' · ' + ui.money(result.amount) + ' · 提现编号 ' + result.id,
    reviewForm: () => '提现' + state + ' · ' + ui.money(result.amount) + ' · 提现编号 ' + result.id,
    queryForm: () =>
      '共 ' + result.payments.length + ' 笔支付尝试，' + result.refunds.length + ' 笔退款。',
    resolveForm: () => '支付核对结果为' + state + ' · 支付编号 ' + result.id,
    refundForm: () => '已模拟退款 ' + ui.money(result.amount) + ' · 退款编号 ' + result.id,
    topupForm: () => '已为用户 #' + result.owner_id + ' 模拟充值 ' + ui.money(result.amount),
  };
  target.dataset.paymentId = id === 'paymentForm' ? paymentId : '';
  target.dataset.status = result.status || '';
  target.textContent = text[id]();
  $('result').textContent = JSON.stringify(result, null, 2);
}

let lookupRevision = 0;
async function orderFunds(orderId) {
  const revision = ++lookupRevision;
  $('orderFunds').textContent = '';
  const [payments, refunds] = await Promise.all([
    api('/finance/orders/' + orderId + '/payments'),
    api('/finance/orders/' + orderId + '/refunds'),
  ]);
  if (revision !== lookupRevision) throw new DOMException('订单已切换', 'AbortError');
  const unknown = payments.find((p) => p.status === 'UNKNOWN');
  if (user.role === 'ADMIN') {
    $('resolveForm').elements.id.value = unknown?.id || '';
    $('refundForm').elements.orderId.value = orderId;
  }
  if (!payments.length) {
    $('orderFunds').textContent = '订单 #' + orderId + ' 暂无支付记录';
  } else {
    const bill = await api('/finance/orders/' + orderId + '/checkout');
    if (revision !== lookupRevision) throw new DOMException('订单已切换', 'AbortError');
    const status =
      '订单 #' + orderId + ' · ' + ui.money(bill.amount) + ' · 支付' + labels[bill.status];
    $('orderFunds').textContent =
      bill.status === 'SUCCESS'
        ? status + ' · 已退 ' + ui.money(bill.refunded) + ' · 可退 ' + ui.money(bill.refundable)
        : status + ' · 支付编号 ' + bill.paymentId;
  }
  return { payments, refunds };
}

// 资金操作只有收到明确响应后才显示结果。重试使用原键，新操作由用户显式开始。
function form(id, title, fields, callback, withKey = false) {
  const article = node('article');
  const f = node('form');
  f.id = id;
  article.append(node('h2', title), f);
  let key = withKey ? requestKey() : null;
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
      if (name === 'orderId' || name === 'ownerId') {
        input.inputMode = 'numeric';
        input.pattern = '[1-9][0-9]{0,18}';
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
  b.type = 'submit';
  f.append(b);
  const next = node('button', '开始另一笔操作');
  if (withKey) {
    next.type = 'button';
    next.className = 'secondary';
    next.onclick = () => {
      key = requestKey();
      ui.notice('已开始新操作，请确认填写的信息');
    };
    f.append(next);
  }
  f.onsubmit = (e) => {
    e.preventDefault();
    run(async () => {
      next.disabled = true;
      const d = Object.fromEntries(new FormData(f));
      if ('amount' in d) d.amount = Number(d.amount);
      if ('approved' in d) d.approved = d.approved === '同意';
      if (withKey) d.requestKey = key;
      let result;
      try {
        result = await callback(d);
      } finally {
        next.disabled = false;
        for (const i of f.querySelectorAll('input[type=password]')) i.value = '';
      }
      showResult(id, result);
      ui.notice(title + '已完成，请核对记录。');
      if (id === 'preferenceForm') setChannel(result.default_channel);
      else if (id === 'payoutForm') bindAccount(result.accountLabel);
      else $('resultPanel').scrollIntoView({ block: 'nearest' });
      if (id === 'withdrawForm' || id === 'reviewForm') await withdrawals();
      if (id === 'resolveForm' || id === 'refundForm') {
        $('queryForm').elements.orderId.value = result.order_id;
        await orderFunds(String(result.order_id));
      }
      await refresh();
    }, b);
  };
  $('forms').append(article);
  return f;
}
function build(integrated, selected) {
  $('forms').replaceChildren();
  const order = ['orderId', '订单编号'],
    password = ['password', '再次输入登录密码', 'password'];
  if (!integrated || user.role === 'ADMIN') {
    const query = form('queryForm', '查询订单支付与退款', [order], (d) => orderFunds(d.orderId));
    const funds = node('p');
    funds.id = 'orderFunds';
    funds.setAttribute('role', 'status');
    query.after(funds);
    query.elements.orderId.oninput = () => {
      ++lookupRevision;
      funds.textContent = '';
      if (user.role === 'ADMIN') {
        $('resolveForm').elements.id.value = '';
        $('refundForm').elements.orderId.value = '';
      }
    };
  }
  $('withdrawalPanel').hidden = user.role === 'PASSENGER';
  $('checkout').hidden = user.role !== 'PASSENGER' || (integrated && !selected);
  if (integrated) {
    const link = $('walletAction');
    link.href = user.role === 'PASSENGER' ? '/history.html?status=PAYMENT_REQUESTED' : '/funds/';
    link.textContent = { PASSENGER: '查看待支付订单', DRIVER: '收入报表', ADMIN: '财务报表' }[user.role];
    link.hidden = false;
    orderInput.readOnly = true;
    if (user.role === 'ADMIN') $('walletTitle').textContent = '资金管理';
    document.title = $('walletTitle').textContent + ' · 行间';
  }
  if (user.role === 'PASSENGER') {
    form(
      'preferenceForm',
      '默认支付方式',
      [['channel', '支付方式', 'text', ['ALIPAY', 'WECHAT', 'BALANCE']]],
      (d) => api('/finance/preference', 'PUT', d),
    );
  }
  if (user.role === 'DRIVER') {
    const payout = form(
      'payoutForm',
      '绑定模拟收款账户',
      [['accountLabel', '演示收款账户标识（勿填真实银行卡）'], password],
      (d) => api('/finance/payout-account', 'PUT', d),
    );
    const hint = node('p');
    hint.id = 'payoutStatus';
    hint.className = 'muted';
    payout.before(hint);
    const withdraw = form(
      'withdrawForm',
      '申请模拟提现',
      [['amount', '提现金额 元', 'number'], ['accountLabel', '绑定的模拟收款账户'], password],
      (d) => api('/finance/withdrawals', 'POST', d),
      true,
    );
    withdraw.elements.accountLabel.readOnly = true;
    bindAccount('');
  }
  if (user.role === 'ADMIN') {
    form(
      'topupForm',
      '演示余额充值',
      [['ownerId', '用户编号'], ['amount', '金额 元', 'number'], password],
      (d) => api('/finance/topups', 'POST', d),
      true,
    );
    form(
      'resolveForm',
      '核对未知支付',
      [['id', '支付编号'], ['approved', '核对结果 成功选同意', 'text', ['同意', '拒绝']], password],
      (d) =>
        api('/finance/payments/' + encodeURIComponent(d.id) + '/resolve', 'POST', {
          approved: d.approved,
          password: d.password,
        }),
    );
    form(
      'reviewForm',
      '审核模拟提现',
      [['id', '提现编号'], ['approved', '处理结果', 'text', ['同意', '拒绝']], password],
      (d) =>
        api('/finance/withdrawals/' + encodeURIComponent(d.id) + '/review', 'POST', {
          approved: d.approved,
          password: d.password,
        }),
    );
    form(
      'refundForm',
      '订单退款',
      [order, ['amount', '退款金额 元', 'number'], ['reason', '退款原因'], password],
      ({ orderId, ...d }) => api('/finance/orders/' + orderId + '/refunds', 'POST', d),
      true,
    );
  }
}

async function identity() {
  user = await api('/auth/me');
  const order = new URLSearchParams(location.search).get('orderId');
  const selected = /^[1-9]\d{0,18}$/.test(order);
  const integrated = await ui.mode;
  if (integrated && selected && user.role === 'DRIVER')
    return location.replace('/history.html?orderId=' + order + '#detail');
  build(integrated, selected);
  await ui.identity(user);
  if (selected)
    for (const input of document.querySelectorAll('[name=orderId]')) input.value = order;
  await refresh();
  if (user.role === 'PASSENGER' && orderInput.value) await checkPayment();
  if (user.role === 'DRIVER') bindAccount((await api('/finance/payout-account')).accountLabel);
  if (user.role !== 'PASSENGER') await withdrawals();
  if (user.role === 'ADMIN' && selected) await orderFunds(order);
}
$('refresh').onclick = (e) => run(refresh, e.target);
$('withdrawals').onclick = (e) => run(withdrawals, e.target);
if (token) run(identity);
