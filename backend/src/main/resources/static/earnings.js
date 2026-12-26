const earnings = (() => {
  let available = 0,
    seq = 0;
  const yuan = (fen) => ui.money(fen / 100);
  function setup(form) {
    $('earnings').hidden = false;

    $('earnDays').onchange = load;
    $('withdrawForm').closest('article').id = 'cashApplication';
    $('payoutForm').closest('article').id = 'cashBinding';
    const hint = node('p');
    hint.id = 'cashHint';
    hint.setAttribute('role', 'status');
    const fill = node('button', '全部提现');
    fill.type = 'button';
    fill.id = 'cashAll';
    fill.className = 'secondary';
    const amount = form.elements.amount;
    const check = () => {
      const over = Math.round(Number(amount.value) * 100) > available;
      amount.setCustomValidity(over ? '超过可提现金额，请修改金额或刷新余额' : '');
      hint.textContent = over
        ? '金额超过可提现余额'
        : available && amount.valueAsNumber > 0
          ? '提现后可用 ' + yuan(available - Math.round(amount.valueAsNumber * 100))
          : available
            ? '最多可提现 ' + yuan(available)
            : '暂无可提现余额';
      hint.classList.toggle('over', over);
    };
    amount.placeholder = '0.00';
    amount.inputMode = 'decimal';
    amount.oninput = check;
    fill.onclick = () => {
      amount.value = (available / 100).toFixed(2);
      check();
      amount.focus();
    };
    amount.closest('label').after(fill, hint);
  }
  function setAvailable(value) {
    available = Math.round(value * 100);
    $('cashAll').disabled = available <= 0;
    $('withdrawForm').elements.amount.oninput();
  }
  async function load() {
    const ticket = ++seq;
    const days = $('earnDays').value;
    const summary = $('earnSummary'),
      bars = $('earnBars'),
      detail = $('earnDay');
    try {
      const rows = await api('/finance/reports/daily?days=' + days);
      if (ticket !== seq) return;
      const net = (r) => r.driverFen - r.driverRefundFen;
      const total = rows.reduce((sum, r) => sum + net(r), 0);
      const count = rows.reduce((sum, r) => sum + r.paymentCount, 0);
      const max = Math.max(1, ...rows.map((r) => Math.abs(net(r))));
      summary.replaceChildren(
        node('strong', yuan(total)),
        node('span', count + ' 笔收款'),
        node('span', '日均净收入 ' + yuan(Math.round(total / rows.length))),
      );
      function select(r, btn) {
        bars.querySelector('[aria-pressed=true]')?.setAttribute('aria-pressed', 'false');
        btn.setAttribute('aria-pressed', 'true');
        detail.replaceChildren(
          node('b', r.date),
          node('span', '分账 ' + yuan(r.driverFen)),
          node('span', '退款扣回 ' + yuan(r.driverRefundFen)),
          node('strong', '净收入 ' + yuan(net(r))),
        );
      }
      const selected = bars.querySelector('[aria-pressed=true]')?.dataset.day;
      bars.replaceChildren(
        ...rows.map((r) => {
          const btn = node('button'),
            bar = node('i');
          btn.type = 'button';
          btn.dataset.day = r.date;
          btn.setAttribute('aria-pressed', 'false');
          btn.setAttribute('aria-label', r.date + ' 净收入 ' + yuan(net(r)));
          bar.style.height = (Math.abs(net(r)) * 82) / max + 'px';
          if (net(r) < 0) bar.className = 'negative';
          btn.append(node('span', yuan(net(r))), bar, node('small', r.date.slice(5)));
          btn.onclick = () => select(r, btn);
          return btn;
        }),
      );
      const index = rows.findIndex((r) => r.date === selected);
      const target = index < 0 ? rows.length - 1 : index;
      select(rows[target], bars.children[target]);
      centerDay();
    } catch (e) {
      if (ticket !== seq) return;
      bars.replaceChildren();
      detail.replaceChildren();
      summary.textContent = '收入趋势暂时不可用，请刷新重试';
    }
  }
  function centerDay() {
    const current = $('earnBars').querySelector('[aria-pressed=true]');
    if (current)
      $('earnBars').parentElement.scrollLeft = current.offsetLeft - $('earnBars').parentElement.clientWidth / 2;
  }
  return { setup, setAvailable, load, centerDay };
})();
