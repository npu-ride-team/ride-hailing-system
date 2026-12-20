const el = (id) => document.getElementById(id);
const { api: request, token } = ui;
function show(id, data) {
  if (id === 'cities') {
    ui.table(
      id,
      ['城市', '编码', '状态'],
      data.map((c) => [c.name, c.code, c.enabled ? '开通' : '停用']),
      '暂无城市，请管理员先配置城市和价格。',
      data,
    );
    return;
  }
  if (id === 'rules') {
    const rules = Array.isArray(data) ? data : [data];
    ui.table(
      id,
      ['城市', '车型', '版本', '起步价', '含公里数', '每公里', '每分钟'],
      rules.map((r) => [
        r.city_code,
        r.vehicle_type,
        r.version,
        ui.money(r.base_amount),
        r.included_km,
        ui.money(r.per_km),
        ui.money(r.per_minute),
      ]),
      '暂无价格版本',
      data,
    );
    el('rules').scrollIntoView({ block: 'nearest' });
    return;
  }
}

function form(id, fn) {
  el(id).onsubmit = async (e) => {
    e.preventDefault();
    const button = e.submitter || e.target.querySelector('button');
    if (button.disabled) return;
    button.disabled = true;
    try {
      await fn(Object.fromEntries(new FormData(e.target)));
      ui.notice('操作成功');
    } catch (err) {
      ui.notice(err.message, true);
    } finally {
      button.disabled = false;
    }
  };
}
function numeric(r, names) {
  for (const name of names) r[name] = Number(r[name]);
  return r;
}
function showBill(bill) {
  el('settlement').hidden = true;
  el('billed').textContent = '最终账单 ' + ui.money(bill.amount) +
    ' · 实际 ' + bill.distance_km + ' 公里 · ' + bill.duration_minutes + ' 分钟';
}

async function openSettlement(id) {
  document.title = '订单结算 · 行间';
  el('settlementTitle').textContent = '订单 #' + id + ' · 行程结算';
  el('settlementPanel').hidden = false;
  el('backToOrder').href = '/history.html?orderId=' + id + '#detail';
  const order = await request('/orders/' + id);
  el('tripSummary').textContent = order.origin_name + ' → ' + order.destination_name;
  if (order.bill_id) {
    showBill(await request('/pricing/orders/' + id + '/bill'));
    return;
  }
  if (order.status !== 'FINISHED' || !order.quote_id) {
    el('billed').textContent = '只有已到达终点且绑定报价的订单可以结算。';
    return;
  }
  // 订单与原报价均来自服务端。该入口只允许核对已结束行程的实际用量。
  form('bill', async (data) => {
    const bill = await request('/pricing/orders/' + id + '/bill', 'POST', {
      quoteId: order.quote_id,
      ...numeric(data, ['distanceKm', 'durationMinutes']),
    });
    showBill(bill);
  });
  el('settlement').hidden = false;
}

async function identity() {
  const user = await request('/auth/me');
  if (user.role !== 'ADMIN') return location.replace('/');
  await ui.identity(user);
  const id = new URLSearchParams(location.search).get('orderId');
  if (id !== null) {
    if (!/^[1-9]\d{0,18}$/.test(id)) return location.replace('/history.html');
    return openSettlement(id);
  }
  el('admin').hidden = el('cityQuery').hidden = false;
  await cities();
}

async function cities() {
  show('cities', await request('/pricing/cities'));
}
form('city', async (r) => {
  r.enabled = r.enabled === 'true';
  await request('/pricing/cities', 'POST', r);
  await cities();
});
form('rule', async (r) =>
  show(
    'rules',
    await request(
      '/pricing/rules',
      'POST',
      numeric(r, ['baseAmount', 'includedKm', 'perKm', 'perMinute']),
    ),
  ),
);
form('history', async (r) =>
  show('rules', await request('/pricing/rules?cityCode=' + encodeURIComponent(r.cityCode))),
);
el('reload').onclick = () => cities().catch((e) => ui.notice(e.message, true));
if (token) identity().catch((error) => {
  if (error.name !== 'AbortError') ui.notice(error.message, true);
});
