# D 模块技术增强

应用范围为 D 的独立计价服务、资金服务和 Vue 工作台。金额以分记账，演示使用模拟支付。

## 第 44–53 项和第 111 项

| 编号与应用 | 技术和解决的问题 | 代码位置 | 参考 |
| --- | --- | --- | --- |
| 44 乘客支付恢复 | 保存原请求号。响应丢失或刷新后先查询，成功或待核实的订单阻止再次付款 | [支付面板](../frontend/d/src/components/PaymentPanel.vue) · [查询接口][documents] | [Stripe 幂等请求](https://docs.stripe.com/api/idempotent_requests) |
| 45 报价失效 | 城市、车型、路线一变就清空报价，用请求序号忽略迟到的结果 | [乘客页][passenger] | [Vue 侦听器](https://vuejs.org/guide/essentials/watchers.html) |
| 46 报价倒计时 | 按服务端到期时间计算剩余秒数，切回页面时校准，到期可一键重报 | [乘客页][passenger] · [费用明细](../frontend/d/src/components/FareDetails.vue) | [MDN 页面可见性](https://developer.mozilla.org/en-US/docs/Web/API/Page_Visibility_API) |
| 47 支付与退款补查 | 补查和签名回调共用核验。类型、单号、订单、渠道、金额须吻合，余额不走外部渠道 | [补查](../services/payment/src/main/java/cn/npu/payment/ChannelFollowup.java) · [事务](../services/payment/src/main/java/cn/npu/payment/Funds.java) | [Stripe 回调与重复事件](https://docs.stripe.com/webhooks) |
| 48 司机流水 | 按北京时间和类型筛选，以时间和编号作游标，避免同毫秒漏行 | [司机页](../frontend/d/src/Driver.vue) · [查询][history] | [MySQL 分页][limit] |
| 49 提现审核 | 默认待审核，按状态或单号查历史。审核与打款分别计时，默认 30 分钟提醒 | [提现列表](../frontend/d/src/components/WithdrawalList.vue) · [查询][history] | [MySQL 组合索引](https://dev.mysql.com/doc/refman/8.0/en/multiple-column-indexes.html) |
| 50 模拟渠道 | SQLite 事务和唯一键保存回执。重启时同号重放原结果，参数改变则拒绝 | [渠道账本](../deploy/d-services/channel_book.py) · [重启测试](../services/payment/test-funds-integrity.py) | [SQLite 事务](https://www.sqlite.org/lang_transaction.html) |
| 51 管理员退款 | 实付扣除已退和在途金额得到剩余额度，提交时在订单锁内复核 | [退款面板](../frontend/d/src/components/RefundPanel.vue) · [额度][documents] | [Stripe 部分退款](https://docs.stripe.com/refunds) |
| 52 乘客凭证 | 仅付款人可查成功支付，按实际入账时间生成模拟交易凭证并下载 CSV | [凭证](../frontend/d/src/components/PaymentReceipt.vue) · [接口][documents] | [Stripe 收据](https://docs.stripe.com/receipts) |
| 53 城市与价格 | 按名称或编码搜索城市，管理员分页查看规则快照、跨页比较费率与时段 | [城市搜索](../services/pricing/src/main/java/cn/npu/pricing/CityRegistry.java) · [版本查询](../services/pricing/src/main/java/cn/npu/pricing/PricePolicies.java) · [对比](../frontend/d/src/components/RuleHistory.vue) | [MySQL 分页][limit] |
| 111 依赖复核 | 保留 Java 17，两个独立服务迁移至 Spring Boot 4.1.3、Jackson 3。限定前端测试工具的间接依赖版本，校验清单新鲜度 | [计价](../services/pricing/pom.xml) · [资金](../services/payment/pom.xml) · [前端](../frontend/d/package.json) · [复查](../deploy/d-services/check-osv.py) | [Spring Boot 迁移](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide) · [OSV](https://google.github.io/osv.dev/post-v1-querybatch/) · [npm overrides](https://docs.npmjs.com/cli/v11/configuring-npm/package-json/#overrides) |

[passenger]: ../frontend/d/src/Passenger.vue
[documents]: ../services/payment/src/main/java/cn/npu/payment/PaymentDocuments.java
[history]: ../services/payment/src/main/java/cn/npu/payment/WalletHistory.java
[limit]: https://dev.mysql.com/doc/refman/8.0/en/limit-optimization.html

**独立复验（2026-12-13）**　[浏览器测试](../frontend/d/tests/browser-demo.mjs)模拟 20 元支付成功后丢失响应，只提交一次。退款 3 元后可退 17 元，司机余额 17 元。临时 MySQL 中打款响应丢失，渠道和资金服务重启后只结算一次。使用本地替身，未与 A/B/C 联调。

**依赖复查**　计价和资金各从 17 个组件匹配公告降至 0，前端完整审计从 5 项降至 0。范围和命令见[质量记录](./testing/d-quality.md)。

## 第 8–43 项实现与复验索引

各行链接列出技术依据、代码位置、复验命令与限制。2026-12-13 使用本机独立数据库和 A/B/C 接口替身，未进行跨组联调。团队默认应用保留原有入口。

| 编号 | 实现与入口 | 本次验证 |
| --- | --- | --- |
| [8–15 分布式服务](./testing/d-distributed.md) | 可选实验环境中的服务发现、异步通知、消费去重、缓存限流、任务调度和接口契约 | 侧车 7 项、契约 4 项通过。临时 MySQL 上两个资金实例竞争同一任务时只执行一次。Redis 限流使用模拟服务测试 |
| [16–19 监控与告警](./testing/d-observability.md) | 服务指标、Grafana 看板、异常支付告警、脱敏日志 | 5 条看板指标查询通过。模拟 3 笔失败触发本地告警。Loki 仅返回 2 条脱敏样例 |
| [20–22 压测与故障恢复](./testing/d-resilience.md) | Testcontainers 环境、k6 报价支付提现、超时和故障注入 | 8 个虚拟用户、144 次请求通过，账务无差异。网络延迟、数据库拒写和资金进程中断均有恢复记录 |
| [23–27 测试与依赖](./testing/d-quality.md) | 覆盖率、架构边界、属性测试、变异测试、软件物料清单与公告核查 | 第 111 项升级后，计价 32 项、资金 54 项质量测试通过，计价核心捕获 10/10 个变异 |
| [28–33 账单与资金分析](./testing/d-assistant.md) | 乘客账单助手、管理员异常分析、测试生成与评测 | 14 个固定问答样例通过，11 个计费回答均引用原规则。自动生成的 2,035 组输入通过独立算式校验 |
| [34–38 计价策略](./testing/d-price-policy.md) | 管理端「城市与计价」可试算、审批、定时发布及撤回夜间与节假日方案 | 试算和发布后报价均为 21 元，撤回后新报价恢复 15 元，原订单保留原费率 |
| [39–43 财务与单据](./testing/d-finance-plus.md) | 管理端报表与异常处理、乘客账单和行程单、司机提现进度 | 前端 23 项测试通过。浏览器验证图表、Excel、CSV、PDF 以及提现驳回后余额恢复。[查看截图](../frontend/d/evidence/finance-dashboard.png) |

**验证范围**　Nacos、RocketMQ、真实 Redis、XXL-JOB 调度中心与 Testcontainers 未在本机组成容器环境。Grafana 页面渲染和可选 Ollama 模型尚未实测。默认账单助手使用本地分类和按原单检索的费用事实，资金提示只供人工复核。夜间与节假日加价须显式发布演示方案才生效。

## 资金系统第一轮增强

| 技术 | 应用与解决的问题 | 代码位置 | 设计参考 |
| --- | --- | --- | --- |
| 逐笔对账 | 按账户、流水种类和业务单号核对单据、流水、冻结与分录。两笔收入分别多记和少记 1 元时，仍能定位两笔差异 | [核对逻辑](../services/payment/src/main/java/cn/npu/payment/ItemReconciliation.java) · [管理页](../frontend/d/src/components/FinanceReview.vue) | [Stripe 余额明细与对账](https://docs.stripe.com/reports/balance) |
| 复式记账 | 每条分录用同一笔正金额登记借方和贷方，可按业务单号追查资金去向 | [过账](../services/payment/src/main/java/cn/npu/payment/Ledger.java) · [表结构](../services/payment/src/main/resources/db/migration/V6__ledger.sql) | [TigerBeetle 账户建模](https://docs.tigerbeetle.com/coding/data-modeling/) |
| 冻结与解冻 | 余额支付待确认、退款或提现时先冻结，成功扣除、失败释放。司机能看到可用、冻结及其中的提现金额 | [钱包](../services/payment/src/main/java/cn/npu/payment/Store.java) · [司机页](../frontend/d/src/Driver.vue) | [两阶段转账](https://docs.tigerbeetle.com/coding/two-phase-transfers/) |
| 状态机 | 约束支付、退款和提现的状态变化。重复确认返回原结果，冲突终态返回 409 | [状态规则](../services/payment/src/main/java/cn/npu/payment/FundFlow.java) · [支付与退款](../services/payment/src/main/java/cn/npu/payment/Funds.java) | [Stripe 支付生命周期](https://docs.stripe.com/payments/paymentintents/lifecycle) |
| Saga 补偿 | 提现审核通过后异步打款。明确失败退回冻结款，回执丢失时按原单号重试，重启可接续 | [打款任务](../services/payment/src/main/java/cn/npu/payment/PayoutSaga.java) · [模拟渠道](../deploy/d-services/demo_peer.py) | [AWS Saga 编排](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html) |
| 资金审计 | 管理员按单号查看操作者、来源、时间、金额和变更前后状态。审计与业务同事务提交 | [记录](../services/payment/src/main/java/cn/npu/payment/FundFlow.java) · [查询](../services/payment/src/main/java/cn/npu/payment/FinanceApi.java) | [OWASP 日志指南](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html) |
| 模拟回调验签 | HMAC-SHA256 保护时间戳、事件号和原始报文，校验 5 分钟时间窗、渠道及原单金额，持久化去重 | [回调](../services/payment/src/main/java/cn/npu/payment/ChannelCallback.java) · [验签测试](../services/payment/src/test/java/cn/npu/payment/ChannelCallbackTest.java) | [Stripe Webhooks](https://docs.stripe.com/webhooks#preventing-replay-attacks) |

**独立实测**　2026-12-13 在本地 MySQL、两个 D 服务和接口替身上，模拟收入 20 元、退款 3 元，首次提现 5 元失败后退回，第二次提现 5 元丢失回执后重启，最终可用 12 元、冻结 0 元，余额与逐笔对账均无差异。[复验脚本](../services/payment/test-funds-integrity.py) · [运行与开关](../services/payment/README.md#资金核查和模拟渠道) · [管理端截图](../frontend/d/evidence/funds-review.png)

## 计价与服务可靠性

| 应用位置与问题 | 实现方式 | 主要改动 | 参考来源 |
| --- | --- | --- | --- |
| 管理员停城时，慢速占用查询让同城报价排队 | 短事务登记「停用核验中」，释放行锁后再查订单、司机和车辆。新报价和新订单预留及时返回 409。用核验编号和到期时间拦截旧回执，进程退出后自动恢复 | [核验流程](../services/pricing/src/main/java/cn/npu/pricing/CityRegistry.java) · [管理端](../frontend/d/src/Admin.vue) · [乘客端](../frontend/d/src/Passenger.vue) | [分工表 IF-03](./网约车系统需求分工与接口对接表.md) · [MySQL 锁定读](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking-reads.html) |
| 乘客查询实际账单时，需要知道车费为什么比预估多了 5 元 | 用账单绑定的原报价逐项对比。演示中，里程从 5 增至 7 公里，多 4 元；时长从 10 增至 20 分钟，多 1 元。乘客可查看原报价、测量记录和规则版本 | [差额接口](../services/pricing/src/main/java/cn/npu/pricing/FareExplanationApi.java) · [乘客费用对照表](../frontend/d/src/components/FareComparison.vue) | [滴滴公开定价问答，第 3 问](https://dpubstatic.udache.com/static/dpubimg/43f4120d-38d0-4cc1-be6b-4a3b68b131f0.pdf) |
| 路线依赖超时，大量预估请求可能挤占行程结算 | Resilience4j 为预估、实测各设独立熔断器和并发上限，默认分别允许 8、4 个并发请求。熔断时快速返回 503；恢复后试探放行。等待路线期间释放数据库资源 | [保护策略](../services/pricing/src/main/java/cn/npu/pricing/RouteProtection.java) · [路线调用](../services/pricing/src/main/java/cn/npu/pricing/Peers.java) | [Resilience4j 熔断器](https://resilience4j.readme.io/docs/circuitbreaker) · [并发隔离](https://resilience4j.readme.io/docs/bulkhead) |
| 支付或退款已记账，负责发通知的进程突然退出 | 两个实例通过数据库租约领取 Outbox 事件，在事务外发送。租约到期可接管，迟到响应按领取凭据校验；失败时随机退避，重投沿用原事件号供接收方去重 | [投递与重放](../services/payment/src/main/java/cn/npu/payment/Outbox.java) · [V5 迁移](../services/payment/src/main/resources/db/migration/V5__event_lease.sql) | [SQS 可见性超时机制](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html) · [退避与抖动](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/) |
| 一笔支付跨两个服务，单看一行日志难以判断时间花在哪 | 可选 OpenTelemetry Java Agent 自动关联支付端 HTTP 调用和计价端账单查询。Jaeger 显示同一条调用链及各段耗时。容器测试检查两端 span 的父子关系 | [追踪配置](../deploy/d-services/compose.tracing.yml) · [调用链验证](../deploy/d-services/trace_probe.py) | [OpenTelemetry Java Agent](https://opentelemetry.io/docs/zero-code/java/agent/) · [Jaeger 网约车演示 HotROD](https://www.jaegertracing.io/docs/2.23/getting-started/) |

### 停城实测

2026-12-13 在隔离的 MySQL 8.0.44 上，用 A/B/C 接口替身将西安占用查询延迟 2 秒，再返回 1 笔未完成订单。下表为单次 HTTP 耗时，两个版本均拒绝停城。[复验脚本](../services/pricing/test-city-stop.py) · [运行方法](../services/pricing/README.md#停用核验与并发)

| 版本 | 西安停城 | 西安新报价 | 上海新报价 |
| --- | --- | --- | --- |
| 修改前 `bc9df22` | 2,047 ms | 等待 2,031 ms 后出价 | 47 ms 出价 |
| 修改后 | 2,062 ms | 32 ms 提示正在核验，恢复后可重试 | 47 ms 出价 |

另测了重复操作、建单预留、查询超时、旧回执迟到、进程中断后重启及无占用停城。价格查询实验中，10 个城市各有 1,000 个规则版本，MySQL 逆序查联合索引，实际读取 1 行，单次约 0.5 ms。当前沿用索引，暂缓 Redis 缓存。[查询实验](../services/pricing/explain-mysql.py) · [MySQL 执行计划](https://dev.mysql.com/doc/refman/8.0/en/explain.html)

### 其他演示

**演示入口**　按 [D 运行手册](../deploy/d-services/README.md) 启动，乘客进入「实际账单」并查询已结算订单，可对照[实际页面截图](../frontend/d/evidence/fare-comparison.png)。查看调用链时，在原 Docker Compose 命令中追加 `-f deploy/d-services/compose.tracing.yml`，执行 `up -d --build --wait` 后打开 `http://127.0.0.1:16686`，选择 `payment-service`。本地演示可设置 `D_TRACE_SAMPLE_RATIO=1` 采集全部请求，默认抽样 10%，追踪数据保存在 Jaeger 内存中。

**故障复验**　构建两个服务后，在仓库根目录执行 `python services/payment/test-worker-failover.py`（需要本机 MySQL 8 工具）。该脚本使用临时库，在接收方已保存事件、回执尚未发出时终止持租约的 JVM，核对另一 JVM 接管后的投递和记账事实。升级或回退资金服务时先停止旧投递实例，再启动目标版本。
