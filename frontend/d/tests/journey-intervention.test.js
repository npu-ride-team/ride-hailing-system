import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (file) => readFileSync(resolve('../../backend/src/main/resources/static', file), 'utf8');
const byId = (id) => document.getElementById(id);
const failure = (status) => Object.assign(Error('请重新核对'), { status });
const finished = {
  order: { id: 42, version: 5, status: 'PAYMENT_REQUESTED', bill_id: 'b1', amount: 12.5 },
  events: [{ action: 'interrupt' }],
};
function setup(overrides = {}) {
  const page = new DOMParser().parseFromString(read('journey.html'), 'text/html');
  document.body.replaceChildren(...page.body.children);
  const order = { id: 42, status: 'IN_PROGRESS', version: 3, quote_id: 'q1', ...overrides };
  const ui = { api: vi.fn(), money: (n) => '¥' + n.toFixed(2) };
  const onUpdate = vi.fn();
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const start = new Function('desk', 'ui', read('journey-intervention.js') + '\nreturn startJourneyIntervention;')(
    { byId },
    ui,
  );
  const controller = start({ id: '42', order, states: { PAYMENT_REQUESTED: '待支付', PAID: '已支付' }, onUpdate });
  const submit = byId('stop').querySelector('button');
  const reason = byId('stopReason');
  const edit = (text) => {
    reason.value = text;
    reason.dispatchEvent(new Event('input'));
  };
  edit('  已核实车辆故障  ');
  return {
    api: ui.api,
    onUpdate,
    controller,
    confirm,
    edit,
    reason,
    submit,
    recover: byId('recoverBill'),
    check: byId('interventionCheck'),
    message: byId('interventionStatus'),
  };
}
afterEach(() => {
  vi.restoreAllMocks();
  document.body.replaceChildren();
});

test('空白原因、取消确认与不适用订单不提交', () => {
  const { submit, edit, confirm, api, reason } = setup();
  edit('  ');
  submit.click();
  expect(reason.validity.customError).toBe(true);
  expect(confirm).not.toHaveBeenCalled();
  confirm.mockReturnValue(false);
  edit('车辆故障');
  submit.click();
  expect(confirm).toHaveBeenCalledWith(expect.stringContaining('订单 #42'));
  expect(api).not.toHaveBeenCalled();
  expect(setup({ status: 'FINISHED', bill_id: 'b1' }).controller).toBeUndefined();
  expect(byId('stopPanel').hidden).toBe(true);
});

test('中止成功后用同单详情更新实际金额和状态，未提交的处理意见仍在', async () => {
  const { api, submit, reason, check, onUpdate, message } = setup();
  const other = document.createElement('textarea');
  other.value = '待确认的意见';
  byId('cases').append(other);
  api.mockResolvedValueOnce({ finished: true }).mockResolvedValueOnce(finished);
  submit.click();
  expect(reason.disabled).toBe(true);
  submit.click();
  await flushPromises();
  expect(api.mock.calls).toEqual([
    ['/journeys/42/interrupt', 'POST', { version: 3, reason: '已核实车辆故障' }],
    ['/journeys/42'],
  ]);
  expect(onUpdate).toHaveBeenCalledWith(finished);
  expect(other.value).toBe('待确认的意见');
  expect(other.isConnected).toBe(true);
  expect(message.textContent).toContain('¥12.50');
  expect(message.textContent).toContain('待支付');
  expect(check.hidden).toBe(true);
  expect(submit.disabled).toBe(true);
});

test('回执丢失及详情读取失败时阻止重复中止，计费轮询结束仍可只读核对', async () => {
  const { api, submit, check, reason, controller, onUpdate } = setup();
  api
    .mockRejectedValueOnce(failure(503))
    .mockRejectedValueOnce(failure(502))
    .mockResolvedValueOnce({ ...finished, order: { ...finished.order, id: 999 } })
    .mockResolvedValueOnce(finished);
  submit.click();
  await flushPromises();
  controller.ended();
  for (let i = 0; i < 2; i++) {
    check.click();
    check.click();
    await flushPromises();
    expect(check.hidden).toBe(false);
    expect(submit.disabled).toBe(true);
    expect(reason.value.trim()).toBe('已核实车辆故障');
    expect(onUpdate).not.toHaveBeenCalled();
    byId('stop').dispatchEvent(new Event('submit', { cancelable: true }));
  }
  check.click();
  await flushPromises();
  expect(api.mock.calls.slice(1)).toEqual(Array(3).fill(['/journeys/42']));
  expect(onUpdate).toHaveBeenCalledOnce();
});

test('旧版本冲突先读新版本，需重新确认才可提交', async () => {
  const { api, submit, check, reason, confirm } = setup();
  api
    .mockRejectedValueOnce(failure(409))
    .mockResolvedValueOnce({ order: { id: 42, status: 'IN_PROGRESS', version: 8 }, events: [] })
    .mockRejectedValueOnce(failure(400));
  submit.click();
  await flushPromises();
  expect(submit.disabled).toBe(true);
  check.click();
  await flushPromises();
  expect(reason.disabled).toBe(false);
  expect(api).toHaveBeenCalledTimes(2);
  submit.click();
  await flushPromises();
  expect(confirm).toHaveBeenCalledTimes(2);
  expect(api).toHaveBeenLastCalledWith('/journeys/42/interrupt', 'POST', { version: 8, reason: '已核实车辆故障' });
  expect(reason.disabled).toBe(false);
});

test('收到成功回执后旧详情不得解锁写入，另一人正常结束不能归因为本人中止', async () => {
  const { api, submit, check, message } = setup();
  api
    .mockResolvedValueOnce({ finished: true })
    .mockResolvedValueOnce({ order: { id: 42, status: 'IN_PROGRESS', version: 3 }, events: [] })
    .mockResolvedValueOnce({ ...finished, events: [{ action: 'finish' }] });
  submit.click();
  await flushPromises();
  expect(submit.disabled).toBe(true);
  expect(check.hidden).toBe(false);
  check.click();
  await flushPromises();
  expect(message.textContent).toContain('未查到提前结束记录');
});

test('历史账单恢复后以当前账单为准，不采用计量原值，绝不自动发起收款', async () => {
  const { api, recover, submit, check, message } = setup({ status: 'FINISHED' });
  api
    .mockResolvedValueOnce({ endedAt: 5, amount: 50 })
    .mockResolvedValueOnce({ order: { id: 42, status: 'FINISHED' }, events: [] })
    .mockResolvedValueOnce({
      ...finished,
      order: { ...finished.order, status: 'FINISHED' },
      events: [{ action: 'meter-recovered' }],
    });
  expect(byId('stop').hidden).toBe(true);
  submit.click();
  recover.click();
  await flushPromises();
  expect(recover.disabled).toBe(true);
  check.click();
  await flushPromises();
  expect(api.mock.calls).toEqual([['/orders/42/meter/recover', 'POST'], ['/journeys/42'], ['/journeys/42']]);
  expect(message.textContent).toContain('¥12.50');
  expect(message.textContent).toContain('等待司机发起收款');
  expect(recover.hidden).toBe(true);
});

test('无报价旧单不承诺自动收款', async () => {
  const { api, submit, message, confirm } = setup({ quote_id: null });
  api
    .mockResolvedValueOnce({ finished: true })
    .mockResolvedValueOnce({ order: { id: 42, status: 'FINISHED' }, events: [{ action: 'interrupt' }] });
  submit.click();
  await flushPromises();
  expect(confirm).toHaveBeenCalledWith(expect.stringContaining('不会自动发起收款'));
  expect(message.textContent).toContain('未自动发起收款');
});
