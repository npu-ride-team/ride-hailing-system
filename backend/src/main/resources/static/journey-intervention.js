// 两种管理动作都以同一订单的详情为准。回执不明时，核对按钮只发读请求。
function startJourneyIntervention({ id, order, states, onUpdate }) {
  const { byId } = desk;
  const base = '/journeys/' + id;
  const stop = order.status === 'IN_PROGRESS';
  if (!stop && !(order.status === 'FINISHED' && order.quote_id && !order.bill_id)) return;
  const quoted = !!order.quote_id;
  const card = byId('stopPanel');
  const form = byId('stop');
  const reason = form.elements.reason;
  const submit = form.querySelector('button[type=submit]');
  const recover = byId('recoverBill');
  const check = byId('interventionCheck');
  const feedback = byId('interventionStatus');
  const action = stop ? '提前结束行程' : '恢复历史账单';
  const initial = order.status;
  let version = order.version;
  let busy = false;
  let pending = false;
  let received = false;
  let done = false;
  let meterEnded = false;

  card.hidden = false;
  card.dataset.mode = stop ? 'stop' : 'recover';
  byId('interventionTitle').textContent = action;
  byId('interventionHint').textContent = stop
    ? quoted
      ? '停止计费并释放司机。系统按实际行程出账，自动向乘客发起收款。'
      : '释放司机并记录原因。本单没有原报价，不会自动发起收款。'
    : '按原上下车记录、有效轨迹和当时的计价规则补出账单。恢复后仍需由司机确认收款。';
  function message(text, type = 'notice') {
    feedback.textContent = text;
    feedback.dataset.type = type;
    feedback.hidden = false;
  }
  function controls() {
    const locked = busy || pending || done;
    card.setAttribute('aria-busy', String(busy));
    form.hidden = !stop || done;
    recover.hidden = stop || done;
    submit.disabled = reason.disabled = recover.disabled = locked;
    check.hidden = !pending;
    check.disabled = busy;
    check.textContent = busy ? '正在核对…' : '核对处理结果';
    if (done) {
      card.dataset.mode = 'done';
      byId('interventionHint').hidden = true;
      byId('interventionTitle').textContent = '处理结果';
    }
  }
  reason.oninput = () => {
    byId('reasonCount').textContent = reason.value.length + ' / 200';
    reason.setCustomValidity('');
  };

  async function verify() {
    const next = await ui.api(base);
    const current = next?.order;
    if (
      String(current?.id) !== id ||
      !Array.isArray(next.events) ||
      ![initial, 'FINISHED', 'PAYMENT_REQUESTED', 'PAID'].includes(current.status) ||
      (current.bill_id && !(Number.isFinite(current.amount) && current.amount >= 0))
    )
      throw Error();
    const ended = current.status !== 'IN_PROGRESS';
    const interrupted = next.events.some((event) => event.action === 'interrupt');
    if (stop ? !ended : !current.bill_id) {
      // 成功回执与读取结果矛盾时继续锁定。恢复账单不改变订单版本。
      if (
        received ||
        meterEnded ||
        current.status !== initial ||
        (stop &&
          (interrupted || current.bill_id || !Number.isSafeInteger(current.version) || current.version < version))
      )
        throw Error();
      version = current.version;
      pending = false;
      message(
        stop
          ? '订单仍在行程中，已保留中止原因。请核实后重新确认。'
          : '尚未查到账单。请核实原始记录后再恢复，资料不完整时请人工核对。',
        'warning',
      );
    } else {
      if (quoted && !current.bill_id) throw Error();
      if (current.bill_id && !String(current.bill_id).trim()) throw Error();
      const result = stop ? (interrupted ? '行程已提前结束' : '行程已结束，未查到提前结束记录') : '已查到账单';
      const price = current.bill_id ? '，账单 ' + ui.money(current.amount) : '';
      onUpdate(next);
      done = true;
      pending = false;
      message(
        result +
          price +
          '。' +
          (current.status === 'FINISHED'
            ? current.bill_id
              ? '等待司机发起收款。'
              : '本单未自动发起收款。'
            : '订单状态为' + states[current.status] + '。'),
        'success',
      );
    }
  }

  async function run(readOnly) {
    if (busy || done || readOnly !== pending) return;
    const note = reason.value.trim();
    if (!readOnly) {
      if (stop && (!Number.isSafeInteger(version) || version < 0)) {
        pending = true;
        message('订单版本不完整，请先核对。', 'warning');
        controls();
        return;
      }
      if (stop && !note) {
        reason.setCustomValidity('请填写核实后的中止原因');
        reason.reportValidity();
        return;
      }
      const prompt = '确认' + action + '？订单 #' + id + '\n' + byId('interventionHint').textContent;
      if (!confirm(prompt + (stop ? '\n中止原因　' + note : ''))) return;
    }
    busy = true;
    controls();
    message(readOnly ? '正在核对本单处理结果…' : '正在提交，请勿重复操作…');
    try {
      if (!readOnly) {
        const response = stop
          ? await ui.api(base + '/interrupt', 'POST', { version, reason: note })
          : await ui.api('/orders/' + id + '/meter/recover', 'POST');
        received = stop ? response?.finished === true : !!response?.endedAt;
        pending = true;
      }
      await verify();
    } catch (error) {
      if (!pending && [400, 401, 403, 404, 422, 429].includes(error.status)) {
        message(error.message, 'warning');
      } else {
        pending = true;
        message(
          received
            ? '服务器已收到请求，暂未核实最新账单。请稍后核对。'
            : readOnly
              ? '暂时无法确认本单结果，请稍后再次核对。'
              : error.status === 409
                ? error.message + '。请核对最新记录。'
                : '处理结果待确认，请先核对，避免重复操作。',
          'warning',
        );
      }
    } finally {
      busy = false;
      controls();
    }
  }
  form.onsubmit = (event) => {
    event.preventDefault();
    if (stop) void run(false);
  };
  recover.onclick = () => {
    if (!stop) void run(false);
  };
  check.onclick = () => void run(true);
  controls();
  return {
    ended() {
      meterEnded = true;
      if (done || busy || pending) return;
      pending = true;
      message('行程状态已更新，请核对最新账单和处理记录。', 'warning');
      controls();
    },
  };
}
