// 同一行程上的评价、上报和处理共用一次核对。草稿只留在本页，不进入本地存储。
function startJourneyAftercare({ user, data, base, onUpdate }) {
  const { byId, el } = desk;
  const { api, money, date } = ui;
  const admin = user.role === 'ADMIN';
  const own = user.role === 'PASSENGER' ? 'reviews' : 'driverReviews';
  const review = byId('review');
  const report = byId('report');
  const category = report.elements.category;
  const cases = byId('cases');
  const feedback = byId('aftercareFeedback');
  const check = byId('aftercareCheck');
  const reload = byId('reloadCases');
  const results = { OPEN: '待处理', CORRECTED: '已更正', CLOSED: '已回复', REJECTED: '已驳回' };
  let current = data;
  let busy = false;
  let pending;

  function status(panel, text, error = false) {
    if (feedback.parentNode !== panel) panel.querySelector('h2').after(feedback);
    byId('aftercareStatus').textContent = text;
    feedback.classList.toggle('j-warning', error);
    feedback.hidden = false;
    if (error) feedback.scrollIntoView?.({ block: 'nearest' });
  }

  function duplicate() {
    return current.cases.some((row) => row.category === category.value && row.state === 'OPEN');
  }

  function controls() {
    const locked = busy || !!pending;
    check.hidden = !pending;
    check.disabled = busy;
    check.textContent = busy ? '核对中…' : '核对结果';
    reload.disabled = locked;
    byId('refresh').disabled = locked;
    for (const f of [review, report, ...cases.querySelectorAll('form')]) {
      f.querySelector('button[type=submit]').disabled = locked || (f === report && (duplicate() || !category.value));
    }
    byId('reportHint').textContent = duplicate()
      ? '同类问题正在处理，请在下方查看进度，或选择其他类型。'
      : category.value === 'BILL'
        ? '请说明有疑问的收费项目。已支付账单需另行核对退款。'
        : category.value === 'INCIDENT'
          ? '请在行程结束前上报。遇到紧急情况请优先求助。'
          : '请描述发生时间和具体经过，不要填写密码或验证码。';
  }

  function showReviews() {
    const rating = byId('rating');
    rating.replaceChildren();
    for (const [label, rows] of [
      ['乘客评价', current.reviews],
      ['司机评价', current.driverReviews],
    ]) {
      for (const row of rows) {
        const head = el('div', null, 'j-score');
        const stars = el('strong', '★'.repeat(row.rating));
        stars.setAttribute('aria-label', row.rating + ' 星');
        head.append(el('b', label), stars);
        if (row.created_at) head.append(el('time', date(row.created_at)));
        rating.append(head);
        if (row.comment_text) rating.append(el('p', row.comment_text, 'prose'));
      }
    }
    review.hidden = admin || current.order.status !== 'PAID' || current[own].length > 0;
    byId('reviewPanel').hidden = review.hidden && !rating.childElementCount;
  }

  function resolution(item, draft) {
    const form = byId('resolution').content.firstElementChild.cloneNode(true);
    form.dataset.caseId = item.id;
    const { result, amount, password, note } = form.elements;
    if (draft) note.value = draft.note;
    if (item.category === 'BILL' && ['FINISHED', 'PAYMENT_REQUESTED'].includes(current.order.status)) {
      result.add(new Option('更正未支付账单', 'CORRECTED'));
      amount.value = draft?.amount || '';
    }
    if (draft && [...result.options].some((o) => o.value === draft.result)) result.value = draft.result;
    result.onchange = () => {
      password.value = '';
      for (const field of [amount, password]) field.parentNode.hidden = field.disabled = result.value !== 'CORRECTED';
    };
    result.onchange();
    form.onsubmit = (e) => {
      e.preventDefault();
      if (busy || pending || !form.isConnected || !validNote(note)) return;
      const body = { result: result.value, note: note.value.trim() };
      let message = '确认' + (body.result === 'REJECTED' ? '驳回' : '回复') + '工单 #' + item.id + '？';
      if (body.result === 'CORRECTED') {
        body.amount = Number(amount.value);
        body.expectedAmount = Number(current.order.amount);
        body.password = password.value;
        password.value = '';
        if (!Number.isFinite(body.expectedAmount) || body.amount === body.expectedAmount) {
          status(byId('casePanel'), '请核对当前账单，更正后金额应与当前金额不同。', true);
          return;
        }
        message =
          '确认将工单 #' + item.id + ' 的账单从 ' + money(body.expectedAmount) + ' 更正为 ' + money(body.amount) + '？';
      }
      if (confirm(message)) void save(form, '/cases/' + item.id, body, 'resolved', item.id);
    };
    return form;
  }

  function showCases() {
    const drafts = new Map();
    for (const f of cases.querySelectorAll('form')) {
      const { result, amount, note } = f.elements;
      drafts.set(f.dataset.caseId, { result: result.value, amount: amount.value, note: note.value });
    }
    cases.replaceChildren();
    const open = current.cases.filter((item) => item.state === 'OPEN');
    byId('caseCount').textContent = '待处理 ' + open.length + ' / 共 ' + current.cases.length + ' 条';
    byId('casePanel').hidden = !admin && !current.cases.length;
    if (!current.cases.length) cases.append(el('p', '本单暂无问题或异常上报记录。', 'j-empty'));
    for (const item of [...open, ...current.cases.filter((row) => row.state !== 'OPEN')]) {
      const row = el('section');
      const head = el('div', null, 'j-case-heading');
      const state = el('span', results[item.state] || '待核对', 'j-case-state');
      state.dataset.state = item.state;
      head.append(el('strong', desk.cases[item.category] + ' #' + item.id), state);
      row.append(head, el('time', date(item.created_at)), el('p', item.note, 'prose'));
      if (item.resolution) {
        const reply = el('div', null, 'j-reply');
        reply.append(el('b', '平台回复'), el('p', item.resolution, 'prose'));
        if (item.revised_amount != null)
          reply.append(el('strong', money(item.previous_amount) + ' → ' + money(item.revised_amount)));
        if (item.closed_at) reply.append(el('time', date(item.closed_at)));
        row.append(reply);
      }
      if (admin && item.state === 'OPEN') row.append(resolution(item, drafts.get(String(item.id))));
      cases.append(row);
    }
  }

  function showReport() {
    const previous = category.value;
    category.replaceChildren();
    for (const key of ['INCIDENT', 'COMPLAINT', 'BILL', 'APPEAL']) {
      if ((key === 'BILL' && !current.order.bill_id) || (key === 'INCIDENT' && !current.canChat)) continue;
      category.add(new Option(desk.cases[key], key));
    }
    if (previous) category.value = previous;
    if (!category.value || (!previous && report.elements.note.value)) {
      const placeholder = new Option('请选择问题类型', '', false, true);
      placeholder.disabled = true;
      category.add(placeholder, 0);
    }
    byId('reportPanel').hidden = byId('reportShortcut').hidden = admin || current.order.status === 'WAITING';
  }

  function render() {
    showReviews();
    showReport();
    showCases();
    controls();
  }

  function validNote(field) {
    field.setCustomValidity(field.value.trim() ? '' : '请填写具体内容，不能只输入空格');
    field.oninput = () => field.setCustomValidity('');
    return field.reportValidity();
  }

  // 只核对当前用户、当前行程的新记录，不能使用旧工单或另一方的评价认定提交成功。
  function reconcile(op, next) {
    if (op.receipt === 'reviewed') {
      const row = next[own][0];
      if (row)
        return row.rating === op.rating && row.comment_text === op.comment
          ? '评价已提交。'
          : '本单已有评价，请查看最新记录。';
    } else if (op.receipt === 'submitted') {
      const found = next.cases.find(
        (row) =>
          !current.cases.some((old) => old.id === row.id) &&
          row.category === op.category &&
          row.note === op.note &&
          String(row.submitter) === String(user.id),
      );
      if (found) {
        report.elements.note.value = '';
        return '问题已提交，工单 #' + found.id + '，可在处理记录中查看进度。';
      }
    } else {
      const row = next.cases.find((item) => item.id === op.id);
      if (row && row.state !== 'OPEN' && Object.hasOwn(results, row.state))
        return '工单 #' + row.id + ' ' + results[row.state] + '，请核对处理记录。';
    }
    return '';
  }

  async function readLatest() {
    const next = await api(base);
    if (
      String(next?.order?.id) !== String(data.order.id) ||
      !next.order.status ||
      ![next.cases, next.reviews, next.driverReviews, next.events].every(Array.isArray) ||
      next.cases.some(
        (item) =>
          String(item.order_id) !== String(data.order.id) || (!admin && String(item.submitter) !== String(user.id)),
      ) ||
      [...next.reviews, ...next.driverReviews].some(
        (item) => !Number.isInteger(item.rating) || item.rating < 1 || item.rating > 5,
      )
    )
      throw Error();
    const message = pending && reconcile(pending, next);
    if (pending?.acknowledged && !message) throw Error();
    const panel = pending?.panel || byId('casePanel');
    const missing = pending && !message;
    current = next;
    onUpdate(next);
    render();
    pending?.fields.forEach((field) => (field.disabled = false));
    pending = undefined;
    status(
      panel,
      message || (missing ? '未查到相应结果，已保留填写内容。请核实最新记录后再操作。' : '处理记录已更新。'),
      missing,
    );
  }

  async function refresh() {
    if (busy) return;
    busy = true;
    controls();
    try {
      await readLatest();
    } catch {
      status(
        pending?.panel || byId('casePanel'),
        pending ? '暂时无法确认结果，请稍后再次核对。' : '处理记录读取失败，请稍后刷新。',
        true,
      );
    } finally {
      busy = false;
      controls();
    }
  }

  async function save(form, path, body, receipt, id) {
    if (busy || pending) return;
    const panel = form.closest('article');
    const { rating, comment, category, note } = body;
    busy = true;
    const fields = [...form.elements].filter((field) => field.tagName !== 'BUTTON' && !field.disabled);
    // 核对期间仅锁定本次提交的输入，其他表单仍可编辑。
    const op = { panel, receipt, id, rating, comment, category, note, fields };
    fields.forEach((field) => (field.disabled = true));
    controls();
    status(panel, '正在提交…');
    try {
      const answer = await api(base + path, 'POST', body);
      if (answer?.[receipt] !== true) throw Error();
      pending = op;
      op.acknowledged = true;
      await readLatest();
    } catch (e) {
      if (!pending && [400, 401, 403, 404, 422, 429].includes(e.status)) {
        status(panel, e.message, true);
      } else {
        pending = op;
        status(
          panel,
          op.acknowledged
            ? '提交已收到，记录暂未更新。请核对结果。'
            : e.status === 409
              ? e.message + '，请先核对最新记录。'
              : '提交结果待确认，请先核对，避免重复提交。',
          true,
        );
      }
    } finally {
      if (!pending) fields.forEach((field) => (field.disabled = false));
      busy = false;
      controls();
    }
  }

  check.onclick = reload.onclick = refresh;
  category.onchange = controls;
  review.onsubmit = (e) => {
    e.preventDefault();
    if (review.hidden || busy || pending) return;
    void save(
      review,
      '/review',
      { rating: Number(review.elements.rating.value), comment: review.elements.comment.value.trim() },
      'reviewed',
    );
  };
  report.onsubmit = (e) => {
    e.preventDefault();
    if (
      byId('reportPanel').hidden ||
      busy ||
      pending ||
      !category.value ||
      duplicate() ||
      !validNote(report.elements.note)
    )
      return;
    void save(report, '/cases', { category: category.value, note: report.elements.note.value.trim() }, 'submitted');
  };
  byId('reportShortcut').onclick = () => {
    const panel = byId('reportPanel');
    panel.scrollIntoView({ behavior: 'smooth', block: 'center' });
    panel.classList.remove('j-flash');
    void panel.offsetWidth;
    panel.classList.add('j-flash');
    report.elements.note.focus({ preventScroll: true });
  };
  render();
}
