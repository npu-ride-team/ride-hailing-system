desk.start(async (user) => {
  const { byId, el, link } = desk;
  const { api, money, date } = ui;
  const id = new URLSearchParams(location.search).get('id');
  if (!/^[1-9]\d{0,18}$/.test(id)) throw Error('请从订单记录选择行程');
  const base = '/journeys/' + id;
  const admin = user.role === 'ADMIN';
  const vehicleTypes = api('/pricing/vehicles').catch(() => ({}));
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
  const labels = { ...ui.roles, SYSTEM: '系统' };
  let order;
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
  byId('refresh').onclick = () => {
    const pending = [...document.querySelectorAll('#chat input, #workspace textarea')].some((field) =>
      field.value.trim(),
    );
    if (!pending || confirm('刷新会清空尚未提交的内容，确认刷新？')) location.reload();
  };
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
  let updateShare;
  let clearShareCard = () => {};
  if (!admin && ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS'].includes(order.status)) {
    const share = el('details'),
      intro = el('summary', '分享行程与紧急联系');
    const car = data.parties.find((p) => p.role === 'DRIVER')?.plate_no;
    const summaryText = () =>
      [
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
    const preview = el('pre', summaryText());
    updateShare = () => {
      preview.textContent = summaryText();
      clearShareCard();
      for (const sms of share.querySelectorAll('a[href^="sms:"]'))
        sms.href = sms.href.split('?')[0] + '?body=' + encodeURIComponent(preview.textContent);
    };
    preview.style.whiteSpace = 'pre-wrap';
    preview.style.overflowWrap = 'anywhere';
    const button = el('button', navigator.share ? '选择分享对象' : '复制行程摘要');
    button.type = 'button';
    button.onclick = async () => {
      const message = preview.textContent;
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
    // The safety image is generated locally and contains only whitelisted summary fields.
    let cardImage = null;
    let imageEpoch = 0;
    let imageBusy = false;
    const cardBox = el('div', null, 'j-card-share');
    const cardTitle = el('h3', '安全分享图');
    const cardTip = el(
      'p',
      '在本机生成的静态安全图只含城市、当前状态和生成时间，不含姓名、地点、车牌、订单号或链接，也不是实时位置。',
      'muted',
    );
    const cardGenerate = el('button', '生成安全分享图', 'secondary');
    cardGenerate.type = 'button';
    cardGenerate.id = 'shareCardGenerate';
    const cardPreview = el('figure');
    cardPreview.id = 'shareCardPreview';
    cardPreview.hidden = true;
    const cardImg = el('img');
    cardImg.id = 'shareCardImage';
    cardImg.alt = '安全分享卡片预览';
    cardPreview.append(cardImg);
    const cardSave = el('button', '保存图片', 'secondary');
    cardSave.type = 'button';
    cardSave.id = 'shareCardSave';
    cardSave.hidden = true;
    const cardShareFile = el('button', '分享图片');
    cardShareFile.type = 'button';
    cardShareFile.id = 'shareCardShareFile';
    cardShareFile.hidden = true;
    const cardStatus = el('p', '', 'j-card-status');
    cardStatus.setAttribute('role', 'status');
    const cardActions = el('div', null, 'j-card-actions');
    cardActions.append(cardSave, cardShareFile);
    cardBox.append(cardTitle, cardTip, cardGenerate, cardPreview, cardActions, cardStatus);
    function clearCard() {
      ++imageEpoch;
      imageBusy = false;
      if (cardImage?.url) URL.revokeObjectURL?.(cardImage.url);
      cardImage = null;
      cardImg.removeAttribute('src');
      cardPreview.hidden = true;
      cardSave.hidden = true;
      cardShareFile.hidden = true;
      cardStatus.textContent = '';
      cardGenerate.disabled = false;
      cardGenerate.textContent = '生成安全分享图';
    }
    clearShareCard = clearCard;
    cardGenerate.onclick = async () => {
      if (imageBusy) return;
      const ticket = ++imageEpoch;
      imageBusy = true;
      if (cardImage?.url) URL.revokeObjectURL?.(cardImage.url);
      cardImage = null;
      cardImg.removeAttribute('src');
      cardPreview.hidden = true;
      cardSave.hidden = true;
      cardShareFile.hidden = true;
      cardGenerate.disabled = true;
      cardGenerate.textContent = '正在生成…';
      cardStatus.textContent = '正在本地生成安全分享图…';
      try {
        const cards = window.TripCard;
        if (!cards) throw Error('图片模块未加载');
        const card = await cards.safety(order, {
          generatedAt: new Date().toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' }),
          stateText: states[order.status] || order.status,
        });
        if (ticket !== imageEpoch) return;
        const url = URL.createObjectURL(card.blob);
        cardImage = { url, card };
        cardImg.src = url;
        cardPreview.hidden = false;
        cardSave.hidden = false;
        cardShareFile.hidden = !card.canShareFile;
        cardStatus.textContent = '已生成静态安全分享图，仅含城市、当前状态和生成时间。';
      } catch {
        if (ticket !== imageEpoch) return;
        cardImage = null;
        cardImg.removeAttribute('src');
        cardPreview.hidden = true;
        cardSave.hidden = true;
        cardShareFile.hidden = true;
        cardStatus.textContent = '安全分享图暂时无法生成，仍可使用上方文字摘要、电话和短信。';
      } finally {
        if (ticket === imageEpoch) {
          imageBusy = false;
          cardGenerate.disabled = false;
          cardGenerate.textContent = cardImage ? '重新生成安全分享图' : '生成安全分享图';
        }
      }
    };
    cardSave.onclick = () => {
      if (!cardImage) return;
      try {
        window.TripCard.save(cardImage.card);
        cardStatus.textContent = '已开始保存安全分享图';
      } catch {
        cardStatus.textContent = '保存失败，可长按或右键预览图保存。';
      }
    };
    cardShareFile.onclick = async () => {
      if (!cardImage || typeof navigator.share !== 'function') return;
      const ticket = imageEpoch;
      const card = cardImage.card;
      try {
        await navigator.share({ files: [card.file], title: '行间出行安全分享卡' });
      } catch (e) {
        if (ticket !== imageEpoch || e.name === 'AbortError') return;
        cardStatus.textContent = '分享图片不可用，可保存图片或使用上方文字摘要。';
      }
    };
    share.append(cardBox);
    window.addEventListener('pagehide', clearCard);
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
            link('编辑短信', 'sms:' + c.phone + '?body=' + encodeURIComponent(preview.textContent)),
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
    const details = [p.username, p.real_name, p.phone, p.plate_no, p.vehicle_info].filter(Boolean);
    const row = desk.entry(labels[p.role] + '　' + p.display_name, details.join('　'));
    if (p.vehicle_type)
      vehicleTypes.then((types) => {
        row.querySelector('.muted').textContent = [...details, types?.[p.vehicle_type] || '车型暂不可用'].join('　');
      });
    row.dataset.role = p.role || '';
    if (!p.avatar_id) row.prepend(el('span', p.role === 'DRIVER' ? '司' : '乘', 'j-monogram'));
    byId('parties').append(row);
    void avatar(p, row).catch(() => {});
  }
  const links = byId('links');
  if (admin) links.append(link('返回运营概览 →', '/operations.html'));
  const historyLink = link(
    data.canCancel ? '上车前免费取消 →' : '查看订单 →',
    '/history.html?orderId=' + id + '#detail',
  );
  links.append(historyLink);
  if (order.bill_id) links.append(link(admin ? '核对支付与退款 →' : '查看账单 →', '/finance.html?orderId=' + id));
  if (admin && order.status === 'WAITING') links.append(link('派单监控 →', '/admin/dispatch/monitor'));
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
  let live;
  const intervention = admin && startJourneyIntervention({ id, order, states, onUpdate: updateOrder });
  function updateOrder(next) {
    const { status, amount, bill_id } = next.order;
    if (next.order.version < order.version || (order.bill_id && !bill_id)) return;
    if (admin && ['FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(status)) {
      live?.dispose();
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
  startJourneyAftercare({ user, data, base, onUpdate: updateOrder });
  function endContact() {
    const category = byId('report').elements.category;
    const incident = category.querySelector('option[value="INCIDENT"]');
    if (!incident) return;
    if (incident.selected) {
      const placeholder = new Option('请选择问题类型', '', false, true);
      placeholder.disabled = true;
      category.add(placeholder, 0);
      category.required = true;
    }
    incident.remove();
  }
  if (data.canChat || (order.status === 'IN_PROGRESS' && order.quote_id)) {
    live = startJourneyLive({
      id,
      user,
      order,
      canChat: data.canChat,
      onClosed: endContact,
      onState(next) {
        if (order.status === next) return;
        order.status = next;
        if (!['ACCEPTED', 'PICKING_UP', 'ARRIVED'].includes(next)) historyLink.textContent = '查看订单 →';
        if (['FINISHED', 'CANCELLED', 'PAYMENT_REQUESTED', 'PAID'].includes(next)) {
          if (admin) intervention?.ended();
          clearShareCard();
          summary.querySelector('details')?.remove();
        } else updateShare?.();
      },
    });
  }
  const panels = [...document.querySelectorAll('.j-panels > article')];
  document.querySelector('.j-split').classList.toggle('j-single', !panels.some((panel) => !panel.hidden));
  for (const panelId of ['chatPanel', 'reportPanel']) {
    if (location.hash !== '#' + panelId) continue;
    const panel = byId(panelId);
    if (!panel.hidden) panel.scrollIntoView?.({ block: 'start' });
  }
});
