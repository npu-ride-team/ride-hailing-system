import { fareRows, tripRows } from './financeFiles.js'

// Draw local CJK glyphs into a high-resolution A4 page. No remote fonts or
// rendering service receives any route or payment information.
export async function itinerary(explanation) {
  const { PDFDocument, PageSizes } = await import('pdf-lib')
  const pdf = await PDFDocument.create()
  const page = pdf.addPage(PageSizes.A4)
  const { width, height } = page.getSize()
  const sheet = document.createElement('canvas')
  sheet.width = Math.ceil(width * 3)
  sheet.height = Math.ceil(height * 3)
  const ctx = sheet.getContext('2d')
  if (!ctx) throw new Error('浏览器无法生成 PDF，请下载账单 CSV')
  ctx.scale(3, 3)
  const deep = '#103f40',
    ink = '#183438',
    muted = '#4c6667',
    pale = '#edf4f3'
  function box(x, y, w, h, color) {
    ctx.fillStyle = color
    ctx.fillRect(x, y, w, h)
  }
  function text(
    value,
    x,
    y,
    size,
    color = ink,
    align = 'left',
    bold = false,
    limit = width - 80,
  ) {
    ctx.font = (bold ? 'bold ' : '') + size + 'px "Microsoft YaHei", system-ui, sans-serif'
    ctx.fillStyle = color
    ctx.textAlign = align
    ctx.fillText(String(value ?? '—'), x, y, limit)
  }
  box(0, 0, width + 1, height + 1, '#fff')
  box(0, 0, width + 1, 117, deep)
  text('网约车  /  乘客服务', 40, 37, 11, '#c9e1d8')
  text('电子行程单', 40, 83, 26, '#fff', 'left', true)
  text('结算车费（元）', width - 40, 44, 11, '#c9e1d8', 'right')
  text(
    (explanation.bill.amountFen / 100).toFixed(2),
    width - 40,
    83,
    24,
    '#fff',
    'right',
    true,
  )
  tripRows(explanation).forEach(([label, value], i) => {
    const y = 151 + 31 * i
    text(label, 40, y, 11, muted)
    text(value, width - 40, y, 11, ink, 'right', false, width - 190)
    box(40, y + 10, width - 80, 0.5, '#dbe4e2')
  })
  text('费用明细', 40, 421, 16, deep, 'left', true)
  const fees = fareRows(explanation)
  fees.forEach((row, i) => {
    const y = 459 + i * 36
    const emphasis = i === 0 || i === fees.length - 1
    if (emphasis) box(40, y - 23, width - 80, 34, pale)
    row.forEach((value, j) =>
      text(
        typeof value === 'number' ? value.toFixed(2) : value,
        [51, 260, 400, width - 51][j],
        y,
        12,
        ink,
        j ? 'right' : 'left',
        emphasis,
      ),
    )
  })
  text('本单列示结算车费。支付和退款以交易记录为准。', 40, 739, 11, muted)
  text('仅供课程演示，不能作为发票或收款凭证', 40, 763, 11, muted)
  const image = await pdf.embedPng(sheet.toDataURL('image/png'))
  page.drawImage(image, { x: 0, y: 0, width, height })
  pdf.setTitle('网约车电子行程单')
  return new Blob([await pdf.save()], { type: 'application/pdf' })
}
