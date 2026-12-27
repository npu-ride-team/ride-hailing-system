import { pageHelp } from './page-help.js';
import { answer, asksCityStatus, intent, recommend, states } from './answers.js';
import { mountDesk } from './support.js?v=desk11';

export function mount(ui, live = false) {
  if (document.getElementById('tang-xiaotian')) return;
  const host = document.createElement('div');
  host.id = 'tang-xiaotian';
  const root = host.attachShadow({ mode: 'open' });
  const $ = (id) => root.getElementById(id);
  const el = (tag, text, cls) => {
    const n = document.createElement(tag);
    if (text != null) n.textContent = text;
    if (cls) n.className = cls;
    return n;
  };
  const btn = (text, fn, cls) => {
    const b = el('button', text, cls);
    b.type = 'button';
    b.onclick = fn;
    return b;
  };
  // Only a static shell uses markup. Every message, route label and guide uses text nodes.
  root.innerHTML = `
    <link rel="stylesheet" href="/tang/panel.css?v=desk11">
    <button id="orb" aria-label="打开唐小天出行助手" aria-expanded="false" title="唐小天，点击咨询，拖动换位置">
      <small hidden></small><img src="/tang/tang.png" alt="" draggable="false"><canvas hidden aria-hidden="true"></canvas><b>唐小天</b>
    </button>
    <section hidden id="panel" role="dialog" aria-label="唐小天出行助手">
      <header><div id="portrait"></div><div><h2>唐小天</h2><p id="mode">行间出行助手</p></div>
        <div class="tools"><button id="tiny" title="缩成小图标" aria-label="缩成小图标">−</button>
        <button id="expand" title="切换大小" aria-label="切换大小">⛶</button>
        <button id="close" title="收起" aria-label="收起助手">×</button></div>
      </header>
      <div id="scope" hidden><strong></strong><button id="switch">切换订单</button></div>
      <div id="picker" hidden></div>
      <div id="body">
        <div id="intro" class="intro"><h3>你好呀，我是唐小天！</h3>
        <p>从叫车到结账，有疑问就来找我。选一笔订单，我可以帮你逐项核对车费。</p></div>
        <div id="log" role="log" aria-live="polite"></div>
        <div id="ideas"><div class="row heading"><span><span class="spark">✦</span>猜你想问</span><button class="link" id="refresh">↻ 换一批</button></div><div id="choices"></div></div>
      </div>
      <div id="desk" hidden></div>
      <div id="hint" role="status" hidden></div>
      <footer>
        <div id="shortcuts">
          <button class="pill" id="suggest">猜你想问</button>
          <button class="pill" id="pricing">计价规则</button>
          <button class="pill" id="reset">新对话</button>
          <button class="pill" id="human">人工客服</button>
        </div>
        <form id="chat"><textarea rows="1" maxlength="400" aria-label="咨询内容" placeholder="问问这页怎么用、字段含义或订单问题…"></textarea>
          <button id="send" aria-label="发送" title="发送">↑</button></form>
        <small><button id="cloud" type="button" class="link" hidden></button><span id="engine">本地智能问答</span>　金额以账单为准</small>
      </footer>
    </section>`;
  const orb = $('orb'),
    panel = $('panel'),
    body = $('body'),
    log = $('log'),
    input = root.querySelector('textarea');
  const pic = orb.querySelector('img'),
    canvas = orb.querySelector('canvas'),
    tip = orb.querySelector('small');
  host.style.visibility = 'hidden';
  root.querySelector('link').onload = () => (host.style.visibility = 'visible');
  const slot = document.querySelector('[data-assistant-dock]');
  const narrow = matchMedia('(max-width:740px)');
  const floatingTitle = orb.title;
  let dock;
  function rehome() {
    const modal = document.querySelector('dialog[open]:modal');
    const profile = narrow.matches && document.querySelector('#appHeader .profile');
    dock = slot || (!modal && profile);
    const frame = dock || modal || document.body;
    if (host.parentElement === frame) return;
    host.toggleAttribute('docked', Boolean(dock));
    orb.title = dock ? '点击咨询唐小天' : floatingTitle;
    if (dock) orb.style.cssText = '';
    if (frame === profile) frame.prepend(host);
    else frame.append(host);
  }
  window.addEventListener('ride:header-ready', rehome);
  narrow.addEventListener('change', () => {
    rehome();
    position();
  });
  rehome();
  new MutationObserver(rehome).observe(document.body, { attributes: true, subtree: true, attributeFilter: ['open'] });
  let model,
    poseTimer,
    tipTimer,
    style = {},
    lastTouch = Date.now();
  const applyStyle = (value) => {
    style = value;
    model?.dress(value);
    host.dataset.scale = value.size;
    pic.style.filter =
      'hue-rotate(' + ({ red: 0, jade: 154, blue: 212, purple: 271, honey: 32 }[value.outfit] || 0) + 'deg)';
    position();
  };
  window.addEventListener('ride-style', (e) => applyStyle(e.detail));
  window.addEventListener('ride-celebrate', (e) => {
    pose('happy');
    bubble(e.detail);
  });
  const touch = () => {
    lastTouch = Date.now();
  };
  window.addEventListener('pointerdown', touch, { passive: true });
  window.addEventListener('keydown', touch);
  setInterval(() => {
    if (!document.hidden && style.motion !== false && panel.hidden && Date.now() - lastTouch > 60000) {
      pose(Math.random() < 0.5 ? 'sleep' : 'stretch');
      lastTouch = Date.now();
    }
  }, 15000);
  const pose = (name) => {
    clearTimeout(poseTimer);
    model?.pose(name);
    if (['wave', 'happy', 'sleep', 'stretch', 'pet'].includes(name))
      poseTimer = setTimeout(() => model?.pose('idle'), 2300);
  };
  import('./horse.js')
    .then(({ horse }) => {
      model = horse(canvas);
      model.dress(style);
      canvas.hidden = false;
      pic.hidden = true;
      pose('wave');
      canvas.addEventListener('webglcontextlost', () => {
        canvas.hidden = true;
        pic.hidden = false;
      });
    })
    .catch(() => {
      pic.hidden = false;
    });
  function bubble(text) {
    if (!panel.hidden || orb.classList.contains('tiny') || style.hints === 'off') return;
    const key = 'tang.daily.' + ownerId;
    const date = new Date().toDateString();
    if (style.hints === 'daily' && localStorage.getItem(key) === date) return;
    if (style.hints === 'daily') localStorage.setItem(key, date);
    clearTimeout(tipTimer);
    tip.textContent = text;
    tip.hidden = false;
    tipTimer = setTimeout(() => (tip.hidden = true), 4500);
  }
  let drag,
    blockClick = false;
  const locationKey = 'tang.position';
  function place(x, y, save = false) {
    const w = orb.offsetWidth,
      h = orb.offsetHeight;
    const left = Math.min(Math.max(x, 4), innerWidth - w - 4);
    const top = Math.min(Math.max(y, 4), innerHeight - h - 4);
    orb.classList.toggle('left', left < innerWidth / 2);
    orb.style.left = left + 'px';
    orb.style.top = top + 'px';
    orb.style.bottom = 'auto';
    orb.style.right = 'auto';
    if (save) sessionStorage.setItem(locationKey, JSON.stringify([left < innerWidth / 2, top / innerHeight]));
  }
  function position() {
    if (orb.hidden || dock) return;
    const saved = sessionStorage.getItem(locationKey);
    if (saved) {
      const [left, y] = JSON.parse(saved);
      place(left ? 6 : innerWidth - orb.offsetWidth - 6, y * innerHeight);
    } else {
      orb.style.cssText = '';
      const box = orb.getBoundingClientRect();
      const overlap = [
        ...document.querySelectorAll(
          '#driver-primary,#book-trip,.amap-toolbar,.amap-controls button,#paymentForm button[type=submit],.pay-order',
        ),
      ].some((n) => {
        const r = n.getBoundingClientRect();
        return r.width && r.bottom > box.top && r.top < box.bottom && r.right > box.left;
      });
      if (overlap) place(box.left, Math.max(64, box.top - box.height - 34));
    }
  }
  position();
  setTimeout(position, 1500);
  window.addEventListener('resize', position);
  orb.onpointerdown = (e) => {
    if (e.button !== 0 || dock) return;
    const r = orb.getBoundingClientRect();
    orb.setPointerCapture(e.pointerId);
    drag = { x: e.clientX, y: e.clientY, l: r.left, t: r.top };
    blockClick = false;
  };
  orb.onpointermove = (e) => {
    if (!drag) return;
    const dx = e.clientX - drag.x,
      dy = e.clientY - drag.y;
    if (!blockClick && Math.hypot(dx, dy) < 6) return;
    if (!blockClick) pose('drag');
    blockClick = true;
    tip.hidden = true;
    place(drag.l + dx, drag.t + dy);
  };
  orb.onpointerup = orb.onpointercancel = (e) => {
    if (blockClick && drag) {
      place(e.clientX < innerWidth / 2 ? 6 : innerWidth, orb.offsetTop, true);
      pose('wave');
    }
    drag = null;
  };
  orb.onpointerenter = () => {
    if (!drag) pose('wave');
  };
  window.addEventListener(
    'pointermove',
    (e) => {
      if (!model || drag) return;
      const r = (panel.hidden ? orb : $('portrait')).getBoundingClientRect();
      const clamp = (n) => Math.max(-1, Math.min(1, n / 220));
      model.look(clamp(e.clientX - r.left - r.width / 2), clamp(e.clientY - r.top - r.height / 2));
    },
    { passive: true },
  );
  let ownerId = '';
  const auth = !!(document.querySelector('#appHeader') && ui.token);
  const api = ui.api;
  if (auth) {
    const dress = btn('换装', () => location.assign('/account.html#wardrobe'), 'pill');
    $('shortcuts').append(dress);
    Promise.all([api('/personal/style'), api('/auth/me')])
      .then(([value, u]) => {
        ownerId = u.id;
        applyStyle(value);
        if (u.role === 'DRIVER' && value.hints !== 'off') {
          const checkRest = async () => {
            if (document.hidden || !(await api('/auth/me')).online) return;
            const info = await api('/personal/stats?period=day');
            if (info.currentSeconds >= 7200) bubble('连续在线已满两小时，记得找安全地点休息。');
          };
          checkRest().catch(() => {});
          setInterval(() => checkRest().catch(() => {}), 1800000);
        }
      })
      .catch(() => {});
  }
  const cloudEnabled = auth && location.hostname === '127.0.0.1' && location.port === '8084';
  let retryAt = 0;
  let cloudReady = false,
    useCloud = false,
    cloudOwner = '';
  function cloudLabel() {
    $('cloud').hidden = !cloudEnabled;
    $('cloud').textContent = !cloudReady ? '云端未配置　' : useCloud ? '切回本地　' : '开启智谱 GLM　';
    $('engine').textContent = useCloud ? '智谱 GLM 云端问答' : '本地智能问答';
  }
  async function loadCloud(user) {
    if (!cloudEnabled) return;
    const owner = String(user.id);
    cloudOwner = owner;
    try {
      const { configured } = await api('/tang/cloud');
      if (cloudOwner !== owner) return;
      cloudReady = configured === true;
      useCloud = cloudReady && sessionStorage.getItem('tang.cloud') === owner;
    } catch {
      cloudReady = useCloud = false;
    }
    cloudLabel();
  }
  $('cloud').onclick = () => {
    if (busy) return;
    if (!cloudReady) {
      hint('请在项目根目录双击「配置唐小天云端.cmd」，按提示保存密钥并刷新页面。请勿在此处输入密钥。');
      return;
    }
    if (
      !useCloud &&
      !window.confirm(
        '开启后，问题文字、上次咨询主题、角色和订单状态摘要将发给 智谱 GLM，仅使用 GLM-4.7-Flash 免费模型，限流后回到本地。请勿在问题中填写姓名、地址、电话或其他隐私。金额以本地账单为准。要在本标签页开启吗？',
      )
    )
      return;
    useCloud = !useCloud;
    if (useCloud) sessionStorage.setItem('tang.cloud', cloudOwner);
    else sessionStorage.removeItem('tang.cloud');
    cloudLabel();
  };
  const reasons = {
    private: '此问题可能涉及隐私，仅在本地处理',
    missing: '尚未配置密钥',
    key: '密钥未通过验证',
    balance: '平台暂时拒绝调用',
    limit: '云端请求较多',
    offline: '云端暂不可用',
    invalid: '云端回答未通过核对',
    rate: '智谱账号请求过于频繁，请稍后再试',
    modelBusy: '智谱返回 1305，30 秒内优先本地回答',
    quota: '智谱账号已达到用量上限',
    timeout: '等待云端回复超时',
  };
  let role = 'GUEST',
    orders = [],
    selected = '',
    previous = '',
    lastQuestion = '',
    offset = 0,
    run = 0,
    busy = false,
    context = '';
  const recentKey = 'tang.recent';
  const recent = JSON.parse(sessionStorage.getItem(recentKey) || '[]');
  const record = (k) => {
    if (!k) return;
    const old = recent.indexOf(k);
    if (old >= 0) recent.splice(old, 1);
    recent.unshift(k);
    recent.length = Math.min(recent.length, 6);
    sessionStorage.setItem(recentKey, JSON.stringify(recent));
  };
  const hint = (text) => {
    $('hint').textContent = text || '';
    $('hint').hidden = !text;
  };
  const myself = () => ({ role, id: selected, lastQuestion });
  const support = mountDesk({ $, api, el, btn, hint, myself, live, panel, orb, bubble, pose });
  const explicitId = () => {
    const url = new URL(location.href);
    return (
      document.querySelector('#historyDetail[open] #detailHeading')?.textContent.match(/#(\d+)/)?.[1] ||
      url.pathname.match(/\/track\/(\d+)/)?.[1] ||
      url.searchParams.get('orderId') ||
      (url.pathname === '/journey.html' ? url.searchParams.get('id') : null)
    );
  };
  const current = () => orders.find((o) => String(o.id) === selected);
  const reportQuestion = '我的出行报告';
  function personalPage() {
    return location.pathname === '/account.html';
  }
  async function report() {
    const data = await api('/personal/stats'),
      t = data.totals;
    const now = new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
    const month =
      data.trend.find((d) => d.yy === Number(now.slice(0, 4)) && d.mm === Number(now.slice(5, 7)))?.trips || 0;
    const top = data.cities[0];
    const summary = t.trips
      ? '本月完成 ' +
        month +
        ' 单，累计完成 ' +
        t.trips +
        ' 单。' +
        (top ? '去得最多的城市是' + top.city_name + '，共 ' + top.trips + ' 次。' : '') +
        (t.measured ? '有账单的行程共 ' + Number(t.km).toFixed(2) + ' 公里。' : '')
      : '暂时没有完成的行程，完成第一单后再来看看吧。';
    const rows = [['足迹城市', data.cities.length + ' 座']];
    if (role === 'DRIVER') rows.push(['服务评分', t.ratings ? Number(t.rating).toFixed(2) + ' 分' : '暂无']);
    else rows.push(['累计实付扣除退款', ui.money(data.spent)]);
    const links = [['查看详细统计', '/account.html#footprints']];
    if (data.frequent?.length) links.push(['设置常用地址', '/account.html#placesPanel']);
    return { text: summary, rows, links, source: '本人已完成订单与账单，含本地模拟行程' };
  }
  function suggestions() {
    const choices = $('choices');
    choices.replaceChildren(
      btn('这页怎么用？', () => ask('这页怎么用？'), 'choice'),
      ...recommend(location.pathname, role, current(), recent, offset).map((q) => btn(q, () => ask(q), 'choice')),
    );
    if (personalPage() && ['DRIVER', 'PASSENGER'].includes(role))
      choices.prepend(btn(reportQuestion, () => ask(reportQuestion), 'choice'));
  }
  function reset() {
    ++run;
    busy = false;
    $('send').disabled = false;
    previous = '';
    lastQuestion = '';
    log.replaceChildren();
    $('intro').hidden = false;
    $('ideas').hidden = false;
    input.value = '';
    offset = 0;
    hint();
    suggestions();
    pose('wave');
  }
  function select(id, clean = true) {
    if (clean && selected !== id) reset();
    if (selected !== id) previous = '';
    selected = id;
    offset = 0;
    const scope = $('scope'),
      label = scope.querySelector('strong'),
      o = current();
    scope.hidden = !auth || role === 'GUEST';
    label.replaceChildren();
    label.append(el('small', o ? '#' + o.id + '　' + (states[o.status] || o.status) : '订单咨询'));
    label.append(
      document.createTextNode(
        o ? ui.displayStop(o.origin) + ' → ' + ui.displayStop(o.destination) : '选择订单，核对行程和账单',
      ),
    );
    label.title = label.textContent;
    $('switch').textContent = o ? '切换订单' : '选订单';
    $('picker').hidden = true;
    suggestions();
  }
  function picker() {
    const box = $('picker');
    box.hidden = !box.hidden;
    box.replaceChildren(btn('咨询通用问题（不关联订单）', () => select('')));
    for (const o of orders)
      box.append(
        btn('#' + o.id + '　' + ui.displayStop(o.origin) + ' → ' + ui.displayStop(o.destination), () =>
          select(String(o.id)),
        ),
      );
    if (!orders.length) box.append(el('p', '暂时没有可选订单'));
    else box.append(btn('查看全部订单 →', () => location.assign('/history.html')));
  }
  let deskReady = false,
    setupVersion = 0;
  async function hydrate(ticket) {
    const version = ++run;
    const setup = ++setupVersion;
    deskReady = false;
    busy = false;
    $('send').disabled = false;
    hint();
    const page = location.pathname + '?' + (explicitId() || '');
    if (!auth) {
      $('intro').querySelector('p').textContent = '可以问我如何注册、认证或叫车。登录后，还能帮你核对行程和账单。';
      suggestions();
      return;
    }
    $('human').disabled = true;
    let identified = false;
    try {
      const [user, list] = await Promise.all([
        api('/auth/me'),
        ticket ? null : api('/order-history?limit=20').catch(() => null),
      ]);
      if (version !== run) return;
      role = user.role;
      identified = true;
      void loadCloud(user);
      $('human').textContent = role === 'ADMIN' ? '客服工作台' : '人工客服';
      if (ticket) {
        if (panel.hidden || !$('desk').hidden) return;
        orders = [];
        select('');
        deskReady = true;
        support.watch();
        if (/^[1-9]\d{0,18}$/.test(ticket.ticket)) support.chat({ id: ticket.ticket, orderId: ticket.orderId });
        else support.home();
        return;
      }
      if (!Array.isArray(list?.items)) throw Error('订单列表不可用');
      orders = list.items;
      let id = explicitId();
      if (id && !/^[1-9]\d{0,18}$/.test(id)) id = '';
      if (id && !orders.some((o) => String(o.id) === id)) {
        const result = await api('/order-history/' + id);
        if (version !== run) return;
        if (String(result.order?.id) !== id) throw Error('订单编号不一致');
        orders.unshift(result.order);
      }
      if (!id && context === page && orders.some((o) => String(o.id) === selected)) id = selected;
      if (!id && role !== 'ADMIN' && context !== page)
        id = String(
          orders.find((o) => ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS'].includes(o.status))?.id ||
            orders[0]?.id ||
            '',
        );
      context = page;
      select(id || '');
      deskReady = true;
      support.watch();
    } catch (e) {
      if (run === version) {
        orders = [];
        select('');
        deskReady = identified;
        hint(deskReady ? '订单暂不可用，可先发起不关联订单的咨询。' : '账号信息暂不可用，点击人工客服重试。');
      }
    } finally {
      if (setup === setupVersion) $('human').disabled = false;
    }
  }
  function opened(yes, ticket) {
    orb.hidden = yes;
    panel.hidden = !yes;
    tip.hidden = true;
    orb.setAttribute('aria-expanded', String(yes));
    const target = yes ? $('portrait') : orb;
    target.append(pic, canvas);
    pose('wave');
    if (yes) {
      support.back();
      suggestions();
      void hydrate(ticket);
      $('close').focus({ preventScroll: true });
    } else {
      support.back();
      position();
      orb.focus({ preventScroll: true });
    }
  }
  if (auth && location.pathname.endsWith('/inbox.html')) {
    window.addEventListener('ride:open-ticket', (e) => {
      e.preventDefault();
      opened(true, e.detail);
    });
  }
  orb.onclick = (e) => {
    if (blockClick && e.detail) {
      blockClick = false;
      return;
    }
    opened(true);
  };
  $('close').onclick = () => opened(false);
  $('tiny').onclick = () => {
    orb.classList.add('tiny');
    opened(false);
  };
  $('expand').onclick = () => panel.classList.toggle('large');
  $('close').addEventListener('click', () => {
    orb.classList.remove('tiny');
    position();
  });
  $('switch').onclick = picker;
  $('refresh').onclick = () => {
    offset += 4;
    suggestions();
  };
  $('reset').onclick = reset;
  $('pricing').onclick = () => ask(selected ? '这单按什么规则计价？' : '最新计价规则是什么？');
  $('suggest').onclick = () => {
    $('ideas').hidden = false;
    suggestions();
    body.scrollTop = body.scrollHeight;
  };
  $('human').onclick = async () => {
    if (!auth) {
      hint('请先登录，再联系人工客服。');
      return;
    }
    if (!deskReady) {
      await hydrate();
      if (!deskReady || panel.hidden || !$('desk').hidden) return;
    }
    support.home();
  };
  input.oninput = () => {
    if (!busy) pose(input.value ? 'listen' : 'idle');
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      $('chat').requestSubmit();
    }
  };
  $('chat').onsubmit = (e) => {
    e.preventDefault();
    void ask(input.value);
  };
  root.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !panel.hidden) {
      e.preventDefault();
      e.stopPropagation();
      opened(false);
    }
    if (e.key !== 'Escape') e.stopPropagation();
  });
  function card(result) {
    const box = el('div', null, 'msg');
    box.append(el('div', result.text));
    if (result.fields) {
      box.append(el('small', '点选字段查看含义', 'meta'));
      for (const field of result.fields) box.append(btn(field, () => ask(field + '是什么意思？'), 'pill'));
    }
    if (result.parts && result.parts.every((n) => Number.isFinite(n) && n >= 0) && result.parts.some((n) => n > 0)) {
      const bar = el('div', null, 'chart');
      result.parts.forEach((v, i) => {
        const part = el('i');
        part.style.flexGrow = String(v);
        part.title = ['起步', '里程', '时长'][i] + ' ¥' + v;
        bar.append(part);
      });
      box.append(bar);
    }
    for (const [name, value] of result.rows || []) {
      const row = el('div', null, 'row' + (name === '最终账单' ? ' total' : ''));
      row.append(el('span', name), el('b', value));
      box.append(row);
    }
    for (const [label, url] of result.links || []) {
      const a = el('a', label + ' ›');
      a.href = url;
      box.append(a);
    }
    if (result.routeId) void trace(box, result.routeId);
    if (result.source) box.append(el('small', '依据　' + result.source, 'meta'));
    return box;
  }
  async function trace(box, id) {
    try {
      const [track, detail] = await Promise.all([
        api('/point/track/' + id),
        api('/order/' + id + '/detail').catch(() => null),
      ]);
      const raw = (track.data || track).points;
      if (!raw || raw.length < 2) return;
      const routeId = (detail?.data || detail)?.routeId;
      const route = routeId ? await api('/route/' + encodeURIComponent(routeId)).catch(() => null) : null;
      const plan = (route?.data || route)?.polyline || [];
      const path = raw.map((p) => [+p.lng, +p.lat]),
        both = path.concat(plan);
      const xs = both.map((p) => p[0]),
        ys = both.map((p) => p[1]);
      const x = Math.min(...xs),
        y = Math.max(...ys),
        dx = Math.max(...xs) - x,
        dy = y - Math.min(...ys);
      if (!Number.isFinite(dx + dy) || dx + dy < 0.00001) return;
      const k = Math.min(266 / dx, 110 / dy);
      const plot = el('canvas', null, 'trace');
      plot.width = 580;
      plot.height = 270;
      const c = plot.getContext('2d');
      c.scale(2, 2);
      c.lineJoin = 'round';
      c.lineCap = 'round';
      for (const [pts, color] of [
        [plan, '#d68d2d'],
        [path, '#007969'],
      ]) {
        if (!pts.length) continue;
        c.beginPath();
        c.strokeStyle = color;
        c.lineWidth = pts === plan ? 7 : 3;
        for (const [lng, lat] of pts) c.lineTo(145 + (lng - x - dx / 2) * k, 67 + (y - lat - dy / 2) * k);
        c.stroke();
      }
      box.append(plot, el('small', (plan.length ? '金色为规划路线　' : '') + '绿色为上报轨迹（可能含接驾）', 'meta'));
    } catch {
      /* 部分订单无可用轨迹。 */
    }
  }
  const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (Recognition) {
    const voice = btn(
      '语音输入',
      () => {
        if (!confirm('将调用浏览器的语音识别服务，可能向其发送音频。识别后请核对再发送。')) return;
        const speech = new Recognition();
        speech.lang = 'zh-CN';
        speech.onresult = (e) => {
          input.value = e.results[0][0].transcript.slice(0, 400);
          input.focus();
        };
        speech.onerror = () => hint('语音识别不可用，请检查麦克风权限或手动输入');
        speech.onend = () => {
          voice.disabled = false;
          voice.textContent = '语音输入';
        };
        speech.start();
        voice.disabled = true;
        voice.textContent = '正在听';
      },
      'pill',
    );
    $('shortcuts').prepend(voice);
  }

  async function command(q) {
    if (!auth) return;
    if (role === 'ADMIN' && /运营|运力|异常订单|成交额|今天.*(单|收入)|健康|慢请求|待支付订单/.test(q)) {
      const [{ stats: s }, h] = await Promise.all([api('/operations'), api('/operations/health')]);
      const idle = Math.max(0, s.online - s.busy);
      const advice =
        s.waiting > idle
          ? '待接订单多于空闲司机，请按城市核对缺车区域。'
          : s.warnings
            ? '有超时订单，建议先核对派单和支付记录。'
            : '当前未发现全局运力缺口，局部情况请查看供需图。';
      let note = '';
      if (
        useCloud &&
        Date.now() >= retryAt &&
        confirm(
          '允许唐小天将本次问题和当前运营数量（在线、忙碌、待接、超时、待付、取消、下单）发送给智谱生成运营建议吗？',
        )
      ) {
        const ai = await api(
          '/tang/cloud',
          'POST',
          { question: q, consent: true, operationsConsent: true },
          { timeout: 68000 },
        ).catch(() => null);
        if (ai?.reason === 'modelBusy') retryAt = Date.now() + 30000;
        if (ai?.mode === 'cloud') note = '智谱建议　' + ai.reply + '\n';
      }
      return {
        text: note + advice + (h.alerts.length ? ' ' + h.alerts.join('。') : ''),
        source: '管理员实时汇总和近五分钟服务指标',
        rows: [
          ['今日下单', s.total],
          ['今日成交额', '¥' + s.gross],
          ['平台净收入', '¥' + s.platform_net],
          ['空闲司机', idle],
          ['待接单', s.waiting],
          ['待支付', s.unpaid],
          ['超时预警', s.warnings],
          ['慢请求', h.api.slow],
        ],
        links: [
          ['查看城市供需', '/operations.html#map'],
          ['核对运行指标', '/operations.html#health'],
        ],
      };
    }
    if (/换装|换衣服|换.*(红色|蓝色|紫色|绿色|金色)|换头像/.test(q)) {
      const color = q.match(/红色|蓝色|紫色|绿色|金色/)?.[0];
      if (color && confirm('确认给唐小天换上' + color + '唐装？')) {
        const current = await api('/personal/style');
        const updated = await api('/personal/style', 'PUT', {
          ...current,
          outfit: { 红色: 'red', 蓝色: 'blue', 紫色: 'purple', 绿色: 'jade', 金色: 'honey' }[color],
        });
        window.dispatchEvent(new CustomEvent('ride-style', { detail: updated }));
        return { text: '换好啦！', links: [['搭配头饰', '/account.html#wardrobe']] };
      }
      return {
        text: '在个人中心挑选喜欢的造型，也可以直接对我说“换蓝色唐装”。',
        links: [
          ['唐小天换装', '/account.html#wardrobe'],
          ['更换头像', '/account.html#profileForm'],
        ],
      };
    }
    if (role === 'PASSENGER') {
      const dest = q.match(/^(?:帮我|我要|我想)?(?:叫车去|打车去|预约去|去|导航到|前往)(.{1,50})$/)?.[1];
      if (/^(我要|帮我)?回家$/.test(q)) {
        const home = (await api('/places')).find((p) => p.label === '家');
        return home
          ? {
              text: '已找到家的地址。打开路线后再确认叫车。',
              links: [['填入家的地址', '/passenger/?place=' + home.id]],
            }
          : { text: '还没有保存家的地址。', links: [['设置常用地址', '/account.html#places']] };
      }
      if (dest)
        return {
          text: '先选择匹配的地点，再查看路线、预估费用或预约发单。',
          links: [['搜索 ' + dest, '/passenger/?destination=' + encodeURIComponent(dest)]],
        };
      if (/预约叫车|预约用车|怎么预约/.test(q))
        return {
          text: '选择起终点并预估费用，展开预约叫车，选好发单时间后确认。',
          links: [['选择路线', '/passenger/']],
        };
    }
  }

  async function ask(text) {
    const q = text.trim().slice(0, 400);
    if (!q || busy) return;
    const version = ++run;
    lastQuestion = q;
    input.value = '';
    busy = true;
    $('send').disabled = true;
    $('ideas').hidden = $('intro').hidden = $('picker').hidden = true;
    hint();
    const wait = el('div', '正在核对…', 'msg');
    log.append(el('div', q, 'msg me'), wait);
    body.scrollTop = body.scrollHeight;
    pose('thinking');
    try {
      const reportPage = location.pathname === '/funds/' && !explicitId() && ['ADMIN', 'DRIVER'].includes(role);
      const local =
        pageHelp(q, role, location.pathname + (reportPage ? '#report' : location.hash)) || (await command(q));
      if (version !== run) return;
      if (local) {
        previous = '';
        const message = card(local);
        wait.replaceWith(message);
        message.dataset.response = 'true';
        pose('happy');
        return;
      }
      if (auth && /(?:出行|行程|运营)(?:报告|统计|总结)|我的足迹/.test(q) && role !== 'ADMIN') {
        const result = await report();
        if (version !== run) return;
        const message = card(result);
        wait.replaceWith(message);
        message.dataset.response = 'true';
        pose('happy');
        return;
      }
      const id = q.match(/(?:订单(?:号|编号)?\s*[:：#]?\s*|#)([1-9]\d{0,18})(?!\d)/)?.[1];
      if (id && auth && id !== selected) {
        const detail = await api('/order-history/' + id);
        if (version !== run) return;
        if (!orders.some((o) => String(o.id) === id)) orders.unshift(detail.order);
        select(id, false);
      }
      let cloud;
      if (useCloud && Date.now() >= retryAt && role !== 'GUEST' && !asksCityStatus(q)) {
        wait.textContent = '唐小天正在用智谱 GLM 核对…';
        try {
          cloud = await api(
            '/tang/cloud',
            'POST',
            { question: q, orderId: selected, previous, consent: true },
            { timeout: 68000 },
          );
        } catch (e) {
          if ([401, 403, 404].includes(e.status) || e.name === 'AbortError') throw e;
          cloud = { mode: 'local', reason: 'offline' };
        }
        if (version !== run) return;
      }
      if (cloud?.reason === 'modelBusy') retryAt = Date.now() + 30000;
      const online = cloud?.mode === 'cloud';
      const cloudIntent = online && cloud.intent !== 'other' ? cloud.intent : undefined;
      const result = await answer({ query: q, previous, id: selected, role, api, cloudIntent });
      if (version !== run) return;
      if (online) {
        result.text = cloud.reply + (result.rows.length || result.links.length ? '\n\n' + result.text : '');
        result.source = '智谱 GLM 云端回答　' + result.source;
      } else if (!cloud && useCloud && Date.now() < retryAt) {
        result.source = '本地回答　智谱暂时繁忙　' + result.source;
      } else if (cloud) {
        result.source = '本地回答　' + (reasons[cloud.reason] || reasons.offline) + '　' + result.source;
        if (cloud.reason === 'missing') {
          useCloud = cloudReady = false;
          cloudLabel();
        }
      }
      previous = cloudIntent || intent(q, previous);
      record(previous);
      const message = card(result);
      wait.replaceWith(message);
      message.dataset.response = 'true';
      pose('happy');
    } catch (e) {
      if (version !== run) return;
      wait.textContent =
        e.status === 403 || e.status === 404
          ? '未找到你能查看的这笔记录，请核对订单号。'
          : '暂时无法核实，请稍后重试或联系人工客服。';
      pose('idle');
    } finally {
      if (version === run) {
        busy = false;
        $('send').disabled = false;
        const last = log.lastElementChild;
        body.scrollTop = body.scrollHeight;
        if (last && last.offsetHeight > body.clientHeight - 20)
          body.scrollTop += last.getBoundingClientRect().top - body.getBoundingClientRect().top - 10;
      }
    }
  }
  const events = {
    'book-trip': 'wait',
    'driver-primary': 'route',
    'use-gps': 'driver',
    historyCancel: 'cancel',
    historyFinance: 'pay',
    historyTrack: 'route',
    journeyLink: 'dispute',
  };
  document.addEventListener(
    'click',
    (e) => {
      const node = e.target.closest?.('button,a');
      if (!node) return;
      if (node.id === 'logout') {
        sessionStorage.removeItem(recentKey);
        sessionStorage.removeItem('tang.cloud');
        return;
      }
      record(events[node.id] || (node.dataset.orderId ? 'fare' : node.closest('#paymentForm') ? 'pay' : ''));
    },
    true,
  );
  const payment = document.getElementById('paymentStatus');
  if (payment)
    new MutationObserver(() => {
      if (payment.dataset.state === 'SUCCESS') {
        pose('happy');
        bubble('支付成功，去行程详情评价这次服务吧！');
      }
      if (['UNKNOWN', 'FAILED'].includes(payment.dataset.state)) {
        record('pay');
        bubble('支付有疑问？我可以帮你核对');
      }
    }).observe(payment, { attributes: true, attributeFilter: ['data-state'] });
  let route = location.href;
  setInterval(() => {
    if (route !== location.href) {
      route = location.href;
      position();
      if (!panel.hidden) {
        support.back();
        void hydrate();
      }
    }
  }, 1200);
  async function personalGreeting() {
    const prefs = await api('/personal/privacy');
    if (!prefs.personalized && !prefs.greetings) return;
    const { profile, driver } = await api('/personal');
    const today = new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
    const anniversary = String(profile.registered_at || '').slice(0, 10);
    let tipText = '';
    if (prefs.greetings) {
      if (profile.birthday?.slice(5, 10) === today.slice(5)) tipText = '生日快乐！愿你一路都有好风景。';
      else if (anniversary && anniversary < today && anniversary.slice(5) === today.slice(5))
        tipText = '今天是加入行间的纪念日，感谢一路相伴！';
      else
        tipText =
          {
            '01-01': '元旦快乐，新的一年一路顺风！',
            '10-01': '国庆快乐，祝你旅途愉快！',
            '05-01': '劳动节快乐，路上注意休息！',
          }[today.slice(5)] || '';
    }
    if (!tipText && prefs.personalized) {
      if (driver) {
        const info = await api('/driver/eligibility');
        if (info.reviewState === 'REJECTED') tipText = '审核有反馈，去车辆与证件查看修改建议。';
        else if (
          ['identity_expiry', 'licence_expiry', 'registration_expiry'].some(
            (k) => driver[k] && Date.parse(driver[k].slice(0, 10)) - Date.parse(today) <= 30 * 86400000,
          )
        )
          tipText = '证件已到期或即将到期，请及时核对。';
      }
      if (!tipText && location.hash === '#footprints') tipText = '点我查看本月出行报告。';
      if (
        !tipText &&
        !driver &&
        (await api('/auth/me')).role === 'PASSENGER' &&
        (await api('/personal/stats')).frequent.length
      )
        tipText = '有个目的地你常去，要存为常用地址吗？';
      if (!tipText && !(await api('/identity')).avatarId) tipText = '要不要选一个喜欢的唐风头像？';
    }
    if (tipText) {
      if (tipText.includes('生日')) {
        model?.dress({ ...style, hat: 'party' });
        setTimeout(() => model?.dress(style), 6000);
      }
      pose('happy');
      bubble(tipText);
    }
  }
  if (auth && personalPage()) {
    const greet = () => setTimeout(() => personalGreeting().catch(() => {}), 800);
    greet();
    window.addEventListener('hashchange', greet);
    window.addEventListener('ride-privacy', greet);
  } else if (!sessionStorage.getItem('tang.greeted')) {
    sessionStorage.setItem('tang.greeted', '1');
    setTimeout(() => bubble('你好呀，我是唐小天！'), 1000);
  }
}
