# 城市计价服务

本服务拥有城市、车型计价规则、报价和最终账单。乘客提交路线号，计价服务向路线接口取得距离、时长和城市；行程结束后再按订单确认的原报价版本和实际行程测量计算账单。服务可单独构建、启动和升级。

## 运行与迁移

使用 JDK 17，在仓库根目录运行 `mvn -f services/pricing/pom.xml package`。设置 `D_INTERNAL_TOKEN`（随机生成、通过环境注入）、`D_PEER_URL` 后运行 `java -jar services/pricing/target/pricing-service.jar`。默认端口 8091，`SERVER_PORT` 可覆盖。`GET /health` 查询迁移版本并返回状态。MySQL 环境通过 `DB_URL`、`DB_USER`、`DB_PASSWORD` 指向独立库。开发默认 H2 文件位于启动目录的 data/pricing。公共入口只转发 `/api/pricing/**`。

`src/main/resources/db/migrations` 是本服务的结构变更来源。V1 创建计价表，V2 增加迁移核对表。启动时按版本执行，在 pricing_schema_version 登记脚本校验值。表名及列名由本服务维护。相邻两个版本共用 V1 业务表，应用回退须保留已有账单与数据库。

旧演示库迁移在停写后用隔离副本执行。准备一份只读的旧库连接 `LEGACY_DB_URL`、`LEGACY_DB_USER`、`LEGACY_DB_PASSWORD`，再设置一个空的目标计价库连接。运行 `java -jar services/pricing/target/pricing-service.jar --import-legacy`。导入在单个目标库事务中完成，逐条比对历史金额，差异时回滚。保留原报价、账单编号、所有人、历史版本及原始距离、时长；整数秒展示采用四舍五入，历史费用仍使用原分钟精度计算。核对源库 fare_cities、fare_rules、fare_quotes、fare_bills 数量与目标库对应记录，并核对历史账单与资金系统引用后安排切换。报价与订单的关联由 A 同期接管。

## 接口及重试

下表接口均使用 Bearer 凭据，身份由 B 的接口验证。金额为人民币分，距离为米，时长为秒。与旧版本保持相同的 15 分钟默认报价有效期，`D_QUOTE_SECONDS` 支持用已确认的口径部署。报价时间为 UTC ISO 8601。费率按每公里或每分钟的分数配置。计费按总价四舍五入到分，里程费单独四舍五入，剩余尾差归入时长费，各分项相加等于应付金额。

| 方法与路径 | 权限与输入 | 结果 |
| --- | --- | --- |
| GET /api/pricing/cities | 各角色，page 从 0 开始，size 1–100，sort 取 code 或 name | 管理员可见开通、停用核验中、停用三种状态，其他角色只看到可用城市 |
| POST /api/pricing/cities | 管理员，code、name、enabled | 城市；停城遇到占用、核验失败或正在建单时保留开通状态 |
| POST /api/pricing/rules | 管理员，cityCode、vehicleType、baseFen、includedMeters、perKmFen、perMinuteFen | 新增不可变规则版本；页面在发布后刷新列表核对版本 |
| GET /api/pricing/rules | 各角色，cityCode、page、size | 由新到旧的规则数组 |
| POST /api/pricing/quotes | 乘客，cityCode、vehicleType、routeId | 报价、分项、规则版本、过期时间 |
| POST /api/pricing/orders/{orderId}/bill | 订单司机或管理员，空请求体 | 使用测量依据出账；一单一份，重试返回已有账单 |
| GET /api/pricing/orders/{orderId}/bill | 关联乘客、司机或管理员 | 历史账单与分项 |

例如规则 `{"cityCode":"XIAN","vehicleType":"STANDARD","baseFen":1000,"includedMeters":3000,"perKmFen":200,"perMinuteFen":10}`，路线为 5000 米、600 秒时得到 1500 分，实际 7000 米、1200 秒得到 2000 分。发布新规则不会改变既有报价的结算依据。

| 内部交互 | 输入及职责 |
| --- | --- |
| GET /internal/quotes/{id} | A 查询报价；过期、停城返回 409。核对 passengerId 和 routeId 后才可使用 |
| PUT /internal/quotes/{quoteId}/bindings/{orderId} | A 建单前预留。重复同一订单成功，其他订单占用时返回 409。预留与停城通过同一城市行锁互斥 |
| DELETE /internal/quotes/{quoteId}/bindings/{orderId} | A 建单提交后释放临时占用并持久绑定原订单。建单最终放弃时传 aborted=true。A 崩溃时保留占用，查明订单最终状态后重试 |
| POST、GET /internal/bills/{orderId} | A 请求出账，资金服务查询应付账单，重复出账返回同一单据 |
| 上游 GET /internal/identity | Authorization 和内部凭据换取 id、role |
| 上游 GET /internal/routes/{routeId} 和 /internal/orders/{id}/measurement | C 给出 routeId、cityCode、distanceMeters、durationSeconds，实际测量须附 measurementRef |
| 上游 GET /internal/orders/{id} | A 给出 id、passengerId、driverId、status、quoteId、cityCode；FINISHED 或 PAYMENT_REQUESTED 允许首次出账 |
| 上游 GET /internal/cities/{code}/occupancy | 汇总 A/B/C 的未处理订单数 orders、运营车辆数 vehicles、司机数 drivers。依赖失败时停城也失败 |

内部请求一律携带 X-Internal-Token。B/C 的真实车辆和司机准入与停城之间的互斥协议、A 的建单预留/释放，以及跨域身份凭据由各方切换时联合确认。本地测试使用契约替身。HTTP 401 表示身份失效，403 表示无权，404 表示引用不存在，409 表示业务冲突，502/503 表示依赖失败。结算失败时调用方保留待结算状态，重试相同的订单号。

## 停用核验与并发

V4 新增 `pricing_city_stop_check`。城市列表的只读字段 `status` 取 `ENABLED`、`CHECKING` 或 `DISABLED`，仅开通时 `enabled=true`。管理员保存时仍提交 `code`、`name`、`enabled`。核验期间同城新报价、报价可用性查询、新订单预留及重复改城返回 409。已提交的同一订单可重试原绑定，历史行程仍可结算。

计价服务先在短事务中确认没有预留中的订单并登记核验，再释放行锁查询占用。只有本次核验仍有效、无占用且复查无预留时才能停城。占用或超时会撤销本次核验。进程中断时按数据库时间到期恢复，`D_CITY_STOP_LEASE_SECONDS` 默认 15 秒。旧响应不能撤销新核验。升级或回退时先暂停停城操作，等在途核验结束后统一切换计价实例，旧版本只识别开通标记。

在仓库根目录构建后运行 `python services/pricing/test-city-stop.py`，脚本用本机 MySQL 8 工具创建临时实例，并启动本地 HTTP 替身和计价进程。复测旧版本时给脚本追加 `--baseline-jar <旧版计价包路径>`。测试说明与实测数据见 [D 技术增强](../../docs/D技术增强.md)。

## 观测与回退复验

每个请求记录服务、路由模板、状态和耗时，响应返回 X-Request-Id，上游请求沿用同一标识。GET /internal/metrics 使用内部凭据，输出启动以来的报价次数、报价总耗时（微秒）与服务错误数。通过两次采样的增量可计算区间平均耗时。

V3 新增 pricing_order_binding 保存已提交订单和报价的关系。使用两个实际构建出的 jar，在仓库根目录运行 `python services/pricing/verify_upgrade.py 当前计价.jar 上一计价.jar`。脚本创建带有旧结构和历史单据的隔离 H2 库，实际调用导入工具，随后轮流启动当前版、前一版、当前版，通过 HTTP 核对同一张历史账单。回退到尚未支持持久绑定的版本时应暂停新建订单，核对待释放预留，使用兼容入口查询账单；恢复支持 V3 的版本再开放新单。
