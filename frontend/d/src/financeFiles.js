export function download(blob, filename) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  try {
    link.click()
  } finally {
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}

export function csv(rows) {
  const cell = (value) => {
    if (typeof value === 'number') return String(value)
    let text = String(value ?? '')
    // External identifiers are text, even when they resemble spreadsheet formulas.
    if (/^[\s\uFEFF]*[=+@\-＝＋＠－]/u.test(text)) text = "'" + text
    return '"' + text.replaceAll('"', '""') + '"'
  }
  return '\uFEFF' + rows.map((row) => row.map(cell).join(',')).join('\r\n') + '\r\n'
}

export function saveCsv(rows, filename) {
  download(new Blob([csv(rows)], { type: 'text/csv;charset=utf-8' }), filename + '.csv')
}

export function financeRows(days) {
  return [
    [
      '日期（上海）',
      '入账笔数',
      '成功退款笔数',
      '收入（元）',
      '退款（元）',
      '净收入（元）',
      '退款金额占比',
    ],
    ...days.map((day) => [
      day.date,
      day.paymentCount,
      day.refundCount,
      day.incomeFen / 100,
      day.refundedFen / 100,
      (day.incomeFen - day.refundedFen) / 100,
      refundRate(day),
    ]),
  ]
}

export function refundRate(day) {
  return day.incomeFen > 0 ? ((day.refundedFen * 100) / day.incomeFen).toFixed(2) + '%' : '—'
}

export async function saveWorkbook(days, filename) {
  const { default: writeExcelFile } = await import('write-excel-file/browser')
  const rows = financeRows(days)
  const data = rows.map((row, i) =>
    row.map((value, j) => {
      if (!i)
        return { value, fontWeight: 'bold', textColor: '#FFFFFF', backgroundColor: '#125451' }
      if (j === 6 && days[i - 1].incomeFen > 0)
        return { value: days[i - 1].refundedFen / days[i - 1].incomeFen, format: '0.00%' }
      return j >= 3 && j <= 5 ? { value, format: '0.00' } : value
    }),
  )
  const workbook = writeExcelFile(data, {
    sheet: '行程收入日报',
    columns: rows[0].map(() => ({ width: 20 })),
    stickyRowsCount: 1,
  })
  download(await workbook.toBlob(), filename + '.xlsx')
}

export function fareRows({ quote, bill }) {
  const base = (fare) => fare.baseFen - (fare.nightFen || 0) - (fare.holidayFen || 0)
  const charge = (label, get) => [
    label,
    get(quote) / 100,
    get(bill) / 100,
    (get(bill) - get(quote)) / 100,
  ]
  return [
    ['费用（元）', '预估', '结算', '差额'],
    charge('基础起步费', base),
    charge('夜间加价', (f) => f.nightFen || 0),
    charge('节假日加价', (f) => f.holidayFen || 0),
    charge('超里程费', (f) => f.distanceFen),
    charge('时长费', (f) => f.timeFen),
    ...(bill.adjustmentFen ? [charge('账单更正', (f) => f.adjustmentFen || 0)] : []),
    charge('合计', (f) => f.amountFen),
  ]
}

export function tripRows({ quote, bill }) {
  return [
    ['订单号', String(bill.orderId)],
    ['城市与车型', bill.cityCode + ' · ' + bill.vehicleType],
    ['行程里程与时长', bill.distanceMeters + ' 米 · ' + bill.durationSeconds + ' 秒'],
    ['路线编号', bill.routeId],
    ['行程测量', bill.measurementRef],
    ['计价版本', String(bill.ruleVersion)],
    ['报价单号', quote.id],
    ['结算单号', bill.id],
  ]
}
