# 支付资金服务

在仓库根运行 `mvn -f services/payment/pom.xml package`，然后以 Java 17 启动 `services/payment/target/payment-service.jar`。环境变量 `D_INTERNAL_TOKEN` 必填；`D_PEER_URL` 指向身份、订单以及事件接收的本地契约替身，`D_PRICING_URL` 指向计价服务。默认端口 8092，可用 `SERVER_PORT` 修改。配置 `DB_URL`、`DB_USER`、`DB_PASSWORD` 使用仅有本服务 schema 权限的数据库账户。缺省使用本地 H2 文件，测试可用独立 MySQL。只有 `/health` 允许匿名读取服务健康状态。

本阶段的渠道是模拟渠道，支付请求的 outcome 只允许 SUCCESS、FAILURE 或 UNKNOWN。退款申请先冻结司机余额并占用原支付可退额度，人工确认或模拟渠道补查后成功退款，失败则返还冻结金额。司机收入已提现且余额不足时驳回新退款申请。余额渠道的未知支付冻结乘客余额，补查失败时释放。账户绑定存储明确标记的模拟账户标识。默认支付方式、二次认证以及资源归属都在服务端验证。模拟充值只能由通过二次验证的管理员执行。

## 资金结果与恢复

支付成功、退款成功及其待发通知同事务提交。定时投递到 `POST /internal/events`，接收端根据 eventId 去重。传输超时可能重投，退避间隔逐步延长，连续 8 次失败后标记 DEAD。管理员通过 `GET /api/finance/operations` 检查状态和事件号，通过 `POST /api/finance/outbox/{id}/replay` 携带二次验证密码再次发送。通知恢复无需重新操作钱包。`GET /api/finance/reconciliation` 列出可用余额与流水净额的差异。`GET /api/finance/summary?date=YYYY-MM-DD` 按上海自然日统计成功收入及退款。

如果模拟渠道提供可信查询端点，可设置 `FUNDS_CHANNEL_POLL=true`。服务定时向 `D_PEER_URL/internal/channel/payments/{id}` 及 `/internal/channel/refunds/{id}` 查询结果，附服务内部凭据。对方返回 `{"status":"SUCCESS"}` 或 `{"status":"FAILED"}` 时按原单更新，其余结果继续保留。默认由管理员查询并模拟确认，渠道未提供独立事实时不得推断为成功。内部配置及密码通过环境注入。

## 数据与测试

在 MySQL 8.0.44 上用 `python services/payment/explain-mysql.py` 生成 100 个钱包、10 万笔流水，对同一司机某天的收入查询执行 `EXPLAIN ANALYZE`。原索引按司机和种类扫描 250 行，日期过滤后保留 6 行。加入 V4 的 `(owner_id,kind,created_at)` 索引后，范围扫描直接读取 6 行，两次都得到 600 分。这次单机样本的聚合耗时分别约 0.537 和 0.038 毫秒，属于该数据集的一次执行记录。

服务返回可用于跟踪的 `X-Request-Id`；资金服务向计价及订单依赖透传它。访问日志只写接口模板、状态和毫秒耗时。管理员的 operations 响应还包含进程启动以来的请求数、5xx 数和平均耗时。安装 MySQL 8 命令行、Python 以及 Maven 后，从仓库根执行 `python services/payment/test-mysql.py`，脚本会在独立临时目录创建仅绑定回环地址的测试实例并运行资金用例。Maven 可以放在 PATH，也可通过 MAVEN_COMMAND 指定。打包后运行 `python services/payment/test-import.py`，能用两个独立 H2 文件库验证交付 jar 中的导入入口，并以新进程复查已迁移金额。

版本迁移在 `src/main/resources/db/migration`，数据库记录脚本 SHA-256。H2 测试使用 MySQL 模式。使用专门创建的 MySQL 空测试库设置 `TEST_PAYMENT_DB_URL`、`TEST_PAYMENT_DB_USER` 和 `TEST_PAYMENT_DB_PASSWORD` 后执行 `mvn -f services/payment/pom.xml test`。URL 中库名须含 test。测试会清空该测试库内本服务的业务表。共享开发库和运行库应使用不同账户。

离线迁移前停止旧版资金写入、完成备份并先在副本演练。应用首次切换时，给目标配置空的独立数据库，给旧库配置只读账户 `LEGACY_DB_URL`、`LEGACY_DB_USER`、`LEGACY_DB_PASSWORD`，运行 `java -jar payment-service.jar --import-legacy`。工具校验余额与流水，迁移支付、退款、提现、充值、钱包及账务历史，并保留旧单编号。在新资金服务产生业务数据后禁止再次执行。旧版状态未知的支付须先在旧系统查清，现行旧库中的已结账业务保留原事件交付事实。完成切换后移除旧库凭据。
