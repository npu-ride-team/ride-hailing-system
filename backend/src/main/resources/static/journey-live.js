// 联系和计费各自处理读请求与失败。单个接口暂不可用时，另一个仍可继续更新。
function startJourneyLive({ id, user, order, canChat, onState, onClosed }) {
  const { byId, el } = desk;
  const meter = byId('meter');
  const reading = byId('meterReading');
  const status = byId('meterStatus');
  const updated = byId('meterUpdated');
  const retry = byId('meterRetry');
  const contact = byId('chatClosed');
  const path = '/orders/' + id;
  const pickup = ['ACCEPTED', 'PICKING_UP', 'ARRIVED'];
  let state = order.status;
  let watching = !!order.quote_id && (state === 'IN_PROGRESS' || (canChat && pickup.includes(state)));
  let paused = false;
  let loading = false;
  let disposed = false;
  let timer;
  let chat = canChat && user.role !== 'ADMIN' ? createJourneyChat({ id, user, onClosed: closeContact }) : null;

  function schedule() {
    clearInterval(timer);
    if (!disposed && !document.hidden && (chat || (watching && !paused))) timer = setInterval(refresh, 5000);
  }
  function closeContact() {
    if (!chat) return;
    chat.close();
    chat = null;
    contact.textContent = '行程联系已关闭。请刷新查看最新行程。';
    contact.hidden = false;
    onClosed?.();
    schedule();
  }
  function changeState(next, text) {
    if (state === next) return;
    state = next;
    byId('workspace').dataset.status = next;
    const badge = byId('title').querySelector('.j-status');
    if (badge) badge.textContent = text;
    onState?.(next, text);
  }
  function finish(next, text) {
    watching = false;
    if (pickup.includes(state)) meter.hidden = true;
    changeState(next, text);
    closeContact();
    schedule();
  }
  function figure(label, value) {
    const item = el('div');
    item.append(el('dt', label), el('dd', value));
    return item;
  }
  function display(data) {
    if (![data?.amount, data?.distanceKm, data?.durationMinutes].every((n) => Number.isFinite(n) && n >= 0))
      throw Error('计费数据不完整');
    const ended = !!data.endedAt;
    meter.dataset.state = ended ? 'ended' : 'live';
    byId('meterTitle').textContent = ended ? '计费已结束' : '实时计费';
    reading.replaceChildren(
      figure(ended ? '结束时金额' : '当前金额', ui.money(data.amount)),
      figure('里程', data.distanceKm + ' 公里'),
      figure('时长', data.durationMinutes + ' 分钟'),
    );
    updated.textContent =
      '更新于 ' + new Date().toLocaleTimeString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
    status.textContent = ended ? '请刷新行程查看最终账单。' : '费用按实际行程更新，以最终账单为准。';
    retry.hidden = true;
    if (ended) finish('FINISHED', '行程已结束');
  }
  async function refreshMeter() {
    if (disposed || !watching || loading || paused || document.hidden) return;
    loading = true;
    retry.disabled = true;
    meter.setAttribute('aria-busy', 'true');
    try {
      // 接驾过程中还没有计费读数。确认上车后只轮询计费接口。
      if (pickup.includes(state)) {
        const current = await ui.api(path);
        if (disposed) return;
        if (current.status === 'CANCELLED') return finish('CANCELLED', '已取消');
        if (['FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(current.status))
          return finish(current.status, '行程已结束');
        if (pickup.includes(current.status)) {
          const labels = { ACCEPTED: '已接单', PICKING_UP: '接驾中', ARRIVED: '已到上车点' };
          changeState(current.status, labels[current.status]);
          meter.hidden = true;
          return;
        }
        if (current.status !== 'IN_PROGRESS') throw Error('暂时无法核实订单状态');
        changeState('IN_PROGRESS', '行程中');
      }
      meter.hidden = false;
      byId('meterTitle').textContent = '实时计费';
      retry.textContent = '重新读取计费';
      if (!reading.childElementCount) status.textContent = '正在读取行程费用…';
      const data = await ui.api(path + '/meter');
      if (!disposed) display(data);
    } catch (error) {
      if (disposed) return;
      if (error.name === 'AbortError') return dispose();
      meter.hidden = false;
      meter.dataset.state = 'error';
      retry.hidden = false;
      const beforeTrip = pickup.includes(state);
      if (beforeTrip) {
        byId('meterTitle').textContent = '接驾状态';
        retry.textContent = '重新读取状态';
      }
      if (error.status === 403) {
        paused = true;
        reading.replaceChildren();
        updated.textContent = '';
        status.textContent = beforeTrip
          ? '当前无权读取接驾状态，已暂停自动更新。'
          : '当前无权读取计费信息，已暂停自动更新。';
        schedule();
      } else if (beforeTrip) {
        status.textContent = '暂时无法核实是否上车，稍后会自动重试。';
      } else {
        status.textContent = reading.childElementCount
          ? '更新失败，以上是上次成功读取的费用。'
          : '暂时无法读取行程费用，稍后会自动重试。';
      }
    } finally {
      loading = false;
      if (!disposed) {
        retry.disabled = false;
        meter.setAttribute('aria-busy', 'false');
      }
    }
  }
  function refresh() {
    if (disposed || document.hidden) return;
    void chat?.refresh();
    void refreshMeter();
  }
  function resume() {
    schedule();
    refresh();
  }
  function leave(event) {
    if (event.persisted) clearInterval(timer);
    else dispose();
  }
  function dispose() {
    disposed = true;
    clearInterval(timer);
    chat?.close();
    retry.onclick = null;
    document.removeEventListener('visibilitychange', resume);
    window.removeEventListener('pagehide', leave);
    window.removeEventListener('pageshow', restore);
  }
  function restore(event) {
    if (event.persisted) resume();
  }
  retry.onclick = () => {
    paused = false;
    schedule();
    void refreshMeter();
  };
  document.addEventListener('visibilitychange', resume);
  window.addEventListener('pagehide', leave);
  window.addEventListener('pageshow', restore);
  resume();
  return { refresh, dispose };
}
