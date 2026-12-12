# D 模块技术增强

应用范围为 D 的独立计价服务、资金服务和 Vue 工作台。金额以分记账，演示使用模拟支付。

| 应用位置与问题 | 实现方式 | 主要改动 | 参考来源 |
| --- | --- | --- | --- |
| 乘客查询实际账单时，需要知道车费为什么比预估多了 5 元 | 用账单绑定的原报价逐项对比。演示中，里程从 5 增至 7 公里，多 4 元；时长从 10 增至 20 分钟，多 1 元。乘客可查看原报价、测量记录和规则版本 | [差额接口](../services/pricing/src/main/java/cn/npu/pricing/FareExplanationApi.java) · [乘客费用对照表](../frontend/d/src/components/FareComparison.vue) | [滴滴公开定价问答，第 3 问](https://dpubstatic.udache.com/static/dpubimg/43f4120d-38d0-4cc1-be6b-4a3b68b131f0.pdf) |
| 路线依赖超时，大量预估请求可能挤占行程结算 | Resilience4j 为预估、实测各设独立熔断器和并发上限，默认分别允许 8、4 个并发请求。熔断时快速返回 503；恢复后试探放行。等待路线期间释放数据库资源 | [保护策略](../services/pricing/src/main/java/cn/npu/pricing/RouteProtection.java) · [路线调用](../services/pricing/src/main/java/cn/npu/pricing/Peers.java) | [Resilience4j 熔断器](https://resilience4j.readme.io/docs/circuitbreaker) · [并发隔离](https://resilience4j.readme.io/docs/bulkhead) |
| 支付或退款已记账，负责发通知的进程突然退出 | 两个实例通过数据库租约领取 Outbox 事件，在事务外发送。租约到期可接管，迟到响应按领取凭据校验；失败时随机退避，重投沿用原事件号供接收方去重 | [投递与重放](../services/payment/src/main/java/cn/npu/payment/Outbox.java) · [V5 迁移](../services/payment/src/main/resources/db/migration/V5__event_lease.sql) | [SQS 可见性超时机制](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html) · [退避与抖动](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/) |
| 一笔支付跨两个服务，单看一行日志难以判断时间花在哪 | 可选 OpenTelemetry Java Agent 自动关联支付端 HTTP 调用和计价端账单查询。Jaeger 显示同一条调用链及各段耗时。容器测试检查两端 span 的父子关系 | [追踪配置](../deploy/d-services/compose.tracing.yml) · [调用链验证](../deploy/d-services/trace_probe.py) | [OpenTelemetry Java Agent](https://opentelemetry.io/docs/zero-code/java/agent/) · [Jaeger 网约车演示 HotROD](https://www.jaegertracing.io/docs/2.23/getting-started/) |

**演示入口**　按 [D 运行手册](../deploy/d-services/README.md) 启动，乘客进入「实际账单」并查询已结算订单，可对照[实际页面截图](../frontend/d/evidence/fare-comparison.png)。查看调用链时，在原 Docker Compose 命令中追加 `-f deploy/d-services/compose.tracing.yml`，执行 `up -d --build --wait` 后打开 `http://127.0.0.1:16686`，选择 `payment-service`。本地演示可设置 `D_TRACE_SAMPLE_RATIO=1` 采集全部请求，默认抽样 10%，追踪数据保存在 Jaeger 内存中。

**故障复验**　构建两个服务后，在仓库根目录执行 `python services/payment/test-worker-failover.py`（需要本机 MySQL 8 工具）。该脚本使用临时库，在接收方已保存事件、回执尚未发出时终止持租约的 JVM，核对另一 JVM 接管后的投递和记账事实。升级或回退资金服务时先停止旧投递实例，再启动目标版本。
