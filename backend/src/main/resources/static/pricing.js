const el = (id) => document.getElementById(id);
let token = sessionStorage.getItem('ride.token');
async function request(path, method = 'GET', body) {
  const r = await fetch('/api' + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
    },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const data = r.status === 204 ? null : await r.json();
  if (!r.ok) {
    if (r.status === 401 && path !== '/auth/login') {
      sessionStorage.removeItem('ride.token');
      token = null;
      ui.identity(null);
    }
    throw Error(data?.message || '请求失败');
  }
  return data;
}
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
  if (id === 'quoted') {
    ui.ticket(data);
    el('quoteDetails').hidden = false;
    el('quotedorder').elements.quoteId.value = data.id;
  }
  el(id).textContent = JSON.stringify(data, null, 2);
}
let quoteRevision = 0;
function clearQuote() {
  ui.ticket(null);
  el('quoteDetails').hidden = true;
  el('quoted').textContent = '';
  el('quotedorder').elements.quoteId.value = '';
}
el('quote').oninput = () => {
  quoteRevision++;
  clearQuote();
};
function form(id, fn) {
  el(id).onsubmit = async (e) => {
    e.preventDefault();
    const button = e.submitter;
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
async function identity() {
  const u = await request('/auth/me');
  ui.identity(u);
  el('settlement').hidden = u.role !== 'ADMIN' && u.role !== 'DRIVER';
  el('admin').hidden = u.role !== 'ADMIN';
  el('passenger').hidden = u.role !== 'PASSENGER';
  await cities();
}
async function cities() {
  show('cities', await request('/pricing/cities'));
}
form('login', async (r) => {
  const result = await request('/auth/login', 'POST', r);
  token = result.token;
  sessionStorage.setItem('ride.token', token);
  el('login').reset();
  location.reload();
});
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
form('quote', async (r) => {
  const revision = quoteRevision;
  clearQuote();
  const quote = await request('/pricing/quotes', 'POST', numeric(r, ['distanceKm', 'durationMinutes']));
  if (revision !== quoteRevision) throw Error('行程信息已改变，请重新报价');
  show('quoted', quote);
});
form('bill', async (r) => {
  el('billed').textContent = '';
  const id = r.orderId;
  delete r.orderId;
  show(
    'billed',
    await request(
      '/pricing/orders/' + encodeURIComponent(id) + '/bill',
      'POST',
      numeric(r, ['distanceKm', 'durationMinutes']),
    ),
  );
});
form('getbill', async (r) => {
  el('billed').textContent = '';
  show('billed', await request('/pricing/orders/' + encodeURIComponent(r.id) + '/bill'));
});
el('reload').onclick = () => cities().catch((e) => ui.notice(e.message, true));
if (token) identity().catch((e) => ui.notice(e.message, true));

form('quotedorder', async (r) => show('createdorder', await request('/quoted-orders', 'POST', r)));
