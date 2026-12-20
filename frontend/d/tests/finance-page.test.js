import { afterEach, expect, test, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

// 一体化入口使用 Spring 静态财务页。此处只替换网络和公共表格，使用真实模板、表单与交互。
const html = readFileSync(resolve('../../backend/src/main/resources/static/finance.html'), 'utf8')
const get = (id) => document.getElementById(id)

function table(id, columns, rows) {
  const body = document.createElement('tbody')
  get(id).replaceChildren(body)
  for (const cells of rows) {
    const row = body.insertRow()
    for (const cell of cells) row.insertCell().textContent = cell
  }
}

async function open(role, handler) {
  document.documentElement.innerHTML = html
  const api = vi.fn(async (path, method, data) => {
    if (path === '/auth/me') return { role }
    if (path === '/finance/summary') return { income: 18, refunded: 0 }
    if (path.startsWith('/finance/ledger?')) return { items: [], total: 0, page: 1, size: 12 }
    if (path.startsWith('/finance/reports/daily?'))
      return [{ incomeFen: 1800, refundedFen: 300, paymentCount: 1 }]
    return handler(path, method, data)
  })
  const notice = vi.fn()
  vi.stubGlobal('ui', {
    api, notice, requestKey: () => 'req', token: 'test', mode: Promise.resolve(true),
    identity: vi.fn(), date: (s) => String(s), table, money: (n) => '¥' + Number(n).toFixed(2),
  })
  await import('../../../backend/src/main/resources/static/finance.js')
  await vi.waitFor(() => expect(get('withdrawalPages').textContent).toContain('共'))
  return { api, notice }
}

afterEach(() => {
  document.body.replaceChildren()
  vi.unstubAllGlobals()
  vi.resetModules()
})

test('管理员在待处理对账行核对退款，提现驳回要求填写意见', async () => {
  const { api } = await open('ADMIN', (path) => {
    if (path.startsWith('/finance/reconciliation?')) {
      return { page: 1, total: 1, size: 12, items: [{
        kind: 'REFUND', ref_id: 'refund-5', order_id: 5, status: 'PENDING',
        amount: 3, issue: '退款待处理', note: '请核对冻结',
      }] }
    }
    if (path.startsWith('/finance/withdrawals?')) {
      return { page: 1, total: 1, size: 12, items: [{
        id: 'withdrawal-1', status: 'PENDING', owner_id: 15, amount: 18, expected_at: '预计时间',
      }] }
    }
    throw Error(path)
  })
  expect(get('ledgerPanel').hidden).toBe(true)
  expect(get('balance').textContent).toContain('¥15.00')
  expect(get('reconcileRows').textContent).toContain('退款待处理')
  expect(api.mock.calls.some(([url]) => url.includes('withdrawals?status=PENDING'))).toBe(true)
  for (const [id, source, expected] of [
    ['reviewForm', 'withdrawalList', 'withdrawal-1'],
    ['refundReview', 'reconcileRows', 'refund-5'],
  ]) {
    const form = get(id)
    form.scrollIntoView = vi.fn()
    get(source).querySelector('button').click()
    expect(form.elements.id.value).toBe(expected)
    form.elements.approved.value = '拒绝'
    form.elements.approved.dispatchEvent(new Event('change'))
    expect(form.elements.reason.required).toBe(true)
  }
})

test('司机页预留待退款余额，能翻页查看驳回时间与原因', async () => {
  await open('DRIVER', (path) => {
    if (path === '/finance/wallet')
      return { balance: 18, withdrawable: 15, pending_refunds: 3, today_income: 18, today_refunds: 0, today_net: 18 }
    if (path === '/finance/payout-account') return { accountLabel: '教学账户' }
    if (path.startsWith('/finance/withdrawals?')) {
      const page = Number(new URL(path, location.origin).searchParams.get('page'))
      return { page, total: 13, size: 12, items: [{
        id: 'W' + page, status: 'REJECTED', owner_id: 15, amount: 2,
        reviewed_at: '2026-12-20', reason: '复核原因' + page,
      }] }
    }
    throw Error(path)
  })
  expect(get('balance').textContent).toContain('可提现余额¥15.00')
  expect(get('reconciliation').hidden).toBe(true)
  expect(get('withdrawalList').textContent).toContain('复核原因1')
  get('withdrawalPages').querySelector('button:last-child').click()
  await vi.waitFor(() => expect(get('withdrawalList').textContent).toContain('复核原因2'))
})
