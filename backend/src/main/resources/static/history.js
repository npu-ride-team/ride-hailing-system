const $ = (id) => document.getElementById(id);
const { api, money, date } = ui;
const form = $('historyFilters');
const list = $('historyList');
const more = $('historyMore');
const detail = $('historyDetail');
let role;
let integrated;
const roles = { PASSENGER: '乘客', DRIVER: '司机', ADMIN: '管理员' };
const vehicles = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
const orderStates = {
  WAITING: '等待接单',
  ACCEPTED: '已接单',
  PICKING_UP: '前往接驾',
  ARRIVED: '已到上车点',
  IN_PROGRESS: '行程中',
  FINISHED: '已到终点',
  PAYMENT_REQUESTED: '待支付',
  PAID: '已支付',
  CANCELLED: '已取消',
};
const actions = {
  CREATE: '乘客叫车',
  interrupt: '提前结束行程',
  'case-open': '提交问题',
  'case-close': '处理问题',
  review: '行程评价',
  accept: '司机接单',
  depart: '前往接驾',
  arrive: '到达上车点',
  start: '开始行程',
  finish: '到达终点',
  'request-payment': '发起收款',
  'remind-payment': '提醒乘客支付',
  pay: '确认支付',
  PAYMENT_CONFIRMED: '支付成功',
  'payment-restored': '已核对支付流水并恢复订单状态',
  REFUND_CONFIRMED: '退款成功',
  NO_DRIVER_AVAILABLE: '派单时附近暂无可接单司机',
  cancel: '取消行程',
};
const paymentStates = {
  PENDING: '支付处理中',
  UNKNOWN: '支付结果待核对',
  FAILED: '支付失败',
  SUCCESS: '支付成功',
};

function orderStateText(order) {
  if (order.status !== 'PAYMENT_REQUESTED') return orderStates[order.status] || order.status;
  if (order.paymentStatus === 'SUCCESS') return '支付同步中';
  if (order.paymentStatus === 'PENDING') return '支付处理中';
  if (order.paymentStatus === 'UNKNOWN') return '支付待核对';
  if (!order.billId) return '等待结算';
  return '待支付';
}

function node(tag, text, className) {
  const n = document.createElement(tag);
  n.textContent = text;
  if (className) n.className = className;
  return n;
}

function refund(order) {
  if (order.pendingRefund) return '退款处理中' + (order.refundedAmount ? '　已退 ' + money(order.refundedAmount) : '');
  if (order.refundedAmount > 0) {
    return (order.refundedAmount === order.paidAmount ? '全额退款 ' : '部分退款 ') + money(order.refundedAmount);
  }
  return '';
}

function nextStep(order) {
  if (['CANCELLED', 'PAID'].includes(order.status)) return null;
  if (role === 'ADMIN') {
    if (order.status === 'FINISHED' && order.quoteAmount != null && !order.billId)
      return ['/journey.html?id=' + order.id, '核对行程'];
    if (order.billId) return ['/finance.html?orderId=' + order.id, '核对资金'];
    return null;
  }
  if (!integrated) return null;
  if (role === 'DRIVER') return ['/driver/workbench', order.status === 'FINISHED' ? '去结算' : '回工作台'];
  if (order.status === 'PAYMENT_REQUESTED' && order.billId && order.paymentStatus !== 'SUCCESS') {
    const directPay =
      order.paymentStatus === null || order.paymentStatus === undefined || order.paymentStatus === 'FAILED';
    return ['/finance.html?orderId=' + order.id, directPay ? '去支付' : '核对支付'];
  }
  if (order.status === 'WAITING') return ['/passenger/', '查看匹配'];
  return ['/passenger/track/' + order.id, '查看进度'];
}

function renderRow(order) {
  const row = document.createElement('section');
  row.dataset.state = order.status;
  const meta = node('div', '', 'order-meta');
  meta.append(node('strong', '#' + order.id), node('time', date(order.createdAt)), node('span', order.city));
  const trip = node('div', '', 'order-route');
  trip.append(
    node('p', ui.displayStop(order.origin), 'pickup'),
    node('p', ui.displayStop(order.destination), 'dropoff'),
  );
  const people = node('div', '', 'order-people');
  if (role !== 'PASSENGER') people.append(node('p', '乘客　' + order.passenger));
  if (role !== 'DRIVER') people.append(node('p', '司机　' + (order.driver || '未接单')));
  if (order.serviceType) people.append(node('small', vehicles[order.serviceType] || order.serviceType));
  const cost = document.createElement('div');
  cost.className = 'history-cost';
  const amount = order.billAmount ?? order.quoteAmount ?? order.amount;
  const label = order.billId ? '账单 ' : order.quoteAmount != null ? '预估 ' : '订单金额 ';
  const stateText = orderStateText(order);
  const state = node('span', stateText, 'order-state');
  const price = node('strong', order.status === 'CANCELLED' ? '未收费' : money(amount));
  if (order.status !== 'CANCELLED') price.prepend(node('small', label));
  cost.append(price);
  const payment = refund(order) || paymentStates[order.paymentStatus];
  if (payment && payment !== stateText) cost.append(node('p', payment, 'muted'));
  const button = node('button', '详情', 'secondary');
  button.dataset.orderId = order.id;
  button.setAttribute('aria-label', '查看订单 #' + order.id + ' 详情');
  button.onclick = () => openDetail(order.id);
  const controls = node('div', '', 'row-actions');
  const next = nextStep(order);
  if (next) {
    const link = node('a', next[1]);
    link.href = next[0];
    controls.append(link);
  }
  controls.append(button);
  row.append(meta, trip, people, state, cost, controls);
  return row;
}

function fact(label, value) {
  $('historyFacts').append(node('dt', label), node('dd', value));
}

let detailVersion = 0;
let shareImage = null;
let imageEpoch = 0;
let imageBusy = false;

// Generated images belong to the open detail; any switch, close or content change drops the old one.
function dropShareImage() {
  imageEpoch++;
  imageBusy = false;
  if (shareImage?.url) URL.revokeObjectURL?.(shareImage.url);
  shareImage = null;
  $('tripImagePreview').hidden = true;
  $('tripImage').removeAttribute('src');
  $('saveTripImage').hidden = true;
  $('shareTripImage').hidden = true;
  $('tripImageStatus').textContent = '';
  $('generateTripImage').disabled = false;
  $('generateTripImage').textContent = '生成图片预览';
}

function prepareShare(order, version) {
  if (role !== 'PASSENGER' && role !== 'DRIVER') return;
  dropShareImage();
  const stops = $('includeStops');
  const preview = $('sharePreview');
  const result = $('shareResult');
  const share = $('shareTrip');
  const current = () => detail.open && version === detailVersion;
  let revision = 0;
  // 仅从允许分享的字段生成纯文本，避免复制详情页中的身份、凭证、取消原因和内部链接。
  function update() {
    ++revision;
    dropShareImage();
    result.textContent = '';
    const lines = ['行间出行　' + order.city + '　' + orderStateText(order), '下单时间 ' + date(order.createdAt)];
    if (stops.checked) lines.push(ui.displayStop(order.origin) + ' → ' + ui.displayStop(order.destination));
    if (order.status === 'CANCELLED') lines.push('未收费');
    else if (order.billId) lines.push('账单 ' + money(order.billAmount) + '　' + order.actualKm + ' 公里');
    else if (order.quoteAmount != null) lines.push('预估车费 ' + money(order.quoteAmount));
    if (refund(order)) lines.push(refund(order));
    preview.value = lines.join('\n');
  }
  stops.checked = false;
  stops.onchange = update;
  update();
  $('copyTrip').onclick = async () => {
    const snapshot = revision;
    try {
      await navigator.clipboard.writeText(preview.value);
      if (current() && revision === snapshot) result.textContent = '已复制行程摘要';
    } catch {
      if (!current() || revision !== snapshot) return;
      preview.select();
      result.textContent = '请手动复制选中的文字';
    }
  };
  share.hidden = typeof navigator.share !== 'function';
  share.onclick = async () => {
    const snapshot = revision;
    try {
      await navigator.share({ text: preview.value });
    } catch (error) {
      if (current() && revision === snapshot && error.name !== 'AbortError')
        result.textContent = '系统分享不可用，请复制摘要';
    }
  };
  const generate = $('generateTripImage');
  generate.onclick = async () => {
    if (!current() || imageBusy) return;
    const snapshot = revision;
    const ticket = ++imageEpoch;
    imageBusy = true;
    if (shareImage?.url) URL.revokeObjectURL?.(shareImage.url);
    shareImage = null;
    $('tripImagePreview').hidden = true;
    $('tripImage').removeAttribute('src');
    $('saveTripImage').hidden = true;
    $('shareTripImage').hidden = true;
    generate.disabled = true;
    generate.textContent = '正在生成…';
    $('tripImageStatus').textContent = '正在本地生成图片…';
    try {
      const cards = window.TripCard;
      if (!cards) throw Error('图片模块未加载');
      const options = {
        includeStops: stops.checked === true,
        dateText: date(order.createdAt),
        stateText: orderStateText(order),
      };
      if (options.includeStops) {
        options.originText = ui.displayStop(order.origin);
        options.destinationText = ui.displayStop(order.destination);
      }
      const card = await cards.record(order, options);
      if (ticket !== imageEpoch || !current() || snapshot !== revision) return;
      const url = URL.createObjectURL(card.blob);
      shareImage = { url, card };
      $('tripImage').src = url;
      $('tripImagePreview').hidden = false;
      $('saveTripImage').hidden = false;
      $('shareTripImage').hidden = !card.canShareFile;
      $('tripImageStatus').textContent = '图片已生成，可预览、保存；仅含上方摘要中的信息。';
    } catch {
      if (ticket !== imageEpoch || !current() || snapshot !== revision) return;
      shareImage = null;
      $('tripImagePreview').hidden = true;
      $('tripImage').removeAttribute('src');
      $('saveTripImage').hidden = true;
      $('shareTripImage').hidden = true;
      $('tripImageStatus').textContent = '图片暂时无法生成，仍可复制或系统分享文字摘要。';
    } finally {
      if (ticket === imageEpoch) {
        imageBusy = false;
        generate.disabled = false;
        generate.textContent = shareImage ? '重新生成图片' : '生成图片预览';
      }
    }
  };
  $('saveTripImage').onclick = () => {
    if (!shareImage || !current()) return;
    try {
      window.TripCard.save(shareImage.card);
      $('tripImageStatus').textContent = '已开始保存图片';
    } catch {
      if (current()) $('tripImageStatus').textContent = '保存失败，可长按或右键预览图保存。';
    }
  };
  $('shareTripImage').onclick = async () => {
    if (!shareImage || !current() || typeof navigator.share !== 'function') return;
    const snapshot = revision;
    const ticket = imageEpoch;
    const card = shareImage.card;
    try {
      await navigator.share({ files: [card.file], text: preview.value, title: '行间出行行程记录' });
    } catch (error) {
      if (ticket !== imageEpoch || !current() || snapshot !== revision || error.name === 'AbortError') return;
      $('tripImageStatus').textContent = '分享图片不可用，可保存图片或复制文字摘要。';
    }
  };
  $('historyShare').hidden = false;
}

let detailId;
const cancelling = new Set();

function prepareCancellation(order, version) {
  const input = $('historyReason');
  const confirm = $('confirmHistoryCancel');
  const feedback = $('historyCancelError');
  const id = order.id;
  input.required = role === 'ADMIN' || (role === 'DRIVER' && order.status !== 'ACCEPTED');
  $('historyReasonLabel').textContent = input.required ? '取消原因（必填）' : '取消原因（选填）';
  input.readOnly = false;
  confirm.disabled = false;
  confirm.textContent = '确认取消订单';
  $('historyCancel').hidden = false;
  $('historyCancelForm').onsubmit = async (event) => {
    event.preventDefault();
    if (confirm.disabled || cancelling.has(id) || version !== detailVersion || !detail.open) return;
    const reason = input.value.trim();
    if (input.required && !reason) {
      feedback.textContent = '请填写取消原因';
      input.focus();
      return;
    }
    feedback.textContent = '';
    if (!window.confirm('确认取消订单 #' + id + '？取消后无法恢复。')) return;
    cancelling.add(id);
    input.readOnly = confirm.disabled = $('reloadDetail').disabled = true;
    confirm.textContent = '正在取消…';
    feedback.textContent = '';
    let result;
    try {
      result = await api('/orders/' + id + '/cancel', 'POST', { expectedVersion: order.version, reason });
      if (
        String(result?.id) !== id ||
        result.status !== 'CANCELLED' ||
        !Number.isSafeInteger(result.version) ||
        result.version <= order.version
      )
        throw Error('取消回执不完整');
    } catch (error) {
      if (detailId !== id || !detail.open || error.name === 'AbortError') return;
      if (version !== detailVersion) {
        $('detailStatus').textContent = '请刷新详情核对取消结果。';
        return;
      }
      confirm.textContent = '确认取消订单';
      input.readOnly = false;
      if (error.status === 400) {
        confirm.disabled = false;
        feedback.textContent = error.message;
      } else if ([403, 404, 409].includes(error.status)) {
        feedback.textContent = '订单状态或操作权限已变化，请刷新详情核对。';
      } else {
        feedback.textContent = '取消结果尚未确认，请先刷新详情核对，避免重复提交。';
      }
      if (confirm.disabled) $('reloadDetail').scrollIntoView?.({ block: 'nearest' });
      return;
    } finally {
      cancelling.delete(id);
      if (detailId === id) $('reloadDetail').disabled = false;
    }
    if (detailId === id) input.readOnly = false;
    syncRow({ ...order, status: 'CANCELLED', version: result.version });
    if (role === 'DRIVER') today();
    if (detailId === id && detail.open) openDetail(id, true);
  };
}

// 只有管理员展开追踪时才请求全链路记录。关闭、刷新或换单后丢弃旧请求。
function prepareTrace(id, version) {
  const panel = $('orderTrace');
  const body = $('traceBody');
  let loading = false;
  let ready = false;
  panel.hidden = false;
  panel.ontoggle = async () => {
    if (!panel.open || loading || ready || !detail.open || version !== detailVersion) return;
    loading = true;
    body.replaceChildren(node('p', '正在核对订单记录…', 'muted'));
    try {
      const [{ renderTrace }, trace] = await Promise.all([
        import('/order-trace.js?v=20261226c'),
        api('/admin/orders/' + id + '/trace'),
      ]);
      if (!detail.open || version !== detailVersion) return;
      if (trace.orderId !== String(id)) throw Error('订单编号不一致，请刷新再试。');
      renderTrace(body, trace, { node, date, money, actions, orderStates, paymentStates, vehicles });
      ready = true;
    } catch (error) {
      if (!detail.open || version !== detailVersion) return;
      body.replaceChildren(node('p', '追踪记录暂时不可用，可收起后重试。' + error.message, 'muted'));
    } finally {
      loading = false;
    }
  };
}

async function openDetail(id, cancelled = false) {
  const version = ++detailVersion;
  if (id !== detailId || !detail.open) {
    $('historyReason').value = '';
    $('historyCancel').open = false;
  }
  detailId = id;
  dropShareImage();
  $('orderTrace').ontoggle = null;
  $('orderTrace').open = false;
  $('orderTrace').hidden = true;
  $('traceBody').replaceChildren();
  $('detailHeading').textContent = '订单 #' + id;
  $('detailStatus').textContent = '正在查询…';
  $('journeyLink').hidden = true;
  $('historyFacts').replaceChildren();
  $('historyShare').hidden = true;
  $('historyShare').open = false;
  $('sharePreview').value = '';
  $('shareResult').textContent = '';
  detail.scrollTop = 0;
  $('historyTimeline').replaceChildren();
  $('historyFinance').hidden = true;
  $('historyTrack').hidden = true;
  $('historyReport').hidden = true;
  $('historyContinue').hidden = true;
  $('historyCancel').hidden = true;
  $('historyCancelForm').onsubmit = (event) => event.preventDefault();
  $('confirmHistoryCancel').disabled = true;
  $('historyCancelError').textContent = '';
  $('reloadDetail').onclick = () => openDetail(id);
  $('reloadDetail').disabled = cancelling.has(id);
  if (!detail.open) detail.showModal();
  if (cancelling.has(id)) {
    $('detailStatus').textContent = '正在提交取消请求，请稍候…';
    return;
  }
  try {
    const { order, events, cancellation, canCancel } = await api('/order-history/' + id);
    if (version !== detailVersion || !detail.open) return;
    if (order?.id !== id) throw Error('订单编号不一致，请刷新详情。');
    if (
      !validRow(order) ||
      !Array.isArray(events) ||
      order.version < rows.get(id)?.version ||
      (cancelled && order.status !== 'CANCELLED')
    )
      throw Error('订单信息已变化，请刷新详情。');
    syncRow(order);
    $('detailStatus').textContent = orderStateText(order);
    if (role === 'ADMIN') prepareTrace(id, version);
    fact('下单时间', date(order.createdAt));
    fact('行程', order.city + '　' + ui.displayStop(order.origin) + ' → ' + ui.displayStop(order.destination));
    if (order.serviceType) fact('下单车型', vehicles[order.serviceType] ?? order.serviceType);
    fact('乘客', order.passenger);
    fact('司机', order.driver ?? '未接单');
    if (order.plate) {
      const type = vehicles[order.vehicleType] ?? order.vehicleType;
      fact('接单车辆', [order.plate, order.vehicleInfo, type].filter(Boolean).join('　'));
    }
    $('journeyLink').href = '/journey.html?id=' + id;
    $('journeyLink').hidden = false;
    $('journeyLink').textContent = role === 'ADMIN' ? '司乘资料、操作审计与异常处理 →' : '行程详情、联系与异常上报 →';
    if (cancellation) {
      fact('取消方', roles[cancellation.actorRole] || cancellation.actorRole);
      fact('取消前状态', orderStates[cancellation.priorStatus] || cancellation.priorStatus);
      fact('取消原因', cancellation.reason || '未填写');
    } else if (order.status === 'CANCELLED') {
      fact('取消记录', '未记录取消方和原因');
    }
    if (order.status === 'CANCELLED') fact('收费情况', '未收费');
    if (canCancel === true && order.status !== 'CANCELLED') prepareCancellation(order, version);
    else {
      $('historyReason').value = '';
      $('historyCancel').open = false;
    }
    prepareShare(order, version);
    if (order.quoteAmount != null) fact('报价', order.distanceKm + ' 公里　' + money(order.quoteAmount));
    if (order.billId) {
      fact('实际行程', order.actualKm + ' 公里　' + order.actualMinutes + ' 分钟');
      fact('最终账单', money(order.billAmount));
      fact('账单编号', order.billId);
    } else if (order.quoteAmount == null && order.status !== 'CANCELLED') {
      fact('订单金额', money(order.amount));
    }
    if (order.paymentStatus) fact('支付结果', paymentStates[order.paymentStatus] || order.paymentStatus);
    if (order.paidAmount != null) {
      fact('支付金额', money(order.paidAmount));
      fact('退款', refund(order) || '无退款');
    }
    for (const event of events) {
      const item = document.createElement('li');
      const time = node('time', date(event.createdAt));
      time.dateTime = event.createdAt;
      item.append(time, actions[event.action] || event.action);
      $('historyTimeline').append(item);
    }
    const step = nextStep(order);
    if (step) {
      $('historyContinue').href = step[0];
      $('historyContinue').textContent = step[1];
      $('historyContinue').hidden = false;
    }
    if (order.billId && !step && (!integrated || role === 'ADMIN')) {
      $('historyFinance').href = '/finance.html?orderId=' + id;
      $('historyFinance').textContent = role === 'ADMIN' ? '核对资金与退款' : '查看支付与退款';
      $('historyFinance').hidden = false;
    }
    if ((await ui.mode) !== true || version !== detailVersion || !detail.open) return;
    if (order.billId && order.status === 'PAID') {
      $('historyReport').href = '/funds/?orderId=' + id;
      $('historyReport').hidden = false;
    }
    if (role === 'PASSENGER' && order.driver && !step?.[0].startsWith('/passenger/track/')) {
      $('historyTrack').href = '/passenger/track/' + id;
      $('historyTrack').hidden = false;
    }
  } catch (error) {
    if (version === detailVersion && error.name !== 'AbortError')
      $('detailStatus').textContent = cancelled ? '订单已取消，请刷新详情查看记录。' : error.message;
  }
}

let queryVersion = 0;
let next;
let loading = false;
let filters;
let rows = new Map();
// 查询期间打开详情时，保留较新的状态，避免较慢的列表请求把订单改回旧版本。
const updates = new Map();
const observer =
  'IntersectionObserver' in window
    ? new IntersectionObserver(([entry]) => {
        if (entry.isIntersecting && !more.hidden) loadMore();
      })
    : null;

function validId(id) {
  return typeof id === 'string' && /^[1-9]\d{0,18}$/.test(id) && (id.length < 19 || id <= '9223372036854775807');
}

function validRow(order) {
  return (
    validId(order?.id) &&
    Number.isSafeInteger(order.version) &&
    order.version >= 0 &&
    Object.hasOwn(orderStates, order.status)
  );
}

function readFilters() {
  const params = new URLSearchParams();
  for (const [key, value] of new FormData(form)) if (value.trim()) params.set(key, value.trim());
  return params;
}

function describe(params) {
  const status = Array.from($('historyStatus').options).find((o) => o.value === params.get('status'));
  const parts = [status?.textContent || '全部'];
  if (params.has('orderId')) parts.push('#' + params.get('orderId'));
  const from = params.get('from');
  const to = params.get('to');
  if (from && to) parts.push(from === to ? from : from + ' 至 ' + to);
  else if (from) parts.push('自 ' + from + ' 起');
  else if (to) parts.push('截至 ' + to);
  if (params.has('passenger')) parts.push('已限定乘客');
  if (params.has('contact')) parts.push('已限定司乘信息');
  if (params.has('participant')) parts.push('用户 #' + params.get('participant'));
  return parts.join('　');
}

let failedQuery;
function showDraft() {
  const draft = readFilters().toString();
  $('historyDraft').hidden = loading || draft === failedQuery || draft === filters?.toString();
}

function showCount() {
  const count = rows.size;
  $('historyInfo').textContent = '已显示 ' + count + ' 条' + (next || !count ? '' : '，已全部加载');
  $('orderEmpty').hidden = !!count || !!next;
}

function matchesStatus(order, status) {
  if (status === 'ACTIVE')
    return ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS'].includes(order.status);
  if (status === 'COMPLETED') return ['FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(order.status);
  if (status === 'REFUND_PENDING') return order.pendingRefund;
  if (status === 'PARTIAL_REFUND')
    return !order.pendingRefund && order.refundedAmount > 0 && order.refundedAmount < order.paidAmount;
  if (status === 'FULL_REFUND')
    return !order.pendingRefund && order.refundedAmount > 0 && order.refundedAmount === order.paidAmount;
  return status === 'ALL' || status === order.status;
}

function syncRow(order) {
  if (loading) updates.set(order.id, order);
  if (!rows.has(order.id)) return;
  const current = list.querySelector('[data-order-id="' + order.id + '"]').closest('section');
  if (matchesStatus(order, filters.get('status'))) {
    rows.set(order.id, order);
    current.replaceWith(renderRow(order));
  } else {
    rows.delete(order.id);
    current.remove();
    if (!loading) showCount();
  }
}

function loadMore() {
  if (next && !loading && !more.hidden) load(filters, next);
}

async function load(requested, cursor) {
  const version = ++queryVersion;
  const params = new URLSearchParams(requested);
  if (cursor) params.set('beforeId', cursor);
  loading = true;
  updates.clear();
  failedQuery = undefined;
  observer?.unobserve(more);
  more.hidden = true;
  const errorBox = $('historyError');
  errorBox.hidden = true;
  $('historyDraft').hidden = true;
  $('historyInfo').textContent = cursor ? '正在加载更多…' : '正在查询…';
  $('orderEmpty').hidden = true;
  list.setAttribute('aria-busy', 'true');
  try {
    const result = await api('/order-history?' + params);
    if (version !== queryVersion) return;
    const after = result?.nextBeforeId;
    if (
      !Array.isArray(result?.items) ||
      !result.items.every(validRow) ||
      (after != null &&
        (!validId(after) || after !== result.items.at(-1)?.id || (cursor && BigInt(after) >= BigInt(cursor))))
    ) {
      throw Error('订单列表或翻页编号异常。');
    }
    const page = new Map();
    const selected = requested.get('status');
    for (const item of result.items) {
      if (cursor && rows.has(item.id)) continue;
      const latest = updates.get(item.id) || rows.get(item.id);
      const row =
        latest && (latest.version > item.version || (updates.has(item.id) && latest.version === item.version))
          ? latest
          : item;
      if (matchesStatus(row, selected)) page.set(row.id, row);
      else page.delete(row.id);
    }
    const additions = Array.from(page.values(), renderRow);
    if (cursor) {
      list.append(...additions);
      for (const [id, row] of page) rows.set(id, row);
    } else {
      list.replaceChildren(...additions);
      rows = page;
    }
    next = after;
    filters = requested;
    $('historyScope').textContent = describe(filters);
    for (const tab of $('orderTabs').children)
      tab.setAttribute('aria-pressed', String(tab.dataset.filter === selected));
    $('clearOrders').hidden = ![...filters].some(([k, v]) => k !== 'status' || v !== 'ALL');
    if (next) {
      more.hidden = false;
      observer?.observe(more);
    }
  } catch (error) {
    if (version !== queryVersion || error.name === 'AbortError') return;
    const retry = $('historyRetry');
    failedQuery = requested.toString();
    retry.textContent = cursor ? '重试加载' : '重试查询';
    retry.onclick = () => load(requested, cursor);
    (cursor ? more : list).before(errorBox);
    $('historyErrorText').textContent =
      (cursor ? '加载更多失败。' : '查询失败（' + describe(requested) + '）。') +
      (filters ? '仍显示上次结果。' : '') +
      error.message;
    errorBox.hidden = false;
  } finally {
    if (version === queryVersion) {
      updates.clear();
      loading = false;
      if (filters) showCount();
      else $('historyInfo').textContent = '';
      showDraft();
      list.setAttribute('aria-busy', 'false');
    }
  }
}

let statsVersion = 0;
async function today() {
  const version = ++statsVersion;
  $('statsRetry').hidden = true;
  $('statsInfo').textContent = '正在更新今日统计…';
  try {
    const stats = await api('/order-history/today');
    if (version !== statsVersion) return;
    const hours = Math.floor(stats.onlineSeconds / 3600);
    const minutes = Math.floor(stats.onlineSeconds / 60) % 60;
    const items = [];
    for (const [label, value] of [
      ['接单', stats.acceptedCount + ' 单'],
      ['在线时长', hours + ' 时 ' + minutes + ' 分'],
      ['行程入账', money(stats.income)],
      ['扣除退款后', money(stats.netIncome)],
    ]) {
      const item = document.createElement('div');
      item.append(node('dt', label), node('dd', value));
      items.push(item);
    }
    $('historyStats').replaceChildren(...items);
    $('statsInfo').textContent = '今日退款扣回 ' + money(stats.refunds) + '，不含提现或充值。';
  } catch (error) {
    if (version !== statsVersion || error.name === 'AbortError') return;
    $('statsInfo').textContent =
      '今日统计更新失败。' + ($('historyStats').childElementCount ? '仍显示上次结果。' : '') + error.message;
    $('statsRetry').hidden = false;
  }
}

function search() {
  if (!form.reportValidity()) return;
  const params = readFilters();
  for (const key of ['orderId', 'participant']) {
    if (params.has(key) && !validId(params.get(key))) {
      ui.notice((key === 'orderId' ? '订单' : '关联用户') + '编号应为 1 至 9223372036854775807 之间的整数。', true);
      form.elements[key].focus();
      return;
    }
  }
  if (params.has('from') && params.has('to') && params.get('from') > params.get('to')) {
    ui.notice('开始日期不能晚于结束日期', true);
    return;
  }
  ui.notice('');
  load(params);
  if (!$('driverToday').hidden) today();
}

const filterKeys = ['status', 'from', 'to', 'orderId', 'passenger', 'contact', 'participant', 'day', 'detail'];

// Reset clears the visible fields first, then drops only known filter parameters and the detail hash.
function resetFilters() {
  for (const name of ['from', 'to', 'orderId', 'passenger', 'contact', 'participant']) {
    const field = form.elements[name];
    if (field) field.value = '';
  }
  $('historyStatus').value = 'ALL';
  const params = new URLSearchParams(location.search);
  for (const key of filterKeys) params.delete(key);
  const query = params.toString();
  const hash = location.hash === '#detail' ? '' : location.hash || '';
  window.history?.replaceState?.(null, '', location.pathname + (query ? '?' + query : '') + hash);
  $('historyDraft').hidden = true;
  search();
}

async function setup() {
  const user = await api('/auth/me');
  role = user.role;
  integrated = await ui.mode;
  await ui.identity(user);
  const title = { ADMIN: '订单管理', DRIVER: '行程记录', PASSENGER: '我的订单' }[role];
  $('historyTitle').textContent = title;
  document.title = title + ' - 行间';
  $('historyRefresh').onclick = search;
  const shortcuts = [
    ['ALL', '全部'],
    ['ACTIVE', '进行中'],
    ['PAYMENT_REQUESTED', '待支付'],
    ['COMPLETED', '已完成'],
    ['CANCELLED', '已取消'],
  ];
  if (role === 'ADMIN') shortcuts.splice(1, 0, ['WAITING', '等待接单']);
  for (const [value, label] of shortcuts) {
    const tab = node('button', label);
    tab.type = 'button';
    tab.dataset.filter = value;
    tab.onclick = () => {
      if (!form.reportValidity()) return;
      $('historyStatus').value = value;
      form.requestSubmit();
    };
    $('orderTabs').append(tab);
  }
  $('clearOrders').onclick = resetFilters;
  $('driverToday').hidden = user.role !== 'DRIVER';
  if (user.role === 'ADMIN') {
    $('passengerFilter').hidden = false;
    $('historyPassenger').disabled = false;
    $('historyRange').textContent = '全部历史订单，按下单时间从新到旧排列（北京时间）';
    for (const name of ['contactFilter', 'partyFilter']) {
      $(name).hidden = false;
      $(name).querySelector('input').disabled = false;
    }
    form.elements.participant.value = new URLSearchParams(location.search).get('participant') || '';
  }
  const params = new URLSearchParams(location.search);
  const day = params.get('day');
  if (user.role === 'ADMIN' && /^\d{4}-\d{2}-\d{2}$/.test(day)) {
    $('historyFrom').value = $('historyTo').value = day;
  }
  const status = params.get('status');
  if (Array.from($('historyStatus').options).some((o) => o.value === status)) $('historyStatus').value = status;
  const id = params.get('orderId');
  if (validId(id)) $('historyOrderId').value = id;
  more.onclick = loadMore;
  form.oninput = showDraft;
  $('statsRetry').onclick = today;
  form.onsubmit = (e) => {
    e.preventDefault();
    search();
  };
  form.onreset = (event) => {
    event?.preventDefault?.();
    resetFilters();
  };
  detail.onclose = () => {
    if (detail.open) return;
    detailVersion++;
    dropShareImage();
  };
  search();
  if ($('historyOrderId').value && location.hash === '#detail') openDetail(id);
}
if (ui.token) setup().catch((error) => ui.notice(error.message, true));
