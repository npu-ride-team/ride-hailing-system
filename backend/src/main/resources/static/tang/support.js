const labels = { WAITING: '等待客服回复', REPLIED: '客服已回复', CLOSED: '已结束' };
export function mountDesk({ $, api, el, btn, hint, myself, live, panel, orb, bubble, pose }) {
  const desk = $('desk'),
    footer = $('chat').parentNode;
  const path = '/tang/tickets';
  let version = 0,
    timer,
    alerts,
    latest = 0,
    editing = false;
  const isAdmin = () => myself().role === 'ADMIN';
  const get = async (suffix) => api(path + suffix);
  function watch() {
    if (alerts || !live) return;
    async function update() {
      if (document.hidden || !desk.hidden) return;
      try {
        const items = await get('');
        const pending = items.filter((t) => t.state === (isAdmin() ? 'WAITING' : 'REPLIED'));
        const last = Math.max(0, ...pending.map((t) => t.updated));
        if (last > latest) {
          orb.dataset.alert = '';
          bubble(isAdmin() ? '有新的客服咨询' : '你的工单有新回复');
          latest = last;
        }
      } catch {
        /* 不干扰其他页面。 */
      }
    }
    void update();
    alerts = setInterval(update, 20000);
  }
  function back() {
    ++version;
    clearInterval(timer);
    desk.hidden = true;
    desk.replaceChildren();
    $('body').hidden = footer.hidden = false;
    $('scope').hidden = myself().role === 'GUEST';
    $('mode').textContent = '行间出行助手';
    hint();
  }
  function show(title, ret = back) {
    clearInterval(timer);
    hint();
    delete orb.dataset.alert;
    $('body').hidden = footer.hidden = $('scope').hidden = $('picker').hidden = true;
    $('mode').textContent = isAdmin() ? '客服工作台' : '人工客服';
    desk.hidden = false;
    desk.replaceChildren();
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
  async function home() {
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
      desk.append(btn('＋ 新建咨询', compose, 'primary'));
      if (id) desk.append(document.createTextNode(' '), orderLink(id));
    }
    const summary = el('p', '正在加载…'),
      list = el('div');
    desk.append(summary, list);
    let last = '';
    async function refresh() {
      if (turn !== version || document.hidden) return;
      try {
        const items = await get('');
        if (turn !== version || last === JSON.stringify(items)) return;
        last = JSON.stringify(items);
        const ratings = items.filter((t) => t.rating);
        summary.textContent = items.length
          ? '待回复 ' +
            items.filter((t) => t.state === 'WAITING').length +
            '　近期工单 ' +
            items.length +
            (isAdmin() && ratings.length
              ? '　评分 ' + (ratings.reduce((s, t) => s + t.rating, 0) / ratings.length).toFixed(1) + '/5'
              : '')
          : '暂无咨询记录';
        list.replaceChildren();
        for (const t of items) {
          const b = btn('', () => chat(t), 'ticket');
          b.append(
            el(
              'b',
              '#' +
                t.id +
                '　' +
                labels[t.state] +
                (t.orderId ? '　订单 #' + t.orderId : '') +
                (t.rating ? '　' + t.rating + ' 星' : ''),
            ),
            el('div', t.subject),
            el('small', (t.role === 'DRIVER' ? '司机' : '乘客') + '　' + new Date(t.updated).toLocaleString('zh-CN')),
          );
          list.append(b);
        }
      } catch (e) {
        if (turn === version) hint(e.message);
      }
    }
    void refresh();
    timer = setInterval(refresh, 4500);
  }
  async function submit(turn, url, body) {
    if (editing) return;
    editing = true;
    hint();
    try {
      const res = await api(url, 'POST', body);
      if (turn === version) return res;
    } catch (e) {
      if (turn === version) hint(e.message);
    } finally {
      editing = false;
    }
  }
  function compose() {
    const { id, lastQuestion } = myself();
    const turn = show('新建人工咨询', home);
    const note = el('textarea');
    note.rows = 6;
    note.maxLength = 600;
    note.placeholder = '请描述需要客服处理的问题';
    note.value = lastQuestion;
    const submitter = btn(
      '确认提交',
      async () => {
        const res = await submit(turn, path, { orderId: id, text: note.value });
        if (res) chat({ id: res.id, orderId: id });
      },
      'primary',
    );
    desk.append(
      el('p', id ? '关联订单 #' + id : '通用咨询　未关联订单'),
      note,
      el('p', '客服会看到上面的说明和关联订单。请勿填写密码、验证码或银行卡信息。提交后可随时回来查看回复。'),
      submitter,
    );
    note.focus();
  }
  function chat(ticket) {
    const turn = show('工单 #' + ticket.id, home);
    const url = path + '/' + ticket.id;
    const status = el('p'),
      messages = el('div'),
      actions = el('div'),
      rating = el('div');
    if (ticket.orderId) desk.append(orderLink(ticket.orderId));
    const input = el('textarea');
    input.rows = 3;
    input.maxLength = 600;
    input.placeholder = isAdmin() ? '输入回复' : '补充问题…';
    const send = async (close = false) => {
      if (close && !window.confirm('发送当前回复并结束本次服务？')) return;
      const res = await submit(turn, url, { text: input.value, close });
      if (res) {
        input.value = '';
        void refresh();
      }
    };
    actions.append(
      input,
      btn('发送消息', () => send(), 'primary'),
    );
    if (isAdmin())
      actions.append(
        document.createTextNode('　'),
        btn('回复并结单', () => send(true), 'link'),
      );
    desk.append(status, messages, actions, rating);
    let seq = 0,
      last = '';
    async function refresh() {
      if (turn !== version || document.hidden) return;
      const attempt = ++seq;
      try {
        const data = await get('/' + ticket.id);
        if (turn !== version || seq !== attempt || last === JSON.stringify(data)) return;
        const bottom = !last || desk.scrollHeight - desk.scrollTop - desk.clientHeight < 90;
        last = JSON.stringify(data);
        status.textContent = labels[data.state];
        messages.replaceChildren();
        for (const m of data.messages) {
          const admin = m.sender === 'ADMIN';
          const msg = el('div', m.content, 'msg' + (admin === isAdmin() ? ' me' : ''));
          msg.append(
            el('small', (admin ? '人工客服' : '咨询人') + '　' + new Date(m.sent).toLocaleTimeString('zh-CN'), 'meta'),
          );
          messages.append(msg);
        }
        if (data.state === 'CLOSED') {
          actions.hidden = true;
          rating.replaceChildren();
          clearInterval(timer);
          pose('happy');
          if (data.rating) rating.append(el('p', '服务评价 ' + data.rating + ' 星'));
          else if (!isAdmin()) {
            rating.append(el('p', '本次服务怎么样？'));
            for (let n = 1; n <= 5; n++)
              rating.append(
                btn(
                  n + ' 星',
                  async () => {
                    if (await submit(turn, url, { rating: n })) void refresh();
                  },
                  'pill',
                ),
              );
          }
        }
        if (bottom) desk.scrollTop = desk.scrollHeight;
      } catch (e) {
        if (turn === version) hint(e.message);
      }
    }
    void refresh();
    timer = setInterval(refresh, 3000);
  }
  return { back, home, watch, chat };
}
