# D 资金报表、行程单与异常处理

在 D 独立工作台使用模拟支付和本地身份、订单、路线替身。三个新增只读接口见 [FinanceReportsApi](../../services/payment/src/main/java/cn/npu/payment/FinanceReportsApi.java)，下表路径以 `/api/finance` 为前缀。

| 编号 | 入口与技术 | 解决的问题、口径及代码位置 | 参考来源 |
| --- | --- | --- | --- |
| 39 | 管理端「财务报表」 · ECharts | [收入趋势](../../frontend/d/src/components/FinanceTrend.vue)按上海自然日展示到账、成功退款和净收入。`GET /reports/daily?days=7&end=2026-12-13` 支持 1 至 31 天。退款金额占比按同期成功退款金额除以收入，跨日可超过 100%，零收入留空 | [ECharts 按需加载](https://echarts.apache.org/handbook/en/basics/import/) · [Stripe 余额报告](https://docs.stripe.com/reports/balance) |
| 40 | 管理端 Excel、CSV · 乘客账单 CSV | [报表](../../frontend/d/src/components/FinanceDashboard.vue)与[导出](../../frontend/d/src/financeFiles.js)共用同一查询结果。金额以分汇总后转元，Excel 保留数值单元格，CSV 转义公式前缀、引号和换行 | [write-excel-file](https://github.com/catamphetamine/write-excel-file) · [RFC 4180](https://datatracker.ietf.org/doc/html/rfc4180) |
| 41 | 乘客「实际账单」 · pdf-lib | [电子行程单](../../frontend/d/src/itinerary.js)从本人可见的结算单生成 A4 PDF。展示路线编号、测量依据、计价版本和费用明细。中文用本地画布排版，可复制文本另见 CSV。结算金额不代表已付款 | [pdf-lib PDFDocument](https://pdf-lib.js.org/docs/api/classes/pdfdocument) |
| 42 | 司机「提现记录」 · 审计时间线 | [提现进度](../../frontend/d/src/components/WithdrawalProgress.vue)通过 `GET /withdrawals/{id}/timeline` 展示本人申请、审核和打款状态。旧单缺少轨迹时明确提示，不补造时间 | [Stripe 打款进度](https://docs.stripe.com/payouts) |
| 43 | 管理端「异常处理」 · 逐笔对账与 Outbox | [处理中心](../../frontend/d/src/components/FinanceIncidents.vue)调用 `GET /incidents?orderId=41` 查询支付、退款及通知异常，在截取前 100 条前按订单过滤。重投沿用二次验证与原事件号，只重试通知。无订单关联的差异在留空查询时查看 | [Stripe 通知重试](https://docs.stripe.com/webhooks) |

## 独立复验

2026-12-13 独立实测中，以下 4 项后端、4 项前端测试通过。浏览器下载的 XLSX 包含工作表，PDF 为单页，两个 CSV 的结算金额与报表一致。[管理端实测截图](../../frontend/d/evidence/finance-dashboard.png)

- [后端用例](../../services/payment/src/test/java/cn/npu/payment/FinanceReportsTest.java)覆盖上海跨日、退款状态、报表权限、提现归属、异常筛选和通知重投不重复入账。
- [前端用例](../../frontend/d/tests/finance-plus.test.js)覆盖零收入、负差额、特殊字符、审核轨迹及重投确认。
- [浏览器脚本](../../frontend/d/tests/browser-demo.mjs)核对收入 20 元、退款 3 元、净收入 17 元、退款金额占比 15%，并验证图表、文件下载和提现驳回后的钱包。构建两个 D 服务和工作台后在仓库根执行 `python frontend/d/tests/browser_lab.py tmp/finance-browser`。
