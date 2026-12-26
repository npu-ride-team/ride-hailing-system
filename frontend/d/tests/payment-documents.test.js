import { afterEach, expect, test, vi } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { createClient } from '../src/api.js';
import PaymentPanel from '../src/components/PaymentPanel.vue';
import RefundPanel from '../src/components/RefundPanel.vue';

afterEach(() => {
  sessionStorage.clear();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const payment = {
  id: 'pay-1',
  orderId: 1,
  billId: 'bill-1',
  amountFen: 2000,
  status: 'SUCCESS',
  channel: 'WECHAT',
  originalAttempt: 1,
};
const payer = () => createClient('token', 'PASSENGER:1');
const button = (view, label) => view.findAll('button').find((b) => b.text() === label);
async function paymentPanel(client) {
  const view = mount(PaymentPanel, { props: { client, orderId: '1' } });
  await flushPromises();
  return view;
}
async function submit(view) {
  await view.get('form').trigger('submit');
  await flushPromises();
}

test('支付超时后自动查询，刷新标签页仍核对原单，凭证取自成功入账记录', async () => {
  const timeout = vi
    .spyOn(AbortSignal, 'timeout')
    .mockReturnValueOnce(new AbortController().signal)
    .mockReturnValueOnce(AbortSignal.abort(new DOMException('超时', 'TimeoutError')));
  const fetch = vi.fn(async (path, request) => {
    if (request.signal?.aborted) throw request.signal.reason;
    if (path.endsWith('/receipt')) return Response.json({ ...payment, paidAt: '2026-12-12T16:30:00Z' });
    return Response.json(path.includes('?requestKey=') ? [payment] : []);
  });
  vi.stubGlobal('fetch', fetch);
  const view = await paymentPanel(payer());
  await submit(view);
  expect(timeout).toHaveBeenCalledWith(15000);
  const key = JSON.parse(fetch.mock.calls[1][1].body).requestKey;
  expect(fetch.mock.calls[2][0]).toContain('/payment-attempts?requestKey=' + key);
  expect(view.text()).toContain('订单已支付');
  expect(button(view, '确认支付').element.disabled).toBe(true);
  await submit(view);
  view.unmount();
  const client = payer();
  expect(client.lastPaymentOrder()).toBe('1');
  expect(createClient('other', 'PASSENGER:2').lastPaymentOrder()).toBeNull();
  const restored = await paymentPanel(client);
  expect(fetch.mock.calls[3][0]).toBe(fetch.mock.calls[2][0]);
  expect(fetch.mock.calls.filter(([, options]) => options.method === 'POST')).toHaveLength(1);
  await button(restored, '查看支付凭证').trigger('click');
  await flushPromises();
  expect(restored.text()).toContain('bill-1');
  expect(restored.text()).toContain('下载支付凭证 CSV');
});

test('查询失败时禁付，空结果不能沿用其他失败记录解锁新键，原参数可重试', async () => {
  const client = payer();
  client.finance = vi
    .fn()
    .mockResolvedValueOnce([])
    .mockRejectedValueOnce(new Error('连接超时'))
    .mockRejectedValueOnce(new Error('查询失败'))
    .mockResolvedValueOnce([{ ...payment, status: 'FAILED', originalAttempt: 0 }])
    .mockResolvedValueOnce(payment);
  const view = await paymentPanel(client);
  await view.get('select').setValue('ALIPAY');
  await submit(view);
  expect(view.text()).toContain('查询失败');
  expect(button(view, '确认支付').element.disabled).toBe(true);
  await button(view, '查询支付记录').trigger('click');
  await flushPromises();
  expect(view.text()).not.toContain('失败后开始新支付');
  expect(view.get('select').element.disabled).toBe(true);
  expect(button(view, '重试原支付').element.disabled).toBe(false);
  await submit(view);
  const posts = client.finance.mock.calls.filter(([, method]) => method === 'POST');
  expect(posts[1][2]).toEqual(posts[0][2]);
  expect(posts[1][2].channel).toBe('ALIPAY');
});

test('待核实阻止重复提交，只有明确失败才可以换新键', async () => {
  const client = payer();
  client.finance = vi
    .fn()
    .mockResolvedValueOnce([])
    .mockResolvedValueOnce({ ...payment, status: 'UNKNOWN' })
    .mockResolvedValueOnce([{ ...payment, status: 'FAILED' }])
    .mockResolvedValueOnce(payment);
  const view = await paymentPanel(client);
  await view.findAll('select')[1].setValue('UNKNOWN');
  await submit(view);
  await submit(view);
  expect(client.finance).toHaveBeenCalledTimes(2);
  expect(view.text()).not.toContain('查看支付凭证');
  await button(view, '查询支付记录').trigger('click');
  await flushPromises();
  expect(view.text()).not.toContain('查看支付凭证');
  await button(view, '失败后开始新支付').trigger('click');
  await submit(view);
  expect(client.finance.mock.calls[1][2].requestKey).not.toBe(client.finance.mock.calls[3][2].requestKey);
});

test('切单忽略延迟结果，其他设备已支付也锁定当前订单', async () => {
  let complete;
  const client = payer();
  client.finance = vi
    .fn()
    .mockResolvedValueOnce([])
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    )
    .mockResolvedValueOnce([{ ...payment, id: 'other', orderId: 2, originalAttempt: 0 }]);
  const view = await paymentPanel(client);
  await submit(view);
  await view.setProps({ orderId: '2' });
  await flushPromises();
  complete(payment);
  await flushPromises();
  expect(view.text()).not.toContain('pay-1');
  expect(view.text()).toContain('other');
  expect(button(view, '确认支付').element.disabled).toBe(true);
  expect(view.emitted('submitted')).toBeUndefined();
});

test('余额不足且查单为空时可以更换支付渠道', async () => {
  const client = payer();
  client.finance = vi
    .fn()
    .mockResolvedValueOnce([])
    .mockRejectedValueOnce(Object.assign(new Error('余额不足'), { status: 409 }))
    .mockResolvedValueOnce([]);
  const view = await paymentPanel(client);
  await view.get('select').setValue('BALANCE');
  await submit(view);
  expect(view.text()).toContain('余额不足');
  expect(view.get('select').element.disabled).toBe(false);
});

test('退款申请不能超过服务端剩余额度，切单后旧查询不得覆盖', async () => {
  let complete;
  const client = createClient('token', 'ADMIN:1');
  client.finance = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    )
    .mockResolvedValueOnce({
      paidFen: 2000,
      refundedFen: 100,
      processingFen: 300,
      remainingFen: 1600,
    });
  const view = mount(RefundPanel, { props: { client, orderId: 1 } });
  await view.setProps({ orderId: 2 });
  await flushPromises();
  complete({
    paidFen: 3000,
    refundedFen: 0,
    processingFen: 0,
    remainingFen: 3000,
  });
  await flushPromises();
  expect(view.findAll('strong').map((s) => s.text())).toEqual(['¥20.00', '¥1.00', '¥3.00', '¥16.00']);
  await view.get('input').setValue('16.01');
  expect(button(view, '提交退款申请').element.disabled).toBe(true);
  expect(view.text()).toContain('超过剩余可退金额');
  await view.get('input').setValue('16');
  expect(button(view, '提交退款申请').element.disabled).toBe(false);
});

test('退款占用额度后锁定已提交申请，新退款需主动开始', async () => {
  const client = createClient('token', 'ADMIN:1');
  client.finance = vi
    .fn()
    .mockResolvedValueOnce({
      paidFen: 2000,
      refundedFen: 0,
      processingFen: 0,
      remainingFen: 2000,
    })
    .mockResolvedValueOnce({ id: 'r1', status: 'PROCESSING', amountFen: 1900 })
    .mockResolvedValueOnce({
      paidFen: 2000,
      refundedFen: 0,
      processingFen: 1900,
      remainingFen: 100,
    });
  const view = mount(RefundPanel, { props: { client, orderId: 1 } });
  await flushPromises();
  const [amount, reason, password] = view.findAll('input');
  await amount.setValue('19');
  await reason.setValue('部分退款');
  await password.setValue('unit-test');
  await submit(view);
  expect(view.text()).toContain('¥1.00');
  expect(view.text()).not.toContain('超过剩余可退金额');
  expect(button(view, '提交退款申请').element.disabled).toBe(true);
  expect(password.element.disabled).toBe(false);
  await button(view, '开始另一笔退款').trigger('click');
  expect(amount.element.value).toBe('');
  expect(button(view, '提交退款申请').element.disabled).toBe(false);
});
