import { answer, intent, recommend, states } from './answers.js';
import { mountDesk } from './support.js';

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
    <link rel="stylesheet" href="/tang/panel.css?v=dock1">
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
        <form id="chat"><textarea rows="1" maxlength="400" aria-label="咨询内容" placeholder="问问订单、车费或出行问题…"></textarea>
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
  let model, poseTimer, tipTimer;
  const pose = (name) => {
    clearTimeout(poseTimer);
    model?.pose(name);
    if (['wave', 'happy'].includes(name)) poseTimer = setTimeout(() => model?.pose('idle'), 2300);
  };
  import('./horse.js')
    .then(({ horse }) => {
      model = horse(canvas);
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
    if (!panel.hidden || orb.classList.contains('tiny')) return;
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
  const auth = !!(document.querySelector('#appHeader') && ui.token);
  const api = ui.api;
  const cloudEnabled = auth && location.hostname === '127.0.0.1' && location.port === '8084';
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
    modelBusy: '智谱免费模型繁忙，请稍后再试',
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
  function suggestions() {
    const choices = $('choices');
    choices.replaceChildren(
      ...recommend(location.pathname, role, current(), recent, offset).map((q) => btn(q, () => ask(q), 'choice')),
    );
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
  async function hydrate() {
    const version = ++run;
    busy = false;
    $('send').disabled = false;
    hint();
    const page = location.pathname + '?' + (explicitId() || '');
    if (!auth) {
      $('intro').querySelector('p').textContent = '可以问我如何注册、认证或叫车。登录后，还能帮你核对行程和账单。';
      suggestions();
      return;
    }
    try {
      const [user, list] = await Promise.all([api('/auth/me'), api('/order-history?limit=20')]);
      if (version !== run) return;
      role = user.role;
      void loadCloud(user);
      $('human').textContent = role === 'ADMIN' ? '客服工作台' : '人工客服';
      orders = list.items;
      let id = explicitId();
      if (id && !/^[1-9]\d{0,18}$/.test(id)) id = '';
      if (id && !orders.some((o) => String(o.id) === id)) {
        const result = await api('/order-history/' + id);
        if (version !== run) return;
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
      support.watch();
    } catch (e) {
      if (run === version) {
        select('');
        hint('订单信息暂不可用，请检查当前账号和网络。');
      }
    }
  }
  function opened(yes) {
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
      void hydrate();
      $('close').focus({ preventScroll: true });
    } else {
      support.back();
      position();
      orb.focus({ preventScroll: true });
    }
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
  $('human').onclick = () => {
    if (!auth) {
      hint('请先登录，再联系人工客服。');
      return;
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
      const id = q.match(/(?:订单(?:号|编号)?\s*[:：#]?\s*|#)([1-9]\d{0,18})(?!\d)/)?.[1];
      if (id && auth && id !== selected) {
        const detail = await api('/order-history/' + id);
        if (version !== run) return;
        if (!orders.some((o) => String(o.id) === id)) orders.unshift(detail.order);
        select(id, false);
      }
      let cloud;
      if (useCloud && role !== 'GUEST') {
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
      const online = cloud?.mode === 'cloud';
      const cloudIntent = online && cloud.intent !== 'other' ? cloud.intent : undefined;
      const result = await answer({ query: q, previous, id: selected, role, api, cloudIntent });
      if (version !== run) return;
      if (online) {
        result.text = cloud.reply + (result.rows.length || result.links.length ? '\n\n' + result.text : '');
        result.source = '智谱 GLM 云端回答　' + result.source;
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
        bubble('支付成功，可以查看账单啦');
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
  if (!sessionStorage.getItem('tang.greeted')) {
    sessionStorage.setItem('tang.greeted', '1');
    setTimeout(() => bubble('你好呀，我是唐小天！'), 1000);
  }
}
