function createJourneyChat({ id, user, onClosed }) {
  const { byId, el } = desk;
  const path = '/journeys/' + id + '/chat';
  const panel = byId('chatPanel');
  const log = byId('conversation');
  const empty = byId('chatEmpty');
  const retry = byId('chatRetry');
  const latest = byId('chatLatest');
  const chatStatus = byId('chatStatus');
  const sendStatus = byId('sendStatus');
  const form = byId('chat');
  const input = form.elements.content;
  const send = form.querySelector('button[type=submit]');
  let after = 0;
  let revision = 0;
  let closed = false;
  let reading = false;
  let readAgain = false;

  function status(target, text = '', state = '') {
    target.textContent = text;
    target.dataset.state = state;
    target.hidden = !text;
  }

  function close() {
    if (closed) return;
    closed = true;
    readAgain = false;
    panel.hidden = true;
    input.value = '';
    input.disabled = send.disabled = retry.disabled = true;
    retry.hidden = latest.hidden = empty.hidden = true;
    log.replaceChildren();
    log.setAttribute('aria-busy', 'false');
    status(chatStatus);
    status(sendStatus);
  }

  function stopOnDenied(error) {
    if (closed) return true;
    if (error.status !== 403 && error.name !== 'AbortError') return false;
    close();
    if (error.status === 403) onClosed?.();
    return true;
  }

  function atBottom() {
    return log.scrollHeight - log.clientHeight - log.scrollTop <= 32;
  }
  function jumpToLatest() {
    log.scrollTop = log.scrollHeight;
    latest.hidden = true;
  }
  latest.textContent = '跳到最新消息';
  latest.onclick = jumpToLatest;
  log.onscroll = () => {
    latest.hidden = closed || atBottom();
  };

  function append(rows) {
    const follow = !after || atBottom();
    const fragment = document.createDocumentFragment();
    let cursor = after;
    for (const row of rows) {
      const key = Number(row.id);
      if (!Number.isSafeInteger(key) || key <= 0) throw Error('消息编号无效');
      if (key <= cursor) continue;
      const mine = String(row.sender) === String(user.id);
      const message = el('div', null, mine ? 'message mine' : 'message');
      const meta = el('div', null, 'message-meta');
      meta.append(el('span', mine ? '我' : '对方'), el('time', ui.date(row.created_at)));
      message.append(meta, el('p', ui.displayStop?.(row.content) ?? row.content, 'prose'));
      fragment.append(message);
      cursor = key;
    }
    if (cursor === after) return;
    log.append(fragment);
    after = cursor;
    if (follow) jumpToLatest();
    else latest.hidden = false;
  }

  async function refresh() {
    if (closed || reading) return;
    reading = true;
    retry.disabled = true;
    log.setAttribute('aria-busy', 'true');
    try {
      do {
        readAgain = false;
        try {
          const rows = await ui.api(path + '?after=' + after);
          if (closed) return;
          if (!Array.isArray(rows)) throw Error('消息格式无效');
          const previous = after;
          append(rows);
          if (rows.length === 100 && after > previous) readAgain = true;
          empty.hidden = after > 0;
          retry.hidden = true;
          status(chatStatus);
        } catch (error) {
          if (stopOnDenied(error)) return;
          retry.hidden = false;
          empty.hidden = true;
          status(chatStatus, after ? '消息加载失败，已保留之前的消息。' : '消息加载失败，请重试。', 'error');
        }
      } while (readAgain && !closed && !document.hidden);
    } finally {
      reading = false;
      if (!closed) {
        retry.disabled = false;
        log.setAttribute('aria-busy', 'false');
      }
    }
  }

  input.oninput = () => {
    revision++;
    if (!send.disabled) status(sendStatus);
  };
  form.onsubmit = async (event) => {
    event.preventDefault();
    if (closed || send.disabled) return;
    const draft = input.value;
    const version = revision;
    const content = draft.trim();
    if (!content || content.length > 300) {
      status(sendStatus, content ? '消息不能超过 300 个字符。' : '请先输入消息。', 'error');
      input.focus();
      return;
    }
    send.disabled = true;
    status(sendStatus, '正在发送…', 'loading');
    try {
      const result = await ui.api(path, 'POST', { content });
      if (closed) return;
      if (result?.sent !== true) throw Error('未收到发送确认');
      if (revision === version && input.value === draft) input.value = '';
      status(sendStatus, '消息已发送', 'success');
    } catch (error) {
      if (stopOnDenied(error)) return;
      const rejected = error.status >= 400 && error.status < 500 && error.status !== 408;
      status(
        sendStatus,
        rejected ? '发送失败，' + error.message : '发送结果尚未确认，请先核对消息，避免重复发送。',
        'error',
      );
      if (rejected) return;
    } finally {
      if (!closed) send.disabled = false;
    }
    // A read started before the write may not contain the new message.
    if (reading) readAgain = true;
    else await refresh();
  };

  panel.hidden = false;
  input.disabled = send.disabled = false;
  retry.hidden = latest.hidden = empty.hidden = true;
  retry.textContent = '重新加载消息';
  retry.onclick = refresh;
  empty.textContent = '暂无消息';
  status(chatStatus, '正在加载消息…', 'loading');
  status(sendStatus);
  return { refresh, close };
}
