import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (file) => readFileSync(resolve('../../backend/src/main/resources/static', file), 'utf8');
const byId = (id) => document.getElementById(id);
const base = '/journeys/42';
const created = '2026-12-01T10:00:00Z';
const comment = '约定位置容易找到';
const complaint = issue(72, 'COMPLAINT', '请核对上车时间');
const bill = issue(71, 'BILL', '请核对账单里程');
const unavailable = () => Object.assign(Error('服务暂不可用'), { status: 503 });

function issue(id, category, note) {
  return { id, order_id: 42, submitter: 7, category, note, state: 'OPEN', created_at: created };
}

function journey(status = 'PAID', cases = []) {
  return {
    order: { id: 42, passenger_id: 7, driver_id: 8, status, amount: 35.6, bill_id: 'bill-42' },
    canChat: false,
    canCancel: false,
    reviews: [],
    driverReviews: [],
    cases,
    events: [],
    parties: [],
    cancellation: [],
  };
}

function setup(role = 'PASSENGER', data = journey()) {
  const page = new DOMParser().parseFromString(read('journey.html'), 'text/html');
  document.body.replaceChildren(...page.body.children);
  byId('workspace').hidden = false;
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const get = vi.fn();
  const post = vi.fn();
  const ui = {
    api: (path, method = 'GET', body) => {
      if (method === 'GET') return get(path);
      if (method === 'POST') return post(path, body);
      throw Error('未模拟的请求 ' + method + ' ' + path);
    },
    money: (value) => '¥' + Number(value).toFixed(2),
    date: String,
    notice: vi.fn(),
  };
  const desk = new Function('ui', read('desk.js') + '\nreturn desk;')(ui);
  const start = new Function('desk', 'ui', read('journey-aftercare.js') + '\nreturn startJourneyAftercare;')(desk, ui);
  const user = { role, id: { PASSENGER: 7, DRIVER: 8, ADMIN: 9 }[role] };
  const onUpdate = vi.fn();
  start({ user, data, base, onUpdate });
  return { post, get, confirm, onUpdate };
}

function fill(form, values) {
  for (const [key, value] of Object.entries(values)) {
    const field = form.elements.namedItem(key);
    field.value = value;
    field.dispatchEvent(new Event('input', { bubbles: true }));
    field.dispatchEvent(new Event('change', { bubbles: true }));
  }
}

const submit = (form) => form.querySelector('button[type="submit"]');
const actionable = (button) => !!button && !button.closest('[hidden]') && !button.matches(':disabled');
const resolution = (canCorrect) =>
  [...byId('cases').querySelectorAll('form')].find(
    (form) => !!form.elements.result.querySelector('option[value="CORRECTED"]') === canCorrect,
  );

async function check() {
  const button = byId('aftercareCheck');
  expect(actionable(button)).toBe(true);
  button.click();
  await flushPromises();
}

afterEach(() => {
  vi.restoreAllMocks();
  document.body.replaceChildren();
});

test.each([
  ['PASSENGER', 'reviews', 'driverReviews'],
  ['DRIVER', 'driverReviews', 'reviews'],
])('%s 可以在对方已评价时独立评价，提交后刷新同单并保留上报草稿', async (role, own, other) => {
  const data = journey();
  data[other] = [{ rating: 5, comment_text: '对方评价', created_at: created }];
  const { post, get, confirm, onUpdate } = setup(role, data);
  const pending = Promise.withResolvers();
  post.mockReturnValueOnce(pending.promise);
  get.mockResolvedValueOnce({ ...data, [own]: [{ rating: 4, comment_text: comment, created_at: created }] });
  fill(byId('report'), { category: 'BILL', note: bill.note });
  const review = byId('review');
  fill(review, { rating: '4', comment });
  expect(actionable(submit(review))).toBe(true);
  submit(review).click();
  expect(actionable(submit(review))).toBe(false);
  review.requestSubmit();
  pending.resolve({ reviewed: true });
  await flushPromises();
  expect(post.mock.calls).toEqual([[base + '/review', { rating: 4, comment }]]);
  expect(confirm).not.toHaveBeenCalled();
  expect(get.mock.calls).toEqual([[base]]);
  expect(onUpdate).toHaveBeenCalled();
  expect(byId('rating').textContent).toContain(comment);
  expect(actionable(submit(byId('review')))).toBe(false);
  expect(byId('report').elements.category.value).toBe('BILL');
  expect(byId('report').elements.note.value).toBe(bill.note);
});

test.each(['断网', '503', '缺少回执'])(
  '上报%s后只读核对，读取失败或收到其他订单时保留草稿并阻止重放',
  async (failure) => {
    const { post, get, confirm } = setup();
    if (failure === '缺少回执') post.mockResolvedValueOnce({});
    else post.mockRejectedValueOnce(failure === '503' ? unavailable() : Error('网络已断开'));
    const wrong = journey('PAID', [issue(83, 'APPEAL', '其他行程的记录')]);
    wrong.order.id = 43;
    wrong.cases[0].order_id = 43;
    get
      .mockRejectedValueOnce(unavailable())
      .mockResolvedValueOnce(wrong)
      .mockResolvedValueOnce(journey('PAID', [complaint]));
    fill(byId('review'), { rating: '3', comment });
    const report = byId('report');
    fill(report, { category: complaint.category, note: complaint.note });
    submit(report).click();
    await flushPromises();
    expect(get).not.toHaveBeenCalled();
    for (let attempt = 0; attempt < 3; attempt++) {
      expect(actionable(submit(byId('report')))).toBe(false);
      expect(byId('report').elements.note.disabled).toBe(true);
      expect(byId('review').elements.comment.disabled).toBe(false);
      expect(byId('report').elements.note.value).toBe(complaint.note);
      byId('report').requestSubmit();
      await check();
      expect(byId('cases').textContent).not.toContain(wrong.cases[0].note);
    }
    expect(get.mock.calls).toEqual([[base], [base], [base]]);
    expect(post.mock.calls).toEqual([[base + '/cases', { category: complaint.category, note: complaint.note }]]);
    expect(confirm).not.toHaveBeenCalled();
    expect(actionable(byId('aftercareCheck'))).toBe(false);
    expect(byId('report').elements.note.disabled).toBe(false);
    expect(byId('cases').textContent).toContain(complaint.note);
    expect(byId('review').elements.rating.value).toBe('3');
    expect(byId('review').elements.comment.value).toBe(comment);
  },
);

test('已有同类待处理工单时阻止重复上报，其他类型可正常提交', async () => {
  const { post, get } = setup('PASSENGER', journey('PAID', [complaint]));
  const report = byId('report');
  fill(report, { category: complaint.category, note: '再次提交同类问题' });
  report.requestSubmit();
  await flushPromises();
  expect(post).not.toHaveBeenCalled();
  post.mockResolvedValueOnce({ submitted: true });
  get.mockResolvedValueOnce(journey('PAID', [complaint, bill]));
  fill(report, { category: bill.category, note: bill.note });
  submit(report).click();
  await flushPromises();
  expect(post.mock.calls).toEqual([[base + '/cases', { category: bill.category, note: bill.note }]]);
  expect(get.mock.calls).toEqual([[base]]);
  expect(byId('cases').textContent).toContain(bill.note);
});

test('另一工单已改价时先核对，保留更正草稿并按新金额重新确认', async () => {
  const { post, get, confirm } = setup('ADMIN', journey('PAYMENT_REQUESTED', [bill]));
  const values = { result: 'CORRECTED', amount: '28.45', note: '复核等待时间', password: 'test-only' };
  const latest = journey('PAYMENT_REQUESTED', [bill]);
  latest.order.amount = 31.25;
  post
    .mockRejectedValueOnce(Object.assign(Error('原金额已变化'), { status: 409 }))
    .mockRejectedValueOnce(unavailable());
  get.mockResolvedValueOnce(latest);
  const first = resolution(true);
  fill(first, values);
  submit(first).click();
  await flushPromises();
  await check();
  const second = resolution(true);
  expect(second.elements.note.value).toBe(values.note);
  expect(second.elements.amount.value).toBe(values.amount);
  expect(second.elements.password.value).toBe('');
  expect(post).toHaveBeenCalledOnce();
  fill(second, { password: 'test-again' });
  submit(second).click();
  await flushPromises();
  expect(post.mock.calls.map(([, body]) => body.expectedAmount)).toEqual([35.6, 31.25]);
  expect(confirm.mock.calls[1][0]).toContain('31.25');
});

test('处理一个工单后刷新失败只重读，另一工单保留金额和意见，不恢复管理员密码', async () => {
  const { post, get, confirm } = setup('ADMIN', journey('PAYMENT_REQUESTED', [complaint, bill]));
  const note = '已复核接驾记录';
  const correction = { result: 'CORRECTED', amount: '31.25', password: 'test-only', note: '按复核后的里程调整' };
  fill(resolution(true), correction);
  const form = resolution(false);
  fill(form, { result: 'CLOSED', note });
  confirm.mockReturnValueOnce(false);
  submit(form).click();
  await flushPromises();
  expect(confirm).toHaveBeenCalledOnce();
  expect(post).not.toHaveBeenCalled();
  expect(form.elements.note.value).toBe(note);
  const closed = { ...complaint, state: 'CLOSED', resolution: note };
  post.mockResolvedValueOnce({ resolved: true });
  get.mockRejectedValueOnce(unavailable()).mockResolvedValueOnce(journey('PAYMENT_REQUESTED', [closed, bill]));
  submit(form).click();
  await flushPromises();
  expect(get.mock.calls).toEqual([[base]]);
  expect(actionable(submit(form))).toBe(false);
  await check();
  expect(post.mock.calls).toEqual([[base + '/cases/' + complaint.id, { result: 'CLOSED', note }]]);
  expect(get.mock.calls).toEqual([[base], [base]]);
  expect(byId('cases').textContent).toContain(note);
  expect(resolution(false)).toBeUndefined();
  const fields = resolution(true).elements;
  expect(fields.result.value).toBe(correction.result);
  expect(fields.amount.value).toBe(correction.amount);
  expect(fields.note.value).toBe(correction.note);
  expect(fields.password.value).toBe('');
});

test('更正账单提交数字原金额和新金额，回执丢失后清除密码并核对最新处理结果', async () => {
  const { post, get, confirm, onUpdate } = setup('ADMIN', journey('FINISHED', [bill]));
  const form = resolution(true);
  const values = { result: 'CORRECTED', note: '已核实等待时间', amount: '28.45', password: 'test-only' };
  fill(form, values);
  post.mockRejectedValueOnce(unavailable());
  const corrected = {
    ...bill,
    state: 'CORRECTED',
    resolution: values.note,
    previous_amount: 35.6,
    revised_amount: 28.45,
  };
  const latest = journey('FINISHED', [corrected]);
  latest.order.amount = corrected.revised_amount;
  get.mockResolvedValueOnce(latest);
  submit(form).click();
  await flushPromises();
  expect(confirm).toHaveBeenCalledOnce();
  expect(form.elements.password.value).toBe('');
  expect(form.elements.note.value).toBe(values.note);
  expect(actionable(submit(form))).toBe(false);
  expect(get).not.toHaveBeenCalled();
  await check();
  expect(post.mock.calls).toEqual([[base + '/cases/' + bill.id, { ...values, amount: 28.45, expectedAmount: 35.6 }]]);
  expect(get.mock.calls).toEqual([[base]]);
  expect(onUpdate).toHaveBeenCalled();
  expect(byId('cases').textContent).toContain(values.note);
  expect(byId('cases').querySelector('form')).toBeNull();
});
