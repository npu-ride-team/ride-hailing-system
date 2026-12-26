// 乘客按订单看实际消费，司机按分账看收入。两端共用独立的余额流水。
const walletBook = (() => {
  const amounts = (title, value) => {
    const item = node('div');
    item.append(node('span', title), node('strong', value));
    return item;
  };
  const link = (title, href) => {
    const a = node('a', title);
    a.href = href;
    return a;
  };
  function empty(title, hint) {
    const box = node('div');
    box.className = 'book-empty';
    box.append(node('strong', title), node('p', hint));
    return box;
  }
  function failure(container, message, retry) {
    const box = empty(message, '当前数据未更新，请稍后重试。');
    box.append(action('重新加载', retry));
    $(container).replaceChildren(box);
  }
  function show(id) {
    for (const button of $('bookNav').children) {
      const panel = button.getAttribute('aria-controls');
      $(panel).hidden = panel !== id;
      button.setAttribute('aria-pressed', String(panel === id));
    }
    if (id === 'earnings') earnings.centerDay();
  }
  function query(id, name, load) {
    const form = $(id);
    applyFilter(id, name, load);
    form.onreset = () => {
      filters[name] = {};
      run(() => load(1));
    };
    if (name === 'ledger') {
      const { from, to } = form.elements;
      from.onchange = () => {
        to.min = from.value;
      };
      to.onchange = () => {
        from.max = to.value;
      };
      form.addEventListener('reset', () => {
        to.min = from.max = '';
      });
    }
  }
  function glyph(d) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg'),
      path = document.createElementNS(ns, 'path');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    path.setAttribute('d', d);
    svg.append(path);
    return svg;
  }
  function setup(driver, integrated) {
    const panels = driver
      ? [
          ['earnings', '收入走势'],
          ['driverSplits', '每单收入'],
          ['withdrawalPanel', '提现进度'],
        ]
      : [['statement', '行程账单']];
    panels.push(['ledgerPanel', '余额流水']);
    const nav = $('bookNav');
    nav.hidden = false;
    for (const [id, title] of panels) {
      const b = node('button', title);
      b.type = 'button';
      b.setAttribute('aria-controls', id);
      b.onclick = () => show(id);
      nav.append(b);
      $('books').append($(id));
    }
    $('books').append($('resultPanel'));
    $('walletLinks').append($('walletAction'));
    if (driver) {
      const jump = $('cashJump');
      $('walletLinks').prepend(jump);
      jump.hidden = false;
      $('cashBinding').after($('cashApplication'));
      const change = action('更换账户', () => {
        $('payoutForm').hidden = !$('payoutForm').hidden;
        if ($('payoutForm').hidden) $('payoutForm').elements.password.value = '';
        else $('payoutForm').elements.accountLabel.focus();
        change.textContent = $('payoutForm').hidden ? '更换账户' : '取消更换';
      });
      change.id = 'changePayout';
      $('payoutStatus').after(change);
    } else {
      query('statementFilter', 'passenger-statement', statement);
      $('walletLinks').prepend(link('支付设置', '#preferenceForm'));
      const note = node('p');
      note.id = 'preferenceNote';
      note.setAttribute('role', 'status');
      $('preferenceForm').after(note);
      $('preferenceForm').onchange = () => {
        note.className = '';
        note.textContent = '点击保存后生效';
      };
    }
    query('ledgerFilter', 'ledger', ledger);
    if (!driver && integrated) $('walletAction').textContent = '待支付订单';
    show(panels.find(([id]) => location.hash === '#' + id)?.[0] || panels[0][0]);
  }
  function payout(label) {
    const changed = $('withdrawForm').elements.accountLabel.value !== label;
    $('changePayout').hidden = !label;
    if (changed || !label) {
      $('payoutForm').hidden = !!label;
      $('changePayout').textContent = '更换账户';
      $('payoutForm').elements.password.value = '';
    }
    $('cashApplication').hidden = !label;
    $('cashBinding').classList.toggle('linked', !!label);
  }
  function statementRow(r) {
    const paid = r.status === 'SUCCESS';
    const state =
      r.pendingRefund > 0
        ? '退款处理中'
        : r.refundStatus === 'FULL'
          ? '已全额退款'
          : r.refundStatus === 'FAILED'
            ? '退款未通过'
            : r.refunded > 0
              ? '已部分退款'
              : { UNPAID: '待支付', FAILED: '支付失败', PENDING: '支付中', UNKNOWN: '待核对', SUCCESS: '已支付' }[
                  r.status
                ];
    const row = link('', '/finance.html?orderId=' + r.orderId);
    row.className = 'statement-row';
    if (!paid || r.pendingRefund > 0) row.classList.add('unsettled');
    const main = node('div'),
      cost = node('div');
    const route = r.origin && r.destination ? r.origin + ' → ' + r.destination : '行程 #' + r.orderId;
    main.append(
      node('strong', route),
      node('small', '#' + r.orderId + '　' + ui.date(r.createdAt) + (r.channel ? '　' + labels[r.channel] : '')),
    );
    if (r.refunded || r.pendingRefund) {
      main.append(
        node(
          'small',
          '原车费 ' +
            ui.money(r.amount) +
            '　已退 ' +
            ui.money(r.refunded) +
            (r.pendingRefund ? '　待退 ' + ui.money(r.pendingRefund) : ''),
        ),
      );
    }
    cost.append(
      node('strong', (r.refunded ? '实付 ' : '') + ui.money(paid ? r.net : r.amount)),
      node('small', r.canPay ? '去支付' : state),
    );
    row.append(glyph('M4 16v-5l2-5h12l2 5v5H4Zm0-5h16M6 16v2m12-2v2M7 13.5h1m8 0h1'), main, cost);
    return row;
  }
  function statement(page = pageNumber['passenger-statement']) {
    return loadPage('passenger-statement', page, (data) => {
      $('walletSummary').replaceChildren(
        amounts('累计净支出', ui.money(data.net)),
        amounts('累计支付', ui.money(data.paid)),
        amounts('已退款', ui.money(data.refunded)),
      );
      const b = $('bookNav').querySelector('[aria-controls="statement"]');
      b.textContent = '行程账单';
      if (data.openCount) b.append(node('span', data.openCount + ' 待处理'));
      const rows = $('statementRows');
      rows.replaceChildren(...data.items.map(statementRow));
      if (!data.total) {
        const searched = filters['passenger-statement'];
        rows.append(
          searched.orderId || (searched.status && searched.status !== 'ALL')
            ? empty('没有符合条件的账单', '试试其他订单号或重置筛选。')
            : empty('暂时没有行程账单', '行程结束后，你可以在这里付款、核对车费和查看退款进度。'),
        );
      }
      pager('statementPages', data, statement);
    });
  }
  function ledgerRows(data) {
    $('ledgerTotals').replaceChildren(
      amounts('增加', '+' + ui.money(data.inflow)),
      amounts('减少', '−' + ui.money(data.outflow)),
      node('span', '共 ' + data.total + ' 笔'),
    );
    ui.table(
      'ledger',
      ['时间', '项目', '变动金额', '业务编号'],
      data.items.map((r) => [
        ui.date(r.created_at),
        labels[r.kind] || r.kind,
        (r.delta > 0 ? '+' : '−') + ui.money(Math.abs(r.delta)),
        r.reference_id,
      ]),
      '',
    );
    if (!data.total) {
      $('ledger').replaceChildren(
        empty(
          '没有符合条件的余额变动',
          user.role === 'PASSENGER'
            ? '微信和支付宝支付的车费请在行程账单中查看。'
            : '行程入账、退款扣回和提现冻结等变动会显示在这里。',
        ),
      );
    }
    $('ledger')
      .querySelectorAll('tbody tr')
      .forEach((tr, i) => {
        const r = data.items[i];
        tr.cells[2].className = r.delta > 0 ? 'credit' : 'debit';
        if (r.order_id)
          tr.cells[3].replaceChildren(
            link(
              '订单 #' + r.order_id,
              user.role === 'PASSENGER'
                ? '/finance.html?orderId=' + r.order_id
                : '/history.html?orderId=' + r.order_id + '#detail',
            ),
          );
      });
  }
  function withdrawalRows(items) {
    const list = $('withdrawalList');
    list.replaceChildren();
    if (!items.length) list.append(empty('暂无符合条件的提现记录', '提交后可在这里查看审核进度。'));
    for (const w of items) {
      const box = node('details'),
        summary = node('summary'),
        date = node('div');
      box.dataset.withdrawal = w.id;
      box.dataset.state = w.status;
      date.append(node('strong', w.account_label), node('small', ui.date(w.created_at)));
      summary.append(date, node('strong', ui.money(w.amount)), node('span', labels[w.status]));
      box.append(summary, node('p', '提现编号 ' + w.id));
      if (w.status === 'PENDING') {
        const due = w.expected_at || Date.parse(w.created_at) + 86400000;
        box.append(
          node(
            'p',
            new Date(due).getTime() < Date.now()
              ? '已超过预计审核时间，请联系管理员。'
              : '预计审核时间 ' + ui.date(due),
          ),
        );
      } else {
        box.append(
          node('p', (w.status === 'REJECTED' ? '已解冻 ' : '已到账 ') + (w.reviewed_at ? ui.date(w.reviewed_at) : '')),
        );
      }
      if (w.reason) box.append(node('p', '审核意见 ' + w.reason));
      list.append(box);
    }
  }
  return { setup, show, payout, statement, ledgerRows, withdrawalRows, amounts, failure, glyph };
})();
