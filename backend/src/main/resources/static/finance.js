const $ = (id) => document.getElementById(id);
const { api, token, requestKey } = ui;
const paymentForm = $('paymentForm');
const privacy = $('privacyToggle');
privacy.onclick = () => {
  const masked = privacy.getAttribute('aria-pressed') !== 'true';
  privacy.setAttribute('aria-pressed', String(masked));
  privacy.title = masked ? '显示余额' : '隐藏余额';
  privacy.setAttribute('aria-label', privacy.title);
  $('workspace').classList.toggle('wallet-masked', masked);
  $('books').parentElement.inert = masked;
  $('walletLinks').inert = masked;
  $('checkout').inert = masked;
  $('balance').setAttribute('aria-hidden', String(masked));
};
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
  REJECTED: '已驳回',
  UNASSIGNED: '待认定',
  DRIVER: '司机',
  PLATFORM: '平台',
  PASSENGER: '乘客',
  OTHER: '其他',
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

const pageNumber = { 'passenger-statement': 1, ledger: 1, withdrawals: 1, reconciliation: 1 };
const sequence = { 'passenger-statement': 0, ledger: 0, withdrawals: 0, reconciliation: 0 };
const filters = { 'passenger-statement': {}, ledger: {}, withdrawals: {}, reconciliation: {} };

function action(text, fn) {
  const button = node('button', text);
  button.className = 'secondary finance-row-action';
  button.type = 'button';
  button.onclick = () => run(fn, button);
  return button;
}

function pager(target, data, load) {
  const { page, size, total } = data;
  const pages = Math.max(1, Math.ceil(total / size));
  if (user.role !== 'ADMIN' && pages === 1) {
    $(target).replaceChildren();
    return;
  }
  const prev = action('上一页', () => load(page - 1));
  const next = action('下一页', () => load(page + 1));
  prev.disabled = page <= 1;
  next.disabled = page >= pages;
  $(target).replaceChildren(node('span', '共 ' + total + ' 条　' + page + ' / ' + pages), prev, next);
}

async function loadPage(name, page, render) {
  const seq = ++sequence[name];
  const params = new URLSearchParams({ ...filters[name], page, size: 12 });
  let data;
  try {
    data = await api('/finance/' + name + '?' + params);
  } catch (error) {
    if (sequence[name] !== seq || error.name === 'AbortError') return;
    const ids = {
      ledger: ['ledger', 'ledgerPages'],
      'passenger-statement': ['statementRows', 'statementPages'],
      withdrawals: ['withdrawalList', 'withdrawalPages'],
    };
    if (user.role === 'ADMIN' || !ids[name]) throw error;
    const [container, pages] = ids[name];
    $(pages).replaceChildren();
    if (name === 'ledger') $('ledgerTotals').replaceChildren();
    if (name === 'passenger-statement') {
      $('walletSummary').textContent = '账单汇总暂不可用';
      document.querySelector('[aria-controls="statement"]').textContent = '行程账单';
    }
    walletBook.failure(container, '暂时无法读取记录', () => loadPage(name, page, render));
    return;
  }
  if (sequence[name] !== seq) return;
  if (!data.items.length && page > 1) {
    return loadPage(name, Math.max(1, Math.ceil(data.total / data.size)), render);
  }
  pageNumber[name] = page;
  render(data);
}

function applyFilter(formName, name, load) {
  const form = $(formName);
  form.onsubmit = (e) => {
    e.preventDefault();
    filters[name] = Object.fromEntries([...new FormData(form)].filter(([, value]) => value));
    run(() => load(1), form.querySelector('button'));
  };
}

function ledger(page = pageNumber.ledger) {
  return loadPage('ledger', page, (data) => {
    walletBook.ledgerRows(data);
    pager('ledgerPages', data, ledger);
  });
}

let walletVersion = 0;
let availableReady = false;
async function readBalance() {
  const version = ++walletVersion;
  let w;
  try {
    w = await api('/finance/wallet');
  } catch (error) {
    if (version !== walletVersion || error.name === 'AbortError') return;
    $('walletTime').textContent = '余额未更新，请刷新';
    availableReady = false;
    if (user.role === 'DRIVER') {
      earnings.setAvailable(0);
      syncWithdraw();
    }
    throw error;
  }
  if (version !== walletVersion) return;
  const balances = [];
  if (user.role === 'PASSENGER') {
    balances.push(['可用余额', ui.money(w.balance)], ['默认支付', labels[w.default_channel]]);
    if (!paymentForm.dataset.ready) {
      setChannel(w.default_channel);
      paymentForm.dataset.ready = 'true';
    }
  } else {
    availableReady = true;
    earnings.setAvailable(w.withdrawable);
    syncWithdraw();
    balances.push(['可提现余额', ui.money(w.withdrawable)], ['提现冻结', ui.money(w.withdrawal_hold)]);
    if (w.pending_refunds > 0) balances.push(['退款预留', ui.money(w.pending_refunds)]);
    $('walletSummary').replaceChildren(
      walletBook.amounts('今日净收入', ui.money(w.today_net)),
      walletBook.amounts('今日分账', ui.money(w.today_income)),
      walletBook.amounts('今日扣回', ui.money(w.today_refunds)),
    );
  }
  const previous = new Map(
    Array.from($('balance').children, (item) => [item.firstChild.textContent, item.lastChild.textContent]),
  );
  $('balance').replaceChildren();
  for (const [title, value] of balances) {
    const item = node('div');
    const amount = node('dd', value);
    if (previous.get(title) !== String(value)) amount.classList.add('value-change');
    item.append(node('dt', title), amount);
    $('balance').append(item);
  }
  $('walletTime').textContent = '余额更新于 ' + new Date().toLocaleTimeString('zh-CN', { hour12: false });
}

async function refresh() {
  if (user.role === 'ADMIN') return financeAdmin.refresh();
  const jobs = [run(readBalance), run(ledger)];
  if (user.role === 'DRIVER')
    jobs.push(
      run(() => financeAdmin.driverPage()),
      earnings.load(),
    );
  else jobs.push(run(() => walletBook.statement()));
  await Promise.all(jobs);
}
function withdrawals(page = pageNumber.withdrawals) {
  return loadPage('withdrawals', page, (data) => {
    if (user.role === 'ADMIN') financeAdmin.withdrawalRows(data.items);
    else walletBook.withdrawalRows(data.items);
    pager('withdrawalPages', data, withdrawals);
  });
}

function reconcile(page = pageNumber.reconciliation) {
  return loadPage('reconciliation', page, (data) => {
    financeAdmin.reconciliationRows(data.items);
    pager('reconcilePages', data, reconcile);
  });
}

function paymentStatus(message, state = '') {
  $('paymentStatus').textContent = message;
  $('paymentStatus').dataset.state = state;
}
function clearBill() {
  $('reportLink').hidden = true;
  $('reportLink').removeAttribute('href');
  $('billFeedback').hidden = true;
  $('billFeedback').removeAttribute('href');
  pay.disabled = true;
  pay.textContent = '确认支付';
  $('billAmount').textContent = '¥ —';
  $('billDetail').textContent = '';
  $('receipt').textContent = '';
  $('netPaid').textContent = '';
  paymentForm.querySelector('.fields').hidden = true;
  pay.hidden = true;
  paymentStatus('输入订单编号，核对账单后付款。');
}
function showBill(bill) {
  const feedback = $('billFeedback');
  feedback.href = '/journey.html?id=' + bill.orderId + '#reportPanel';
  feedback.hidden = !bill.orderId;
  const report = $('reportLink');
  report.href = '/funds/?orderId=' + bill.orderId;
  ui.mode.then((integrated) => {
    if (report.search === '?orderId=' + bill.orderId) report.hidden = !integrated || bill.status !== 'SUCCESS';
  });
  $('billAmount').textContent = ui.money(bill.amount);
  $('billDetail').textContent =
    '订单 #' + bill.orderId + '　' + bill.distanceKm + ' 公里　' + bill.durationMinutes + ' 分钟';
  $('receipt').textContent = bill.paymentId
    ? labels[bill.channel] + '　支付编号 ' + bill.paymentId
    : '账单编号 ' + bill.billId;
  const status = {
    SUCCESS:
      '支付成功' +
      (bill.refunded ? '，已退回 ' + ui.money(bill.refunded) : '') +
      (bill.pendingRefund ? '，退款处理中 ' + ui.money(bill.pendingRefund) : '') +
      (bill.refundStatus === 'FULL' ? '，已全额退款' : bill.refundStatus === 'FAILED' ? '，退款未通过' : ''),
    UNKNOWN: '支付结果未知，请等待管理员核对后查询，切勿重复支付。',
    PENDING: '支付处理中，请稍后查询。',
    FAILED: '本次模拟支付失败，未扣款。请确认渠道后重试。',
    UNPAID: bill.canPay ? '待支付，请核对最终金额。' : '暂不可支付，请稍后再核对账单。',
  };
  paymentStatus(status[bill.status] || '请核对订单状态。', bill.status);
  const last = $('resultText').dataset;
  if (bill.paymentId && last.paymentId === bill.paymentId && last.status !== bill.status) {
    // 异步核对已完成时，操作结果与账单保持一致。
    showResult('paymentForm', bill);
  }
  $('netPaid').textContent =
    bill.status === 'SUCCESS' && bill.refunded > 0
      ? '退款后实付 ' + ui.money((Math.round(bill.amount * 100) - Math.round(bill.refunded * 100)) / 100)
      : '';
  paymentForm.querySelector('.fields').hidden = !bill.canPay;
  pay.hidden = !bill.canPay;
  pay.disabled = !bill.canPay;
  pay.textContent = bill.canPay ? '确认支付 ' + ui.money(bill.amount) : '确认支付';
}

let revision = 0;
let timer;
let paying = false;
// 仅保留本标签页、当前用户和该笔订单的请求键。联网或刷新仅查账，不自动付款。
const paymentKey = (id) => 'ride.finance.' + user.id + '.payment.' + id;
async function checkPayment(failures = 0, polling = false) {
  clearTimeout(timer);
  const current = ++revision;
  const id = orderInput.value;
  clearBill();
  if (!orderInput.validity.valid) return;
  paymentStatus('正在核对账单…');
  try {
    const bill = await api('/finance/orders/' + id + '/checkout');
    if (current !== revision) return;
    if (['FAILED', 'SUCCESS'].includes(bill.status) && sessionStorage.getItem(paymentKey(id))) {
      sessionStorage.removeItem(paymentKey(id));
      if (bill.status === 'FAILED') paymentForm.elements.outcome.value = 'SUCCESS';
    }
    showBill(bill);
    if (paying || polling) await run(refresh);
    if (current === revision && (['UNKNOWN', 'PENDING'].includes(bill.status) || bill.pendingRefund > 0)) {
      timer = setTimeout(() => checkPayment(0, true), 15000);
    }
  } catch (e) {
    if (current !== revision || e.name === 'AbortError') return;
    const retry =
      (polling || sessionStorage.getItem(paymentKey(id))) &&
      failures < 3 &&
      (e.transport || [502, 503, 504].includes(e.status)) &&
      navigator.onLine;
    paymentStatus(e.message + (retry ? '，稍后自动核对。' : '，请重新核对账单。'), 'error');
    if (retry) timer = setTimeout(() => checkPayment(failures + 1, true), 5000 * 2 ** failures);
  }
}
orderInput.oninput = () => {
  clearTimeout(timer);
  revision++;
  clearBill();
  if (orderInput.validity.valid) timer = setTimeout(checkPayment, 350);
};
$('checkPayment').onclick = () => {
  if (orderInput.reportValidity()) run(() => checkPayment(0, true), $('checkPayment'));
};
paymentForm.onsubmit = async (e) => {
  e.preventDefault();
  if (pay.disabled || paying) return;
  if (!navigator.onLine) return ui.notice('离线时无法支付，联网后请先核对账单。', true);
  const { orderId, channel, outcome } = Object.fromEntries(new FormData(paymentForm));
  const key = sessionStorage.getItem(paymentKey(orderId)) || requestKey();
  sessionStorage.setItem(paymentKey(orderId), key);
  paying = true;
  revision++;
  clearTimeout(timer);
  for (const control of paymentForm.elements) control.disabled = true;
  paymentStatus('正在提交支付…');
  ui.notice('');
  try {
    const result = await api('/finance/orders/' + orderId + '/payments', 'POST', {
      requestKey: key,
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
    paying = false;
    for (const control of paymentForm.elements) if (control !== pay) control.disabled = false;
  }
};

let accountVersion = 0;
async function readAccount() {
  const version = ++accountVersion;
  try {
    const account = await api('/finance/payout-account');
    if (version === accountVersion) bindAccount(account.accountLabel || '');
  } catch (error) {
    if (version !== accountVersion || error.name === 'AbortError') return;

    bindAccount('');
    $('payoutStatus').textContent = '收款账户未更新，请刷新后再操作。';
    $('payoutForm').hidden = true;
    throw error;
  }
}
function bindAccount(label) {
  accountVersion++;
  walletBook.payout(label);
  $('payoutStatus').textContent = label ? label : '首次提现需要绑定教学收款账户。';
  $('cashJump').href = '#cashBinding';
  $('cashJump').textContent = label ? '申请提现' : '绑定收款';
  $('withdrawForm').elements.accountLabel.value = label;
  syncWithdraw();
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
      '　' +
      ui.money(result.amount) +
      '　支付编号 ' +
      paymentId,
    preferenceForm: () => '已将默认支付方式设为' + labels[result.default_channel],
    payoutForm: () => '已绑定模拟收款账户 ' + result.accountLabel,
    withdrawForm: () => '提现' + state + '　' + ui.money(result.amount) + '　提现编号 ' + result.id,
    queryForm: () => '共 ' + result.payments.length + ' 笔支付尝试，' + result.refunds.length + ' 笔退款。',
  };
  target.dataset.paymentId = id === 'paymentForm' ? paymentId : '';
  target.dataset.status = result.status || '';
  target.textContent = text[id]();
  if (id !== 'queryForm') $('resultPanel').hidden = true;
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
  if (!payments.length) {
    $('orderFunds').textContent = '订单 #' + orderId + ' 暂无支付记录';
  } else {
    const bill = await api('/finance/orders/' + orderId + '/checkout');
    if (revision !== lookupRevision) throw new DOMException('订单已切换', 'AbortError');
    const status = '订单 #' + orderId + '　' + ui.money(bill.amount) + '　支付' + labels[bill.status];
    $('orderFunds').textContent =
      bill.status === 'SUCCESS'
        ? status +
          '　已退 ' +
          ui.money(bill.refunded) +
          '　可退 ' +
          ui.money(bill.refundable) +
          (bill.pendingRefund ? '　在途 ' + ui.money(bill.pendingRefund) : '')
        : status + (bill.paymentId ? '　支付编号 ' + bill.paymentId : '');
    for (const refund of refunds) {
      const row = node(
        'span',
        (refund.status === 'PENDING' ? '退款处理中' : '退款' + labels[refund.status]) +
          '　' +
          ui.money(refund.amount) +
          (refund.responsibility ? '，责任方 ' + labels[refund.responsibility] : '') +
          (refund.note ? '　' + refund.note : ''),
      );
      $('orderFunds').append(node('br'), row);
    }
  }
  return { payments, refunds };
}

// 结果未知时只保存本账号的请求键。恢复页面只查账，绝不自动重放提现。
let checkWithdrawal;
function withdrawalGuard(form, submit) {
  const storage = 'ride.finance.' + user.id + '.withdrawForm';
  const pending = () => sessionStorage.getItem(storage);
  const status = node('p');
  status.id = 'withdrawRecovery';
  status.setAttribute('role', 'status');
  const check = action('核对上次申请', () => recover());
  check.id = 'checkWithdrawal';
  form.append(status, check);
  let busy = false;
  function update() {
    check.hidden = !pending();
    check.disabled = busy;
    submit.disabled = busy || !availableReady || !form.elements.accountLabel.value;
    submit.textContent = pending() ? '核对并重试原申请' : '提交提现申请';
  }
  async function completed(result, recovered) {
    if (!result?.id || !result.status) throw Error('未收到有效的提现凭证，请核对上次申请');
    sessionStorage.removeItem(storage);
    form.elements.amount.value = '';
    form.elements.amount.setCustomValidity('');
    form.elements.password.value = '';
    status.textContent = (recovered ? '已核对上次申请，' : '申请已登记，') + '请在提现进度中查看结果。';
    showResult('withdrawForm', result);
    status.className = 'book-confirmed';
    walletBook.show('withdrawalPanel');
    $('withdrawalFilter').reset();
    filters.withdrawals = {};
    await run(() => Promise.all([withdrawals(1), refresh()]));
  }
  async function lookup() {
    const key = pending();
    if (!key) return false;
    const data = await api('/finance/withdrawals/lookup', 'POST', { requestKey: key });
    if (data?.found === true) {
      await completed(data.withdrawal, true);
      return true;
    }
    if (data?.found !== false) throw Error('提现核对结果异常，请稍后再查');
    status.textContent = '暂未查到记录，原请求可能仍在处理。请稍后核对，或按原金额与账户重试。';
    return false;
  }
  async function recover() {
    if (busy || !pending()) return;
    busy = true;
    update();
    try {
      await lookup();
    } catch (e) {
      status.textContent = '上次提现尚未确认，请恢复连接后核对。';
      throw e;
    } finally {
      busy = false;
      update();
    }
  }
  checkWithdrawal = recover;
  form.onsubmit = (e) => {
    e.preventDefault();
    if (busy || submit.disabled) return;
    if (!navigator.onLine) return ui.notice('当前离线，未发起提现。请联网后核对记录。', true);
    const data = Object.fromEntries(new FormData(form));
    data.amount = Number(data.amount);
    status.className = '';
    const retry = !!pending();
    if (
      !window.confirm(
        (retry ? '仅重试原申请' : '确认申请教学提现') +
          ' ' +
          ui.money(data.amount) +
          '，收款账户 ' +
          data.accountLabel +
          '？提交后金额将冻结，等待管理员审核。',
      )
    ) {
      form.elements.password.value = '';
      return;
    }
    busy = true;
    update();
    run(async () => {
      try {
        if (retry && (await lookup())) return;
        data.requestKey = pending() || requestKey();
        sessionStorage.setItem(storage, data.requestKey);
        let result;
        try {
          result = await api('/finance/withdrawals', 'POST', data);
          if (!result?.id || !result.status) throw Error('提现响应不完整');
        } catch (error) {
          if (error.name === 'AbortError') throw error;
          if (!retry && [400, 403, 409, 422].includes(error.status)) {
            sessionStorage.removeItem(storage);
            status.textContent = error.message;
            throw error;
          }
          status.textContent = '未确认提现结果，请勿重复申请。';
          if (await lookup()) return;
          throw error;
        }
        await completed(result, false);
      } finally {
        form.elements.password.value = '';
        busy = false;
        update();
      }
    });
  };
  update();
  return update;
}
let syncWithdraw;

function form(id, title, fields, callback) {
  const article = node('article');
  const f = node('form');
  f.id = id;
  article.append(node('h2', title), f);
  for (const [name, label, type = 'text', options] of fields) {
    const l = node('label', label);
    let input;
    if (id === 'preferenceForm') {
      const icons = {
        ALIPAY: 'M3 5h18v14H3zM3 10h18M7 15h3',
        WECHAT: 'M21 11a9 8 0 0 1-11 8l-5 2 1-4a9 8 0 1 1 15-6ZM9 10h.2m5.8 0h.2',
        BALANCE: 'M20 8H5a2 2 0 0 1 0-4h12v4M3 6v12a2 2 0 0 0 2 2h15V8M20 12h-6v4h6',
      };
      for (const value of options) {
        const choice = node('label'),
          radio = node('input');
        radio.type = 'radio';
        radio.name = name;
        radio.value = value;
        radio.required = true;
        choice.append(walletBook.glyph(icons[value]), node('span', labels[value]), radio);
        f.append(choice);
      }
      continue;
    }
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
      if (type === 'password') {
        input.autocomplete = 'current-password';
        input.placeholder = '请输入登录密码';
      }
    }
    input.name = name;
    input.required = true;
    input.maxLength = name === 'reason' ? 200 : 80;
    l.append(input);
    f.append(l);
  }
  const b = node(
    'button',
    { withdrawForm: '提交提现申请', payoutForm: '绑定账户', preferenceForm: '保存默认方式', queryForm: '查询订单' }[id],
  );
  b.type = 'submit';
  f.append(b);
  $('forms').append(article);
  if (id === 'withdrawForm') {
    syncWithdraw = withdrawalGuard(f, b);
    return f;
  }
  f.onsubmit = (e) => {
    e.preventDefault();
    if (!navigator.onLine) return ui.notice('网络已断开，表单尚未提交。', true);
    run(async () => {
      const d = Object.fromEntries(new FormData(f));
      let result;
      try {
        result = await callback(d);
      } finally {
        for (const input of f.querySelectorAll('input[type=password]')) input.value = '';
      }
      showResult(id, result);
      if (id === 'preferenceForm') {
        $('preferenceNote').textContent = $('resultText').textContent;
        $('preferenceNote').className = 'book-confirmed';
      }
      if (id === 'preferenceForm') setChannel(result.default_channel);
      else if (id === 'payoutForm') bindAccount(result.accountLabel);
      else $('resultPanel').scrollIntoView({ block: 'nearest' });
      await refresh();
    }, b);
  };
  return f;
}
function build(integrated, selected) {
  $('forms').replaceChildren();
  const order = ['orderId', '订单编号'],
    password = ['password', '再次输入登录密码', 'password'];
  if (!integrated && user.role !== 'ADMIN') {
    const query = form('queryForm', '查询订单支付与退款', [order], (d) => orderFunds(d.orderId));
    const funds = node('p');
    funds.id = 'orderFunds';
    funds.setAttribute('role', 'status');
    query.after(funds);
    query.elements.orderId.oninput = () => {
      ++lookupRevision;
      funds.textContent = '';
    };
  }
  const admin = user.role === 'ADMIN';
  document.body.dataset.role = user.role;
  $('reconciliation').hidden = !admin;
  $('ownerFilter').hidden = !admin;
  $('ledgerPanel').hidden = admin;
  $('withdrawalPanel').hidden = user.role === 'PASSENGER';
  if (admin) {
    $('refresh').textContent = '刷新账务';
    $('withdrawalFilter').elements.status.value = 'PENDING';
    filters.withdrawals = { status: 'PENDING' };
    applyFilter('reconcileFilter', 'reconciliation', reconcile);
  }
  applyFilter('withdrawalFilter', 'withdrawals', withdrawals);
  $('checkout').hidden = user.role !== 'PASSENGER' || (integrated && !selected);
  if (integrated) {
    const link = $('walletAction');
    link.href = user.role === 'PASSENGER' ? '/history.html?status=PAYMENT_REQUESTED' : '/funds/';
    link.textContent = { PASSENGER: '查看待支付订单', DRIVER: '收入报表', ADMIN: '财务报表' }[user.role];
    link.hidden = false;
    orderInput.readOnly = true;
    if (user.role === 'ADMIN') $('walletTitle').textContent = '资金管理';
    document.title = $('walletTitle').textContent + ' - 行间';
  }
  if (user.role === 'PASSENGER') {
    form('preferenceForm', '默认支付方式', [['channel', '支付方式', 'text', ['ALIPAY', 'WECHAT', 'BALANCE']]], (d) =>
      api('/finance/preference', 'PUT', d),
    );
  }
  if (user.role === 'DRIVER') {
    const payout = form(
      'payoutForm',
      '收款账户',
      [['accountLabel', '演示收款账户标识（勿填真实银行卡）'], password],
      (d) => api('/finance/payout-account', 'PUT', d),
    );
    const hint = node('p');
    hint.id = 'payoutStatus';
    hint.className = 'muted';
    hint.setAttribute('role', 'status');
    payout.before(hint);
    const withdraw = form('withdrawForm', '申请提现', [
      ['amount', '提现金额（元）', 'number'],
      ['accountLabel', '提现至'],
      password,
    ]);
    withdraw.elements.accountLabel.readOnly = true;
    withdraw.elements.accountLabel.closest('label').hidden = true;
    earnings.setup(withdraw);
  }
  if (admin) financeAdmin.mount(integrated);
  else {
    walletBook.setup(user.role === 'DRIVER', integrated);
    if (user.role === 'DRIVER') bindAccount('');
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
  if (user.role === 'ADMIN') {
    await refresh();
    return;
  }
  if (selected) orderInput.value = order;
  await reloadWallet();
}
async function reloadWallet() {
  const jobs = [run(refresh)];
  if (user.role === 'DRIVER') jobs.push(run(readAccount), run(withdrawals), run(checkWithdrawal));
  if (user.role === 'PASSENGER' && !paying && orderInput.validity.valid) jobs.push(run(checkPayment));
  await Promise.all(jobs);
}
$('refresh').onclick = (e) => run(reloadWallet, e.currentTarget);
$('withdrawals').onclick = (e) =>
  run(async () => {
    await withdrawals();
    if (user.role === 'DRIVER') await refresh();
  }, e.currentTarget);
// 只恢复读取，不重建表单或再次发起资金操作。
window.addEventListener('ride:reconnected', () => {
  if (user) run(reloadWallet);
});
if (token) run(identity);
