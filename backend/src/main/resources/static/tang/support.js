const labels = { WAITING: '等待客服回复', REPLIED: '客服已回复', CLOSED: '已结束' };
const validId = (id) => /^[1-9]\d{0,18}$/.test(String(id)) && (typeof id === 'string' || Number.isSafeInteger(id));

export function mountDesk({ $, api, el, btn, hint, myself, live, orb, bubble, pose }) {
  const desk = $('desk'),
    footer = $('chat').parentNode;
  const path = '/tang/tickets';
  let version = 0,
    timer,
    alerts,
    latest = 0,
    resume;
  const isAdmin = () => myself().role === 'ADMIN';
  const get = async (suffix) => api(path + suffix);

  // 草稿与在途操作仅驻留当前页面，分别按新建咨询的订单和已有工单隔离。
  const drafts = new Map();
  function draftFor(key, text = '') {
    if (!drafts.has(key)) drafts.set(key, { text, pending: null, check: false, error: '' });
    return drafts.get(key);
  }

  function watch() {
    if (alerts || !live) return;
    let busy = false;
    async function update() {
      if (busy || document.hidden || !desk.hidden) return;
      busy = true;
      const turn = version;
      try {
        const items = await get('');
        if (turn !== version || !desk.hidden || document.hidden) return;
        const pending = items.filter((t) => t.state === (isAdmin() ? 'WAITING' : 'REPLIED'));
        const last = Math.max(0, ...pending.map((t) => t.updated));
        if (last > latest) {
          orb.dataset.alert = '';
          bubble(isAdmin() ? '有新的客服咨询' : '你的工单有新回复');
          latest = last;
        }
      } catch {
        /* 后台提醒不可用时不打断当前页面。 */
      } finally {
        busy = false;
      }
    }
    void update();
    alerts = setInterval(update, 20000);
  }

  function stop() {
    clearInterval(timer);
    if (resume) document.removeEventListener('visibilitychange', resume);
    resume = null;
  }

  function back() {
    ++version;
    stop();
    desk.hidden = true;
    desk.replaceChildren();
    $('body').hidden = footer.hidden = false;
    $('scope').hidden = myself().role === 'GUEST';
    $('mode').textContent = '行间出行助手';
    hint();
  }

  function show(title, ret = back) {
    stop();
    hint();
    delete orb.dataset.alert;
    $('body').hidden = footer.hidden = $('scope').hidden = $('picker').hidden = true;
    $('mode').textContent = isAdmin() ? '客服工作台' : '人工客服';
    desk.hidden = false;
    desk.replaceChildren();
    desk.scrollTop = 0;
    const row = el('div', null, 'row');
    row.append(el('h3', title), btn(ret === back ? '返回智能问答' : '返回工单', ret, 'link'));
    desk.append(row);
    return ++version;
  }

  function orderLink(id) {
    const a = el('a', '查看订单 #' + id + ' 与售后 ›');
    a.href = '/journey.html?id=' + id;
    return a;
  }

  function notice() {
    const box = el('div', null, 'desk-notice');
    box.setAttribute('role', 'status');
    box.hidden = true;
    return {
      box,
      show(text, ...buttons) {
        box.hidden = !text;
        box.replaceChildren(el('span', text), ...buttons);
      },
    };
  }

  function unavailable(suffix) {
    drafts.delete(suffix);
    show('工单不可用', home);
    desk.append(el('p', '无法访问这张工单，请返回列表核对。'));
  }

  // 一次只等一份读取结果。写入使旧读取失效，成功后补查一次，不因慢于轮询周期而丢失响应。
  function poll(turn, suffix, interval, render, { state, loading }) {
    const error = notice();
    if (suffix) desk.append(error.box);
    else loading.after(error.box);
    let reading = false,
      queued = false,
      revision = 0,
      last = '';
    async function refresh(manual = false) {
      if (turn !== version || state?.pending || (state?.check && !manual) || (!manual && document.hidden)) return;
      if (reading) {
        if (manual) queued = true;
        return;
      }
      reading = true;
      const before = revision;
      if (manual) error.show('正在核对…');
      try {
        const data = await get(suffix);
        if (turn !== version || revision !== before) return;
        const snapshot = JSON.stringify(data);
        if (manual || last !== snapshot) render(data, !last);
        last = snapshot;
        error.show('');
      } catch (e) {
        if (turn !== version || revision !== before || e.name === 'AbortError') return;
        if ([403, 404].includes(e.status) && suffix) return unavailable(suffix);
        if (!last) loading.textContent = suffix ? '暂时无法读取会话' : '暂时无法读取近期工单';
        error.show(
          (last ? '更新失败，仍显示上次记录。' : '读取失败。') + e.message,
          btn('重新加载', () => refresh(true), 'pill'),
        );
      } finally {
        reading = false;
        if (queued) {
          queued = false;
          void refresh(true);
        }
      }
    }
    resume = () => {
      if (!document.hidden) void refresh();
    };
    document.addEventListener('visibilitychange', resume);
    timer = setInterval(refresh, interval);
    return {
      refresh,
      invalidate() {
        ++revision;
        queued = false;
        error.show('');
      },
    };
  }

  function ticketButton(t) {
    const b = btn('', () => chat(t), 'ticket');
    const row = el('div', null, 'ticket-line');
    const state = el('strong', labels[t.state], 'ticket-state');
    state.dataset.state = t.state;
    row.append(state, el('small', '#' + t.id + (t.orderId ? '　订单 #' + t.orderId : '')));
    const info = (t.role === 'DRIVER' ? '司机' : '乘客') + '　' + new Date(t.updated).toLocaleString('zh-CN');
    b.append(row, el('div', t.subject, 'ticket-title'), el('small', info + (t.rating ? '　' + t.rating + ' 星' : '')));
    return b;
  }

  function home() {
    const { id } = myself();
    const turn = show(isAdmin() ? '客服工作台' : '我的客服工单');
    if (!live) {
      desk.append(el('p', '可通过行程与售后提交问题，管理员处理后会有消息通知。在线会话请使用本机 8084 入口。'));
      if (id) desk.append(orderLink(id));
      else {
        const a = el('a', '选择订单');
        a.href = '/history.html';
        desk.append(a);
      }
      return;
    }
    if (!isAdmin()) {
      const tools = el('div', null, 'desk-tools');
      tools.append(btn('＋ 新建咨询', compose, 'primary'));
      if (id) tools.append(orderLink(id));
      desk.append(tools);
    }
    const summary = el('p', '正在加载工单…', 'desk-note'),
      tabs = el('div', null, 'desk-tabs'),
      list = el('div');
    tabs.setAttribute('role', 'group');
    tabs.setAttribute('aria-label', '筛选近期工单');
    desk.append(summary, tabs, list);
    let items = [],
      filter = 'ALL';
    const states = { ALL: '全部', WAITING: '待回复', REPLIED: '已回复', CLOSED: '已结束' };
    function display() {
      for (const tab of tabs.children) {
        const key = tab.dataset.filter;
        const count = key === 'ALL' ? items.length : items.filter((t) => t.state === key).length;
        tab.textContent = states[key] + ' ' + count;
        tab.setAttribute('aria-pressed', String(key === filter));
      }
      const visible = items.filter((t) => filter === 'ALL' || t.state === filter);
      list.replaceChildren(...visible.map(ticketButton));
      if (!visible.length) list.append(el('p', items.length ? '暂无符合条件的工单' : '暂无咨询记录', 'desk-empty'));
    }
    for (const key of Object.keys(states)) {
      const tab = btn('', () => {
        filter = key;
        display();
      });
      tab.dataset.filter = key;
      tabs.append(tab);
    }
    tabs.hidden = true;
    const reader = poll(
      turn,
      '',
      4500,
      (data) => {
        if (!Array.isArray(data) || !data.every((t) => validId(t.id) && Object.hasOwn(labels, t.state)))
          throw Error('工单列表不完整');
        items = data;
        const ratings = items.filter((t) => t.rating);
        summary.textContent =
          (items.length === 80 ? '仅显示最近 80 张工单' : '近期工单 ' + items.length + ' 张') +
          (isAdmin() && ratings.length
            ? '　平均评分 ' + (ratings.reduce((s, t) => s + t.rating, 0) / ratings.length).toFixed(1) + '/5'
            : '');
        tabs.hidden = !items.length;
        display();
      },
      { loading: summary },
    );
    void reader.refresh();
  }

  function editor(state, placeholder) {
    const input = el('textarea');
    input.rows = 3;
    input.maxLength = 600;
    input.placeholder = placeholder;
    input.setAttribute('aria-label', placeholder);
    input.value = state.text;
    const count = el('small', null, 'desk-count');
    input.oninput = () => {
      state.text = input.value;
      count.textContent = input.value.length + ' / 600';
    };
    input.oninput();
    return { input, count };
  }

  // 不重放写请求。只有明确的校验失败允许直接修改，断网、冲突或不完整回执先查记录。
  function write(state, suffix, body) {
    state.error = '';
    state.pending = (async () => {
      try {
        const result = await api(path + suffix, 'POST', body);
        if (!validId(result?.id) || (suffix && suffix !== '/' + result.id)) throw Error('回执不完整');
        if (body.text != null && state.text.trim() === body.text) state.text = '';
        return result;
      } catch (e) {
        if (suffix && [403, 404].includes(e.status)) {
          drafts.delete(suffix);
          state.denied = true;
          state.text = '';
        } else if (e.status === 400 || (!suffix && [403, 404, 409].includes(e.status))) state.error = e.message;
        else state.check = true;
      } finally {
        state.pending = null;
      }
    })();
    return state.pending;
  }

  function recovery(info, unlock) {
    info.show(
      '已更新记录。请核对上次内容是否已送达，避免重复提交。',
      btn('已送达，清除草稿', () => unlock(true), 'pill'),
      btn('未送达，继续编辑', () => unlock(false), 'pill'),
    );
  }

  function compose() {
    const { id, lastQuestion } = myself();
    const turn = show('新建人工咨询', home);
    const key = 'new:' + (id || '');
    const state = draftFor(key, lastQuestion);
    const { input, count } = editor(state, '请描述需要客服处理的问题');
    const info = notice(),
      results = el('div');
    const submitter = btn(
      '确认提交',
      async () => {
        if (turn !== version || state.pending || state.check) return;
        const text = input.value.trim();
        if (!text) {
          info.show('请填写咨询内容。');
          input.focus();
          return;
        }
        write(state, '', { orderId: id || null, text });
        await settle();
      },
      'primary',
    );
    desk.append(
      el('p', id ? '关联订单 #' + id : '通用咨询，未关联订单', 'desk-scope'),
      input,
      count,
      el('p', '客服将看到咨询内容和关联订单。请勿填写密码、验证码或银行卡信息。', 'desk-note'),
      submitter,
      info.box,
      results,
    );

    async function check() {
      info.show('正在查询近期工单…');
      try {
        const items = await get('');
        if (turn !== version) return;
        const related = items.filter((t) => validId(t.id) && String(t.orderId || '') === String(id || ''));
        results.replaceChildren(
          el(
            'p',
            related.length ? (id ? '此订单的近期工单' : '近期通用咨询') : '近期列表没有相应工单，请稍后再核对。',
            'desk-note',
          ),
          ...related.map(ticketButton),
        );
        recovery(info, (clear) => {
          state.check = false;
          if (clear) {
            drafts.delete(key);
            home();
            return;
          }
          results.replaceChildren();
          void settle();
          input.focus();
        });
      } catch (e) {
        if (turn === version) info.show('核对失败。' + e.message, btn('核对结果', check, 'pill'));
      }
    }
    async function settle() {
      input.readOnly = submitter.disabled = !!state.pending || state.check;
      submitter.textContent = state.pending ? '正在提交…' : '确认提交';
      if (state.pending) {
        info.show('');
        const result = await state.pending;
        if (result) drafts.delete(key);
        if (turn !== version) return;
        if (result) {
          chat({ id: result.id, orderId: id });
          return;
        }
        return settle();
      }
      if (state.check) info.show('提交结果尚未确认，请先核对近期工单。', btn('核对结果', check, 'pill'));
      else info.show(state.error);
    }
    void settle();
    if (!input.readOnly) input.focus();
  }
  function chat(ticket) {
    if (!validId(ticket?.id)) {
      home();
      return;
    }
    const turn = show('工单 #' + ticket.id, home);
    const suffix = '/' + ticket.id;
    const state = draftFor(suffix);
    const status = el('span', '正在读取会话…', 'ticket-state');
    const meta = el('div', null, 'ticket-line');
    meta.append(status);
    if (ticket.orderId && validId(ticket.orderId)) meta.append(orderLink(ticket.orderId));
    const messages = el('div', null, 'desk-messages');
    messages.setAttribute('role', 'log');
    const actions = el('div'),
      buttons = el('div', null, 'desk-tools'),
      rating = el('div', null, 'desk-rating');
    const { input, count } = editor(state, isAdmin() ? '输入回复' : '补充问题…');
    const info = notice();
    let current,
      review = false;
    buttons.append(btn('发送消息', () => send(false), 'primary'));
    if (isAdmin()) buttons.append(btn('回复并结单', () => send(true), 'link'));
    actions.append(input, count, buttons);
    actions.hidden = true;
    desk.append(meta, messages, actions, rating, info.box);
    const reader = poll(turn, suffix, 3000, render, { state, loading: status });
    function lock(locked) {
      input.readOnly = locked;
      for (const b of desk.querySelectorAll('.desk-tools button, .desk-rating button')) b.disabled = locked;
    }
    function send(close) {
      if (!current || current.state === 'CLOSED' || input.readOnly) return;
      const text = input.value.trim();
      if (!text) {
        info.show('请填写消息内容。');
        input.focus();
        return;
      }
      if (close && !window.confirm('发送当前回复并结束本次服务？')) return;
      post({ text, close });
    }
    function post(body) {
      if (turn !== version || state.pending || state.check || review) return;
      reader.invalidate();
      write(state, suffix, body);
      void settle();
    }
    async function settle() {
      lock(true);
      if (state.pending) {
        info.show('正在提交…');
        const saved = await state.pending;
        if (turn !== version) return;
        if (state.denied) return unavailable(suffix);
        input.value = state.text;
        input.oninput();
        if (saved) {
          info.show('已提交，等待刷新会话。');
          current = null;
          await reader.refresh(true);
          return;
        }
      }
      if (state.check) {
        info.show(
          '结果尚未确认，请先核对会话记录，避免重复提交。',
          btn(
            '核对结果',
            () => {
              info.show('');
              void reader.refresh(true);
            },
            'pill',
          ),
        );
        info.box.scrollIntoView?.({ block: 'nearest' });
      } else if (state.error && current) {
        lock(false);
        info.show(state.error);
      } else void reader.refresh();
    }
    function render(data, first) {
      if (!Object.hasOwn(labels, data?.state) || !Array.isArray(data.messages)) throw Error('会话内容不完整');
      const bottom = first || !current || state.check || desk.scrollHeight - desk.scrollTop - desk.clientHeight < 90;
      current = data;
      status.textContent = labels[data.state];
      status.dataset.state = data.state;
      messages.replaceChildren();
      if (data.messages.length === 100) messages.append(el('p', '仅显示最近 100 条消息', 'desk-note'));
      for (const m of data.messages) {
        const admin = m.sender === 'ADMIN';
        const msg = el('div', m.content, 'msg' + (admin === isAdmin() ? ' me' : ''));
        msg.append(
          el('small', (admin ? '人工客服' : '咨询人') + '　' + new Date(m.sent).toLocaleString('zh-CN'), 'meta'),
        );
        messages.append(msg);
      }
      const closed = data.state === 'CLOSED';
      actions.hidden = closed;
      rating.replaceChildren();
      info.show('');
      if (closed) {
        stop();
        pose('happy');
        if (data.rating) rating.append(el('p', '服务评价 ' + data.rating + ' 星'));
        else if (!isAdmin()) {
          rating.append(el('p', '本次服务怎么样？'));
          for (let n = 1; n <= 5; n++) rating.append(btn(n + ' 星', () => post({ rating: n }), 'pill'));
        }
        if (state.text) {
          const note = el('details');
          note.append(el('summary', '会话已结束，查看上次草稿'), el('p', state.text));
          rating.append(note);
        }
        state.text = '';
        if (isAdmin() || data.rating) drafts.delete(suffix);
      }
      review = state.check && !closed && !!state.text;
      if (review) {
        recovery(info, (clear) => {
          state.check = review = false;
          if (clear) {
            input.value = '';
            input.oninput();
          }
          info.show('');
          lock(false);
          input.focus();
        });
      } else state.check = false;
      lock(review || (closed && !!data.rating));
      if (bottom) desk.scrollTop = desk.scrollHeight;
    }
    void settle();
  }
  return { back, home, watch, chat };
}
