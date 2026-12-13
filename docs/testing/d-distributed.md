# D 独立分布式实验 · 8–15

只在 D 的演示网络使用。订单、身份、路线和渠道均由本地替身提供。默认运行方式保留 HTTP 通知和进程内定时器，团队公共部署不变。

| 编号与参考 | 解决的问题与应用位置 |
| --- | --- |
| 8 [Nacos Java SDK](https://nacos.io/en/docs/v2/guide/user/sdk/) | [Directory](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Directory.java) 代两项 D 服务和替身注册，按服务名发现，并按容器 DNS 复核目标。监听 `D_LAB/d.window.limit`，只接受 1–1000 的整数 |
| 9 [RocketMQ](https://rocketmq.apache.org/docs/quickStart/02quickstartWithDocker/) | [Broker](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Broker.java) 将支付、退款成功事件送入 RideDFunds。Outbox 收到代理确认后标记 SENT，替身是否处理需查 Inbox |
| 10 [幂等消费者](https://microservices.io/patterns/communication-style/idempotent-consumer.html) | [Inbox](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Inbox.java) 在独立库用事件号、业务单号分别去重。退款先到时等待对应支付被确认。接收端仍按 eventId 幂等 |
| 11 [Redis 缓存](https://redis.io/docs/latest/commands/set/) | [Traffic](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Traffic.java) 仅缓存固定示例路线 5 秒，排除身份、价格规则和资金 |
| 12 [Redis 计数限流](https://redis.io/docs/latest/commands/incr/) | [Bridge](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Bridge.java) 用鉴权后的用户 ID 区分报价和支付，Lua 原子计数并设过期。默认每类每 10 秒 30 次，超限返回 429 |
| 13 [XXL-JOB](https://www.xuxueli.com/xxl-job/) | [执行器](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Lab.java) 注册 dReconcile、dFollowup、dRetry。默认用[本地触发脚本](../../deploy/d-services/distributed/clock_fixture.py)每 60、10、3 秒请求真实执行器，分别执行对账、未知支付和退款补查、到期通知重试。死信保留人工复核 |
| 14 [MySQL 命名锁](https://dev.mysql.com/doc/refman/8.0/en/locking-functions.html) | [LabJobs](../../services/payment/src/main/java/cn/npu/payment/LabJobs.java) 切换任务入口，先验内部凭据，按数据库及任务名互斥。竞争者跳过，异常时原连接释放锁 |
| 15 [消费者契约测试思路](https://docs.pact.io/) | [HTTP 测试](../../deploy/d-services/distributed/test_contracts.py) 允许新增字段，拦截订单状态漂移、身份字段类型变更、路线单位变化及通知冲突 |

## 独立复验

2026-12-13 本机独立验证通过。侧车 JAR 构建和 7 个测试通过，其中 32 次并发投递只有 1 个消费者领取记录。资金服务另有 2 个任务入口测试，A/B/C 替身通过 4 个 HTTP 契约测试。两个 fakeredis 客户端执行同一段 Lua，48 次请求放行 30 次，限制 18 次，窗口到期后可重试。

[双实例任务互斥实测](../../deploy/d-services/distributed/test_job_lock.py) 使用两个资金 JVM 和同一个临时 MySQL 8.0.44 库。第一个实例持有重试锁时，第二个实例跳过同名任务，仍可执行补查。测试事件只投递一次。任务成功和注入 SQL 故障返回 500 后均已释放锁，恢复表后第二个实例可正常接手。

本机无 Docker。已解析 Compose YAML，未运行整套容器。真实 Nacos、RocketMQ、Redis 和 XXL-JOB 的组合仍待容器验证。

在仓库根目录使用 Java 17、Maven 和 Python 3.12。

```sh
mvn -f deploy/d-services/distributed/pom.xml package
mvn -f services/payment/pom.xml test -Dtest=LabJobsTest
python deploy/d-services/distributed/test_contracts.py
# 需在 PATH 中提供 MySQL 8 的 mysqld、mysql、mysqldump
mvn -f services/payment/pom.xml package
python deploy/d-services/distributed/test_job_lock.py
# 测试环境安装 fakeredis[lua] 后执行
python deploy/d-services/distributed/test_limiter.py
```

容器演练使用全新的 D 实验项目名。先按 [D 环境说明](../../deploy/d-services/README.md) 打包两个服务和前端，并为 `D_INTERNAL_TOKEN`、`D_ADMIN_BEARER`、`D_PASSENGER_BEARER`、`D_PRICING_DB_PASSWORD`、`D_PAYMENT_DB_PASSWORD`、`D_INBOX_PASSWORD`、`D_XXL_TOKEN` 分别注入独立随机值，建议每个使用 32 字节随机数的十六进制表示。

```sh
cd deploy/d-services
export D_PEER_URL=http://peer:8099
export COMPOSE_FILE=compose.yml:compose.smoke.yml:compose.distributed.yml
export COMPOSE_PROJECT_NAME=ride-d-lab
docker compose up --build -d --wait
docker compose exec -T peer python -B distributed/smoke_lab.py
docker compose down
```

[容器测试](../../deploy/d-services/distributed/smoke_lab.py) 预期观察到 20 元支付通知通过队列送达，临时调低限额后第二次报价返回 429，删除临时配置后恢复默认值。若改接单独部署的 XXL-JOB 调度中心，设置 `D_XXL_ADMIN` 后本地触发脚本退出，在中心配置同一令牌、执行器 `d-jobs` 和上表三个 BEAN 处理器。

渠道补查使用隔离 Redis 中的独立回执。键为 `d:fixture:payments:支付单号` 或 `d:fixture:refunds:退款单号`，值为符合 [ChannelFact](../../services/payment/src/main/java/cn/npu/payment/ChannelFact.java) 的完整 JSON。例如键 `d:fixture:payments:pay-42` 的示例值为

```json
{"kind":"PAYMENT","referenceId":"pay-42","orderId":42,"channel":"ALIPAY","amountFen":2000,"status":"SUCCESS"}
```

退款用 `REFUND` 和退款单号。订单号和金额（分）均为正整数，渠道为 `ALIPAY` 或 `WECHAT`，终态为 `SUCCESS` 或 `FAILED`。[Traffic](../../deploy/d-services/distributed/src/main/java/cn/npu/dlab/Traffic.java) 对单独的状态字符串、缺失或重复字段、非终态、单号或业务类型不匹配的回执返回 `UNKNOWN`。资金服务还会核对订单、渠道和金额。

容器网络只对本机发布 Web，Nacos、RocketMQ、Redis 和 XXL-JOB 端口保持内部可见。单机演示中间件和内存订单替身不承担生产可靠性保证。
