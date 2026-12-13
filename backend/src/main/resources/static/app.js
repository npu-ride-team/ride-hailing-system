const $ = (id) => document.getElementById(id);
let token = sessionStorage.getItem('ride.token'),
  user = null,
  refreshing = false;
const statuses = {
  WAITING: '等待接单',
  ACCEPTED: '司机已接单',
  ARRIVED: '司机已到达',
  IN_PROGRESS: '行程中',
  FINISHED: '行程结束',
  PAYMENT_REQUESTED: '等待模拟支付',
  PAID: '已支付完成',
  CANCELLED: '已取消',
};
const { notice } = ui;
async function api(path, method = 'GET', body) {
  const requestToken = token;
  const r = await fetch('/api' + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  const t = await r.text();
  // 退出或换号后丢弃旧身份的在途响应，包括迟到的 401。
  if (requestToken !== token) throw new DOMException('登录身份已改变', 'AbortError');
  let data;
  try {
    data = t ? JSON.parse(t) : null;
  } catch {
    throw Error('后端响应格式异常');
  }
  if (!r.ok) {
    if (r.status === 401) {
      token = null;
      sessionStorage.removeItem('ride.token');
      user = null;
      renderIdentity();
    }
    throw Error(data?.message || '请求失败');
  }
  return data;
}
function node(tag, text, cls) {
  const n = document.createElement(tag);
  if (text !== undefined) n.textContent = text;
  if (cls) n.className = cls;
  return n;
}
function button(text, callback) {
  const b = node('button', text, 'secondary');
  b.onclick = () => run(callback, b);
  return b;
}
async function run(fn, b) {
  if (b) b.disabled = true;
  try {
    await fn();
  } catch (e) {
    if (e.name !== 'AbortError') notice(e.message, true);
  } finally {
    if (b) b.disabled = false;
  }
}
function renderIdentity() {
  const r = user?.role;
  for (const [id, role] of [
    ['passengerPanel', 'PASSENGER'],
    ['driverPanel', 'DRIVER'],
    ['adminPanel', 'ADMIN'],
  ])
    $(id).hidden = r !== role;
  $('availablePanel').hidden = r !== 'DRIVER' || !user.online || !user.approved;
  ui.identity(user);
  $('logout').hidden = !user;
  $('orderTitle').textContent = r === 'ADMIN' ? '全部订单（最近100条）' : '我的订单';
  if (r === 'DRIVER')
    $('driverState').textContent =
      `审核：${user.approved ? '通过' : '等待管理员审核'} · 接单：${user.online ? '已开启' : '未开启'}`;
  if (!user) {
    resetQuote();
    for (const input of $('passengerPanel').querySelectorAll('input')) input.value = input.defaultValue;
    $('vehicle').selectedIndex = 0;
    $('available').replaceChildren();
    $('drivers').replaceChildren();
    $('driverState').textContent = '';
    $('orders').replaceChildren(node('p', '请登录后查看订单。', 'muted'));
    $('events').textContent = '点击订单中的“记录”查看状态变化。';
  }
}
function renderOrders(target, rows, available = false) {
  const root = $(target);
  root.replaceChildren();
  if (!rows.length) {
    root.append(node('p', '暂无订单', 'muted'));
    return;
  }
  for (const o of rows) {
    const card = node('div', undefined, 'order');
    const top = node('div', undefined, 'order-top');
    top.append(node('strong', `订单 #${o.id}`), node('span', statuses[o.status] || o.status, 'badge'));
    top.lastChild.dataset.status = o.status;
    card.append(
      top,
      node('div', `${o.origin_name} → ${o.destination_name}`, 'route'),
      node(
        'p',
        `${o.city} · ${o.distance_km} km · ¥${Number(o.amount).toFixed(2)}${o.driver_id ? ' · 司机 #' + o.driver_id : ''}`,
      ),
    );
    const bs = node('div', undefined, 'buttons');
    if (available) bs.append(button('接单', () => action(o.id, 'accept')));
    else {
      if (user.role === 'PASSENGER' && o.status === 'WAITING')
        bs.append(button('取消订单', () => action(o.id, 'cancel')));
      if (user.role === 'PASSENGER' && o.status === 'PAYMENT_REQUESTED')
        bs.append(
          button('支付账单', () => {
            location.href = '/finance.html?orderId=' + o.id;
          }),
        );
      if (user.role === 'DRIVER') {
        const next = {
          ACCEPTED: ['确认到达', 'arrive'],
          ARRIVED: ['乘客上车 开始行程', 'start'],
          IN_PROGRESS: ['到达终点', 'finish'],
          FINISHED: ['发起收款', 'request-payment'],
        }[o.status];
        if (next) bs.append(button(next[0], () => action(o.id, next[1])));
      }
      bs.append(
        button('记录', async () => {
          const rows = await api(`/orders/${o.id}/events`);
          const actions = {
            CREATE: '创建订单',
            accept: '接单',
            cancel: '取消',
            arrive: '到达上车点',
            start: '开始行程',
            finish: '到达终点',
            'request-payment': '发起收款',
            PAYMENT_CONFIRMED: '已支付',
            REFUND_CONFIRMED: '已退款',
          };
          ui.table(
            'events',
            ['订单 #' + o.id, '操作人', '时间'],
            rows.map((e) => [actions[e.action] || e.action, '#' + e.actor_id, ui.date(e.created_at)]),
            '暂无操作记录',
            rows,
          );
          $('events-panel').scrollIntoView({ block: 'nearest' });
        }),
      );
    }
    card.append(bs);
    root.append(card);
  }
}
async function refresh() {
  if (!token || refreshing) return;
  refreshing = true;
  const previous = token;
  try {
    const current = await api('/auth/me');
    if (previous !== token) return;
    user = current;
    renderIdentity();
    const rows = await api('/orders');
    if (previous !== token) return;
    renderOrders('orders', rows);
    if (user.role === 'DRIVER' && user.approved && user.online)
      renderOrders('available', await api('/orders/available'), true);
    if (user.role === 'ADMIN') {
      const drivers = await api('/admin/drivers');
      $('drivers').replaceChildren();
      for (const d of drivers) {
        const row = node('div', undefined, 'order');
        row.append(node('span', `${d.username} #${d.id} · ${d.approved ? '已通过' : '待审核'} `));
        if (!d.approved)
          row.append(
            button('审核通过', async () => {
              await api(`/admin/drivers/${d.id}/approve`, 'POST');
              notice('已通过司机审核');
              await refresh();
            }),
          );
        $('drivers').append(row);
      }
      if (!drivers.length) $('drivers').append(node('p', '暂无司机账号', 'muted'));
    }
  } finally {
    refreshing = false;
  }
}
async function action(id, action) {
  await api(`/orders/${id}/${action}`, 'POST');
  notice('操作成功');
  await refresh();
}
async function login(register = false) {
  const username = $('username').value.trim(),
    password = $('password').value;
  if (register) await api('/auth/register', 'POST', { username, password, role: $('role').value });
  const result = await api('/auth/login', 'POST', { username, password });
  token = result.token;
  sessionStorage.setItem('ride.token', token);
  $('password').value = '';
  await refresh();
  notice('');
}
$('accessForm').onsubmit = (e) => {
  e.preventDefault();
  run(() => login(), $('login'));
};
$('register').onclick = () => {
  if ($('accessForm').reportValidity()) run(() => login(true), $('register'));
};
$('logout').onclick = () =>
  run(async () => {
    await api('/auth/logout', 'POST');
    token = null;
    user = null;
    sessionStorage.removeItem('ride.token');
    $('accessForm').reset();
    renderIdentity();
    notice('已退出登录');
  });
let currentQuote = null;
function resetQuote() {
  currentQuote = null;
  ui.ticket(null);
}
$('passengerPanel').addEventListener('input', resetQuote);
$('swap').onclick = () => {
  const origin = $('origin'),
    destination = $('destination');
  [origin.value, destination.value] = [destination.value, origin.value];
  resetQuote();
};
function routeInput() {
  return {
    vehicleType: $('vehicle').value,
    city: $('city').value.trim(),
    origin: $('origin').value.trim(),
    destination: $('destination').value.trim(),
    distanceKm: Number($('distance').value),
    durationMinutes: Number($('duration').value),
  };
}
async function quoteForInput() {
  const input = routeInput();
  resetQuote();
  const cities = await api('/pricing/cities');
  const city = cities.find((c) => c.name === input.city || c.code === input.city);
  if (!city) throw Error('该城市尚未开通，请先由管理员配置城市和价格');
  const quote = await api('/pricing/quotes', 'POST', {
    cityCode: city.code,
    vehicleType: input.vehicleType,
    routeId: 'demo:' + input.origin + '→' + input.destination,
    distanceKm: input.distanceKm,
    durationMinutes: input.durationMinutes,
  });
  if (JSON.stringify(input) !== JSON.stringify(routeInput()) || !user)
    throw Error('行程信息已改变，请重新预估');
  currentQuote = { quote, input: JSON.stringify(input) };
  ui.ticket(quote);
  notice('');
  return currentQuote;
}
$('refresh').onclick = () => run(refresh);
$('estimate').onclick = () => run(quoteForInput, $('estimate'));
$('create').onclick = () =>
  run(async () => {
    if (!currentQuote || currentQuote.input !== JSON.stringify(routeInput())) await quoteForInput();
    const input = routeInput();
    const quoteId = currentQuote.quote.id;
    await api('/quoted-orders', 'POST', {
      quoteId,
      origin: input.origin,
      destination: input.destination,
    });
    notice('叫车成功，等待司机接单。结算报价编号 ' + quoteId);
    resetQuote();
    await refresh();
  }, $('create'));
for (const [id, online] of [
  ['online', true],
  ['offline', false],
])
  $(id).onclick = () =>
    run(async () => {
      await api('/driver/online', 'PUT', { online });
      await refresh();
      notice(online ? '已开启接单' : '已结束接单');
    });
api('/health')
  .then(() => {
    $('health').textContent = '本地已连接';
    $('health').dataset.state = 'up';
  })
  .catch(() => {
    $('health').textContent = '后端连接失败';
    $('health').dataset.state = 'down';
  });
run(refresh);
setInterval(() => run(refresh), 3000);
