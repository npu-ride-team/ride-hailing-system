export async function replay(root, t, { node, date, money, actions }) {
  const rows = [];
  function add(at, text) {
    const ms = Date.parse(at);
    if (Number.isFinite(ms)) rows.push({ ms, text });
  }
  add(t.quote?.createdAt, '路线报价 ' + money(t.quote?.amount ?? 0));
  add(t.createdAt, '乘客下单');
  for (const a of t.attempts) {
    add(a.pushedAt || a.createdAt, '派单给司机 #' + a.driverId);
    add(
      a.respondedAt,
      '派单结果 ' + ({ ACCEPTED: '接受', REJECTED: '拒绝', EXPIRED: '过期', CANCELLED: '撤销' }[a.status] || a.status),
    );
  }
  for (const e of t.events) add(e.createdAt, actions[e.action] || e.action);
  add(t.meter?.startedAt, '计价开始');
  add(t.meter?.endedAt, '计价结束 ' + (t.meter?.meters ?? '未知') + ' 米');
  add(t.bill?.createdAt, '出账 ' + money(t.bill?.amount ?? 0));
  for (const p of [...t.payments, ...t.refunds]) {
    add(p.createdAt, (p.paymentId ? '退款申请 ' : '支付申请 ') + money(p.amount));
    add(p.split?.createdAt, '分账入账');
    add(p.reversal?.createdAt, '分账冲回');
  }
  const samples = await ui.api('/travel/samples/' + t.orderId).catch(() => []);
  for (const s of samples)
    rows.push({ ms: s.at_ms, text: '计价读数 ' + s.meters + ' 米，' + money(s.amount), price: s.amount });
  let points = [],
    hint = '';
  try {
    points = await ui.api('/travel/track/' + t.orderId);
  } catch {
    hint = '轨迹读取失败';
  }
  if (points.length > 5000) {
    points.pop();
    hint = '仅显示前 5000 个轨迹点';
  }
  for (const [x, y, ms] of points) rows.push({ x, y, ms });
  rows.sort((a, b) => a.ms - b.ms);
  if (!rows.length || !root.isConnected) return;
  const box = node('section', '', 'playback'),
    label = node('p', ''),
    clock = node('strong', ''),
    surface = node('div', ''),
    canvas = node('canvas', '');
  canvas.width = 800;
  canvas.height = 320;
  canvas.style.cssText = 'width:100%;height:auto;background:#eaf2ef;border-radius:12px';
  const ctx = canvas.getContext('2d');
  const play = node('button', '播放'),
    speed = node('select'),
    slider = node('input'),
    events = node('select');
  for (const n of [1, 2, 4, 8]) speed.add(new Option(n + ' 倍', n));
  rows.forEach((r, i) => {
    if (r.text) events.add(new Option(date(new Date(r.ms).toISOString()) + '　' + r.text, i));
  });
  slider.type = 'range';
  slider.max = rows.length - 1;
  slider.value = 0;
  slider.style.width = '100%';
  slider.setAttribute('aria-label', '回放位置');
  speed.setAttribute('aria-label', '播放速度');
  events.setAttribute('aria-label', '跳到事件');
  events.style.maxWidth = '100%';
  surface.append(canvas);
  box.append(node('h3', '行程回放'), surface, clock, label, slider, play, speed, events);
  root.prepend(box);
  const xs = points.map((p) => p[0]),
    ys = points.map((p) => p[1]);
  const minX = Math.min(...xs),
    maxY = Math.max(...ys);
  const scale = Math.min(
    740 / Math.max(0.0001, Math.max(...xs) - minX),
    260 / Math.max(0.0001, maxY - Math.min(...ys)),
  );
  let timer,
    index = 0,
    gaps = 0;
  function draw() {
    const r = rows[index];
    slider.value = index;
    clock.textContent = date(new Date(r.ms).toISOString());
    let last,
      event = 0,
      count = 0,
      price;
    gaps = 0;
    ctx.clearRect(0, 0, 800, 320);
    ctx.lineWidth = 5;
    ctx.strokeStyle = '#087768';
    ctx.beginPath();
    for (let i = 0; i <= index; i++) {
      const p = rows[i];
      if (p.text) {
        event = i;
        price = p.price ?? price;
        continue;
      }
      const x = 30 + (p.x - minX) * scale,
        y = 30 + (maxY - p.y) * scale;
      if (!last || p.ms - last.ms > 60000) {
        if (last) gaps++;
        ctx.moveTo(x, y);
      } else ctx.lineTo(x, y);
      last = { x, y, ms: p.ms };
      count++;
    }
    ctx.stroke();
    canvas.hidden = !last;
    if (last) {
      ctx.fillStyle = '#cf4726';
      ctx.beginPath();
      ctx.arc(last.x, last.y, 10, 0, Math.PI * 2);
      ctx.fill();
    }
    events.value = event;
    const end = Date.parse(t.meter?.endedAt);
    const fare =
      end <= r.ms && t.meter.amount != null
        ? '　计价快照 ' + money(t.meter.amount)
        : price != null
          ? '　最近读数 ' + money(price)
          : '';
    label.textContent =
      (rows[event]?.text || '等待事件') +
      fare +
      '　' +
      (points.length ? '轨迹 ' + count + '/' + points.length + '，北向上，按记录逐点播放' : '无轨迹记录') +
      (gaps ? '，超过一分钟的断点 ' + gaps + ' 处' : '') +
      ' ' +
      hint;
  }
  function stop() {
    clearTimeout(timer);
    timer = null;
    play.textContent = '播放';
  }
  function tick() {
    if (!box.isConnected || index >= rows.length - 1) return stop();
    index++;
    draw();
    timer = setTimeout(tick, 600 / Number(speed.value));
  }
  play.onclick = () => {
    if (timer) return stop();
    if (index === rows.length - 1) index = 0;
    play.textContent = '暂停';
    tick();
  };
  slider.oninput = events.onchange = (e) => {
    stop();
    index = Number(e.target.value);
    draw();
  };
  draw();
}
