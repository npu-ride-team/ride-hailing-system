desk.start(async (user) => {
  const { byId, el, link, form, run } = desk;
  const { api, money, date } = ui;
  const id = new URLSearchParams(location.search).get('id');
  if (!/^[1-9]\d{0,18}$/.test(id)) throw Error('请从订单记录选择行程');
  const base = '/journeys/' + id;
  const admin = user.role === 'ADMIN';
  const types = await api('/pricing/vehicles');
  const states = {
    WAITING: '等待接单',
    ACCEPTED: '已接单',
    PICKING_UP: '接驾中',
    ARRIVED: '已到上车点',
    IN_PROGRESS: '行程中',
    FINISHED: '已到达',
    PAYMENT_REQUESTED: '待支付',
    PAID: '已支付',
    CANCELLED: '已取消',
  };
  const actions = {
    CREATE: '发起叫车',
    accept: '接单',
    depart: '前往上车点',
    arrive: '到达上车点',
    start: '乘客上车',
    finish: '到达终点',
    cancel: '取消订单',
    interrupt: '提前结束行程',
    'request-payment': '发起收款',
    'meter-recovered': '恢复历史账单',
    'remind-payment': '提醒支付',
    PAYMENT_CONFIRMED: '支付确认',
    'payment-restored': '支付状态已恢复',
    REFUND_CONFIRMED: '退款确认',
    'case-open': '提交问题',
    'case-close': '处理问题',
    review: '评价服务',
    pay: '支付',
  };
  const results = { OPEN: '待处理', CORRECTED: '已更正', CLOSED: '已回复', REJECTED: '已驳回' };
  const labels = { ...ui.roles, SYSTEM: '系统' };
  let order,
    after = 0,
    reading = false;
  const urls = [];
  async function avatar(p, wrap) {
    if (!p.avatar_id) return;
    const res = await fetch('/api/identity/avatars/' + encodeURIComponent(p.avatar_id), {
      headers: { Authorization: 'Bearer ' + ui.token },
    });
    if (!res.ok || !res.headers.get('content-type')?.startsWith('image/')) return;
    const img = el('img', null, 'avatar');
    img.alt = p.display_name + '的头像';
    img.src = URL.createObjectURL(await res.blob());
    urls.push(img.src);
    wrap.prepend(img);
  }
  window.addEventListener('pagehide', () => urls.forEach((u) => URL.revokeObjectURL(u)));
  async function post(path, data) {
    await api(base + path, 'POST', data);
    location.reload();
  }
  function resolve(item) {
    const f = byId('resolution').content.firstElementChild.cloneNode(true);
    const { amount, result, password } = f.elements;
    if (item.category === 'BILL' && ['FINISHED', 'PAYMENT_REQUESTED'].includes(order.status)) {
      result.add(new Option('更正未支付账单', 'CORRECTED'));
      result.onchange = () => {
        password.value = '';
        for (const input of [amount, password]) input.parentNode.hidden = input.disabled = result.value !== 'CORRECTED';
      };
    }
    form(f, (data) => {
      const action = data.amount
        ? '将账单从 ' + money(order.amount) + ' 改为 ' + money(Number(data.amount))
        : '处理工单 #' + item.id;
      password.value = '';
      if (!confirm('确认' + action + '？')) return;
      if (data.amount) data.amount = Number(data.amount);
      return post('/cases/' + item.id, data);
    });
    return f;
  }
  async function refreshLive() {
    if (document.hidden || reading) return;
    reading = true;
    try {
      if (!byId('chatPanel').hidden) {
        const rows = await api(base + '/chat?after=' + after);
        const log = byId('conversation');
        for (const row of rows) {
          const mine = row.sender === user.id;
          const message = el('div', null, mine ? 'message mine' : 'message');
          const meta = el('div', null, 'message-meta');
          meta.append(el('span', mine ? '我' : '对方'), el('time', date(row.created_at)));
          message.append(meta, el('p', row.content, 'prose'));
          log.append(message);
          after = row.id;
        }
        if (rows.length) log.scrollTop = log.scrollHeight;
      }
      if (order.status === 'IN_PROGRESS' && order.quote_id) {
        const m = await api('/orders/' + id + '/meter');
        if (order.status !== 'IN_PROGRESS') return;
        if (m.endedAt && admin) {
          clearInterval(timer);
          byId('meter').hidden = true;
          intervention?.ended();
          return;
        }
        byId('meter').replaceChildren(
          el('span', '计费中'),
          el('strong', money(m.amount)),
          el('span', m.distanceKm + ' 公里'),
          el('span', m.durationMinutes + ' 分钟'),
        );
      }
    } catch (e) {
      if (e.status === 403) {
        byId('chatPanel').hidden = true;
        byId('conversation').replaceChildren();
        ui.notice('行程状态已改变，联系已关闭，请刷新查看');
      } else ui.notice(e.message, true);
    } finally {
      reading = false;
    }
  }
  byId('refresh').onclick = () => location.reload();
  const data = await api(base);
  order = data.order;
  byId('workspace').dataset.status = order.status;
  byId('title').replaceChildren(
    el('span', '行程 #' + id),
    el('span', states[order.status] || order.status, 'j-status'),
  );
  const summary = byId('summary');
  const route = el('h2', null, 'j-route');
  route.append(
    el('span', ui.displayStop(order.origin_name)),
    el('span', '→', 'j-arrow'),
    el('span', ui.displayStop(order.destination_name)),
  );
  const meta = el('div', null, 'j-meta');
  meta.append(
    el('span', order.city, 'j-pill'),
    el('span', date(order.created_at)),
    el('span', (order.bill_id ? '账单 ' : '预估 ') + money(order.amount), 'j-amount'),
  );
  summary.append(route, meta);
  if (!admin && ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS'].includes(order.status)) {
    const share = el('details'),
      intro = el('summary', '分享行程与紧急联系');
    const car = data.parties.find((p) => p.role === 'DRIVER')?.plate_no;
    const message = [
      '行间出行',
      date(order.created_at),
      ui.displayStop(order.origin_name) + ' → ' + ui.displayStop(order.destination_name),
      states[order.status],
      car && '车牌 ' + car,
    ]
      .filter(Boolean)
      .join('\n');
    share.append(
      intro,
      el('p', '仅分享以下行程摘要，不包含实时位置或登录链接。请在系统分享窗口或短信应用内确认发送。'),
    );
    const preview = el('pre', message);
    preview.style.whiteSpace = 'pre-wrap';
    preview.style.overflowWrap = 'anywhere';
    const button = el('button', navigator.share ? '选择分享对象' : '复制行程摘要');
    button.type = 'button';
    button.onclick = async () => {
      try {
        if (navigator.share) await navigator.share({ text: message });
        else {
          await navigator.clipboard.writeText(message);
          ui.notice('行程摘要已复制');
        }
      } catch (e) {
        if (e.name !== 'AbortError') ui.notice('请手动复制上方行程摘要', true);
      }
    };
    share.append(preview, button);
    summary.append(share);
    share.ontoggle = async () => {
      if (!share.open || share.dataset.loaded) return;
      share.dataset.loaded = 'true';
      try {
        const contacts = await api('/personal/contacts');
        for (const c of contacts) {
          const line = el('p', c.contact_name + '　');
          line.append(
            link('拨打电话', 'tel:' + c.phone),
            document.createTextNode('　'),
            link('编辑短信', 'sms:' + c.phone + '?body=' + encodeURIComponent(message)),
          );
          share.append(line);
        }
        share.append(link('管理紧急联系人 →', '/account.html#emergency'));
      } catch {
        delete share.dataset.loaded;
        ui.notice('联系人暂时无法加载', true);
      }
    };
  }
  function renderCalculation(calc, order) {
    summary.querySelector('.j-calc')?.remove();
    if (calc)
      summary.append(
        el(
          'p',
          '规则 V' +
            calc.ruleVersion +
            '　' +
            calc.distance +
            ' 公里 / ' +
            calc.minutes +
            ' 分钟　起步 ' +
            money(calc.base) +
            ' + 里程 ' +
            money(calc.mileage) +
            ' + 时长 ' +
            money(calc.time) +
            ' = ' +
            money(calc.total) +
            (Number(calc.total) !== Number(order.amount) ? '　核对后应付 ' + money(order.amount) : ''),
          'j-calc',
        ),
      );
  }
  renderCalculation(data.calculation, order);
  if (data.cancellation.length)
    summary.append(el('p', '取消费用 ¥0.00　' + (data.cancellation[0].reason || '未填写原因'), 'j-cancel-note'));
  for (const p of data.parties) {
    const row = desk.entry(
      labels[p.role] + '　' + p.display_name,
      [p.username, p.real_name, p.phone, p.plate_no, p.vehicle_info, types[p.vehicle_type]].filter(Boolean).join('　'),
    );
    row.dataset.role = p.role || '';
    if (!p.avatar_id) row.prepend(el('span', p.role === 'DRIVER' ? '司' : '乘', 'j-monogram'));
    byId('parties').append(row);
    void avatar(p, row).catch(() => {});
  }
  const links = byId('links');
  if (admin) links.append(link('返回运营概览 →', '/operations.html'));
  links.append(link(data.canCancel ? '上车前免费取消 →' : '查看订单 →', '/history.html?orderId=' + id + '#detail'));
  if (order.bill_id) links.append(link(admin ? '核对支付与退款 →' : '查看账单 →', '/finance.html?orderId=' + id));
  if (admin && order.status === 'WAITING') links.append(link('派单监控 →', '/admin/dispatch/monitor'));
  byId('chatPanel').hidden = !data.canChat;
  form(byId('chat'), async (f) => {
    await api(base + '/chat', 'POST', f);
    byId('chat').reset();
    await refreshLive();
  });
  for (const [label, rows] of [
    ['乘客评价', data.reviews],
    ['司机评价', data.driverReviews || []],
  ]) {
    for (const r of rows) {
      byId('reviewPanel').hidden = false;
      byId('rating').append(el('strong', label + '　' + '★'.repeat(r.rating)), el('p', r.comment_text));
    }
  }
  byId('review').hidden = true;
  if (!admin && order.status === 'PAID' && !(user.role === 'PASSENGER' ? data.reviews : data.driverReviews)?.length) {
    byId('reviewPanel').hidden = byId('review').hidden = false;
    form(byId('review'), (f) => post('/review', { ...f, rating: Number(f.rating) }));
  }
  for (const item of data.cases) {
    const row = el('section');
    row.append(
      el('strong', desk.cases[item.category] + ' #' + item.id + '　' + results[item.state]),
      el('p', date(item.created_at) + '　' + item.note, 'prose'),
    );
    if (item.resolution) row.append(el('p', '回复　' + item.resolution, 'prose'));
    if (item.revised_amount != null)
      row.append(el('p', money(item.previous_amount) + ' → ' + money(item.revised_amount)));
    if (admin && item.state === 'OPEN') row.append(resolve(item));
    byId('cases').append(row, el('hr'));
  }
  const report = byId('report'),
    reportPanel = byId('reportPanel');
  let categories = 0;
  for (const [key, title] of Object.entries(desk.cases)) {
    if ((key === 'BILL' && !order.bill_id) || (key === 'INCIDENT' && !data.canChat)) continue;
    report.elements.category.add(new Option(title, key));
    categories++;
  }
  const canReport = !admin && order.status !== 'WAITING' && categories > 0;
  reportPanel.hidden = !canReport;
  byId('reportShortcut').hidden = !canReport;
  if (canReport) {
    const preferred = ['INCIDENT', 'COMPLAINT', 'BILL', 'APPEAL'].find((k) =>
      report.elements.category.querySelector('option[value="' + k + '"]'),
    );
    if (preferred) report.elements.category.value = preferred;
    form(report, (f) => post('/cases', f));
    byId('reportShortcut').onclick = () => {
      reportPanel.scrollIntoView({ behavior: 'smooth', block: 'center' });
      reportPanel.classList.remove('j-flash');
      void reportPanel.offsetWidth;
      reportPanel.classList.add('j-flash');
      report.elements.note.focus({ preventScroll: true });
    };
  }
  if (!data.cases.length) {
    if (admin) byId('cases').append(el('p', '本单暂无问题或异常上报记录。', 'j-empty'));
    else byId('casePanel').hidden = true;
  }
  const panels = [...document.querySelectorAll('.j-panels > article')];
  document.querySelector('.j-split').classList.toggle('j-single', !panels.some((panel) => !panel.hidden));
  function renderEvents(events) {
    const interrupted = events.some((event) => event.action === 'interrupt');
    const labelsByState = interrupted ? { ...states, FINISHED: '已提前结束' } : states;
    if (order.status === 'FINISHED') byId('title').querySelector('.j-status').textContent = labelsByState.FINISHED;
    const eventList = byId('events');
    eventList.replaceChildren();
    for (const event of events) {
      const item = el('li');
      item.append(el('time', date(event.created_at)), el('strong', actions[event.action] || event.action));
      const actor = [labels[event.actor_role], event.actor_name].filter(Boolean).join(' ');
      const transition = [labelsByState[event.previous_state], labelsByState[event.current_state]]
        .filter((label, i, list) => label && label !== list[i - 1])
        .join(' → ');
      const detail = el('p', null, 'event-detail muted');
      if (actor) detail.append(el('span', actor));
      if (transition) detail.append(el('span', transition));
      item.append(detail);
      if (event.note) {
        const note =
          event.action === 'case-close'
            ? event.note.replace(
                /^(工单 #\d+，)(CLOSED|REJECTED|CORRECTED)$/,
                (_, prefix, value) => prefix + { CLOSED: '已回复', REJECTED: '已驳回', CORRECTED: '已更正' }[value],
              )
            : event.note;
        item.append(el('p', note, 'prose'));
      }
      eventList.append(item);
    }
    byId('eventCount').textContent = events.length + ' 条记录';
  }
  renderEvents(data.events);
  let timer;
  const intervention = admin && startJourneyIntervention({ id, order, states, onUpdate: updateOrder });
  function updateOrder(next) {
    const { status, amount, bill_id } = next.order;
    if (next.order.version < order.version || (order.bill_id && !bill_id)) return;
    if (admin && ['FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(status)) {
      clearInterval(timer);
      byId('meter').hidden = true;
      if (status !== 'FINISHED' || bill_id || order.status !== 'FINISHED') intervention?.ended();
    }
    if (bill_id && !links.querySelector('a[href^="/finance.html"]'))
      links.append(link(admin ? '核对支付与退款 →' : '查看账单 →', '/finance.html?orderId=' + id));
    order = next.order;
    byId('title').querySelector('.j-status').textContent = states[status] || status;
    byId('workspace').dataset.status = status;
    meta.querySelector('.j-amount').textContent = (bill_id ? '账单 ' : '预估 ') + money(amount);
    renderCalculation(next.calculation, order);
    renderEvents(next.events);
  }
  if (data.canChat || order.status === 'IN_PROGRESS') {
    await refreshLive();
    if (data.canChat || order.status === 'IN_PROGRESS') timer = setInterval(refreshLive, 5000);
  }
});
