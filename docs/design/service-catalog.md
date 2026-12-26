# 网约车系统 服务目录与接口统一约定（service-catalog）

> **2026-12 收敛说明**：接口、字段与错误语义仍以本文为权威；但原 SVC-01—SVC-09 的独立端口
> 是早期微服务部署方案。当前实际交付为**模块化单体**：所有能力在 `backend/` 同一进程，
> 统一入口 `:8080`，`backend-services/` 已移除。表中端口仅用于理解历史边界，不再监听。

| 文档项 | 内容 |
| --- | --- |
| 文档编号 | DOC-DESIGN-SVC-001 |
| 版本 | v1.0（评审稿） |
| 更新日期 | 2026-11-29 |
| 维护责任 | B 组织编写与集成，A/C/D 逐节核对并签字确认 |
| 效力 | 服务运行边界、接口归属、字段口径、错误语义的唯一权威来源；与 `docs/api/conventions.md`、`docs/api/<service>.yaml` 冲突时以本文 + 对应 yaml 为准 |
| 依据 | 《软件需求规格说明书》V1.0（87 页）、《概要设计说明书》V1.0（108 页）、《开发计划 V0.3》、《需求分工与接口对接表 V0.1》 |
| 适用范围 | 四人团队；Vue 3 + Spring Boot 微服务；30 天周期；演示版（沙箱支付、测试账号） |

## 0. 使用说明与文档效力

本文解决四类争议：

1. **谁提供**：每个 URL 只有一个提供方服务和一个负责人，其他成员只能调用，不能直连对方数据库表。
2. **怎么调**：请求/响应的包装、鉴权、字段单位、分页、幂等、超时重试全部统一，避免"各写一套"。
3. **调不通算什么**：错误码与 HTTP 状态一一对应，"操作成功但响应丢失"与"操作失败"必须可区分。
4. **改了怎么办**：新增字段可直接做，删改字段/路径/状态语义必须走双确认。

标记约定：

- `[原文]`：教师文档已给出的方法+路径，**不得改名**（验收依据）。
- `[补充]`：原文接口索引缺失但业务必需，由本项目新增，路径沿用原文风格。
- `[内部]`：仅供服务间调用，网关不对外暴露，禁止终端直接访问。
- `待确认`：依赖教师范围确认或四人评审，未确认前按本文默认口径实现并在 Issue 标注。

> **教师文档已知瑕疵**（原文照录，不得直接复制为正式 URL）：`/api/driver-car /unbind` 含空格；`http:/host:port` 缺斜杠；`/api/driver-user-work-status` 疑似遗漏层级；乘客端 `PUT /api/user/phone` 与司机端 `POST /api/user/phone` 方法不一致；三端均存在 `/api/*` 与 `/dev-api/*` 同名路径，必须按终端与网关规则区分。以上均按"保留原文语义 + 登记实施路径"处理，见附录 A。

---

## 1. 服务目录（SVC）

拆分原则：按**业务责任域**拆，不按人数拆；每个服务有唯一数据写入权；服务的"负责人"是交付责任人，不等于禁止他人提交 PR。

| 编号 | 服务名（Nacos） | 端口 | 职责 | 数据写入边界（独占） | 负责人 | 依赖 |
| --- | --- | --- | --- | --- | --- | --- |
| SVC-01 | `gateway` | 8080 | 统一入口、JWT 校验、路由、限流、CORS、请求 ID 注入；不承载业务 | 无业务表 | B | 全部下游 |
| SVC-02 | `auth-service` | 8081 | 验证码、登录注册、令牌签发/吊销、角色与终端绑定、管理员账号密码登录 | `t_verification_code`、`t_token_blacklist` | B | Redis、SMS |
| SVC-03 | `user-service` | 8082 | 乘客/司机/管理员档案、头像昵称手机号、司机证件与审核、车辆与绑定、用户指南、图片上传 | `t_user`、`t_passenger`、`t_driver`、`t_driver_cert`、`t_car`、`t_driver_car`、`t_guide`、`t_upload_file` | B | 对象存储、SVC-02 |
| SVC-04 | `order-service` | 8090 | 订单创建、状态机、接单确认、取消、行程推进、订单查询、异常订单处理、支付结果落账 | `t_order`、`t_order_action_log`、`t_order_snapshot`、`t_event_outbox` | A | SVC-03/05/06/07/08 |
| SVC-05 | `pricing-service` | 8091 | 开城配置、车型与价格规则、预估报价、最终账单出账 | `t_city`、`t_price_rule`、`t_quote`、`t_bill`、`t_bill_item` | D | SVC-09（路线） |
| SVC-06 | `payment-service` | 8092 | 支付下单与查询、支付通知验签、退款、钱包、流水、提现、支付设置 | `t_payment`、`t_refund`、`t_wallet`、`t_wallet_txn`、`t_withdrawal`、`t_pay_setting` | D | SVC-04（订单核验） |
| SVC-07 | `dispatch-service` | 8093 | 司机工作状态、运营城市、位置上报与轨迹、候选筛选、派单任务与拒单重派、今日在线时长 | `t_driver_work_status`、`t_driver_location`、`t_dispatch_task`、`t_driver_online_duration` | C | SVC-03、SVC-05、SVC-06 |
| SVC-08 | `map-service` | 8094 | 高德适配层：行政区/城市、地址搜索、地理编码、路线规划、距离时长；统一坐标系与失败降级 | `t_route_cache` | C | 高德开放平台 |
| SVC-09 | `notify-service` | 8095 | SSE 连接管理、事件订阅鉴权、推送投递、重连补查、消息去重 | `t_notify_event`、`t_notify_delivery` | C | SVC-02 |

补充说明：

- **不设"集成人员"**：SVC-01 由 B 维护路由表，但每条路由的目标服务与健康检查由该服务负责人提供。
- **派单引擎不单独部署**：候选匹配作为 `dispatch-service` 内的模块（`DispatchEngine`），对外仍以"派单任务"契约交互，未来可独立拆分而不改契约。
- **地图必须独立成服务**：乘客端与司机端共用，且需独立限流与降级，放在任一业务服务内都会让另一端产生反向依赖。
- 教师《概要》§6.1 列出的"验证码服务、乘客端服务、司机端服务、价格服务、地图服务、订单服务、运维管理服务、消息推送服务、第三方支付服务、订单匹配"与本表映射关系见附录 A.1。

### 1.1 服务不变量（违反即为 P0 缺陷）

| 编号 | 不变量 |
| --- | --- |
| INV-01 | 订单状态只能由 `order-service` 通过状态机迁移；其他服务一律通过 `PUT /api/order` 或内部契约发起，禁止 SQL 直改。 |
| INV-02 | 金额只由 `pricing-service`（账单）与 `payment-service`（收付）产生；`order-service` 只保存快照引用与展示金额，不自行计算。 |
| INV-03 | 用户身份一律取自网关注入的令牌上下文；任何服务不得信任请求体/参数中的 `userId`、`role`、`amount`。 |
| INV-04 | 跨服务只通过 HTTP 契约或 Kafka 事件交互；禁止跨库 JOIN、跨服务事务。 |
| INV-05 | 每个写接口必须有幂等语义（幂等键或天然唯一约束），重复提交不得产生第二条业务事实。 |
| INV-06 | "数据库提交"与"消息发出"是两个动作，必须用 outbox 表 + 重试补偿，不以"已发消息"作为交付完成。 |

---

## 2. 运行拓扑、端口与启动顺序

```text
                    ┌──────────── 浏览器 / H5（三端静态资源，同源） ────────────┐
                    │  passenger-web(:5173 dev) driver-web(:5174) admin-web(:9528) │
                    └───────────────────────────┬──────────────────────────────┘
                                                │ HTTPS 443（Nginx 终结 TLS）
                                     ┌──────────▼──────────┐
                                     │  gateway :8080      │  JWT 校验 / 路由 / 限流 / traceId
                                     └──────────┬──────────┘
        ┌──────────────┬──────────────┬──────────┼──────────┬──────────────┬──────────────┐
   auth :8081    user :8082    order :8090  pricing :8091 payment :8092 dispatch :8093 map :8094  notify :8095
        └──────────────┴──────────────┴──────────┴──────────┴──────────────┴──────────────┘
                                     │ Nacos 8848（注册/配置）  Kafka 9092（异步事实）
                                     │ MySQL 3306（单实例多 schema）  Redis 6379（缓存/锁/GEO）
                                     └──────────────── 对象存储（头像、证件） ────────────────┘
```

| 组件 | 端口 | 对外暴露 | 说明 |
| --- | --- | --- | --- |
| Nginx | 80/443 | 是 | 仅 443 承载业务，80 只做跳转与证书校验；SSE 需关闭缓冲 |
| gateway | 8080 | 否（仅 Nginx 可达） | 唯一业务入口 |
| auth/user/order/pricing/payment/dispatch/map/notify | 8081/8082/8090-8095 | 否 | 容器内网互通 |
| MySQL | 3306 | 否 | 单实例多 schema（`rh_auth`/`rh_user`/`rh_order`/`rh_pricing`/`rh_payment`/`rh_dispatch`/`rh_notify`） |
| Redis | 6379 | 否 | 库分离：0 缓存、1 幂等、2 分布式锁、3 司机 GEO |
| Nacos | 8848/9848 | 否 | 注册与配置中心 |
| Kafka | 9092 | 否 | 异步事实通道 |
| 管理端点 | 同服务端口 | 否 | 仅 `/actuator/health`、`/actuator/health/readiness`、`/actuator/prometheus`；其余 actuator 端点关闭 |

**启动顺序**（Compose `depends_on` + healthcheck，不靠 sleep）：

1. MySQL、Redis、Nacos、Kafka
2. `auth-service`、`user-service`、`pricing-service`、`map-service`（无业务前置依赖）
3. `dispatch-service`、`notify-service`
4. `order-service`、`payment-service`
5. `gateway`

**健康检查口径**：`/actuator/health` 必须包含 DB 与 Redis 探活（`management.endpoint.health.show-details=always`），只探进程存活不算通过。

---

## 3. 数据归属与表命名

> 表名为**建议命名**，需与教师提供的初始化 SQL 对齐后回填本表；未对齐前不得在契约中引用具体表名。DDL 唯一来源见开发计划 §5.2（`database/<service>/migrations/`）。

| 服务 | 建议表前缀 | 核心表 | 关键约束 |
| --- | --- | --- | --- |
| auth | `t_` | `t_verification_code`、`t_refresh_token` | 手机号+场景唯一；验证码 5 分钟过期、同号 60 秒限发、日限 10 次 |
| user | `t_` | `t_user`、`t_passenger`、`t_driver`、`t_driver_cert`、`t_car`、`t_driver_car`、`t_guide` | 手机号全局唯一；车牌号唯一；一个司机同一时刻至多一条有效绑定 |
| order | `t_` | `t_order`、`t_order_action_log`、`t_event_outbox` | `order_no` 唯一；`(passenger_id, active_flag)` 唯一（保证"每人一笔进行中"）；`version` 乐观锁 |
| pricing | `t_` | `t_city`、`t_price_rule`、`t_quote`、`t_bill`、`t_bill_item` | `(city_code, car_type, rule_version)` 唯一；`t_bill.order_id` 唯一（一单只出一次账） |
| payment | `t_` | `t_payment`、`t_refund`、`t_wallet`、`t_wallet_txn`、`t_withdrawal`、`t_pay_setting` | `payment_request_id` 唯一；`refund_request_id` 唯一；`(wallet_id, biz_type, biz_id)` 唯一防重复入账 |
| dispatch | `t_` | `t_driver_work_status`、`t_driver_location`、`t_dispatch_task`、`t_driver_online_duration` | `order_id` 唯一有效任务；`(driver_id, seq)` 唯一（位置序号） |
| notify | `t_` | `t_notify_event`、`t_notify_delivery` | `event_id` 唯一（消费端去重） |
| map | `t_` | `t_route_cache` | `route_key` 唯一，TTL 缓存 |

**跨域只读的唯一合法方式**：调用提供方接口，或读取订单快照（`t_order_snapshot`，由 A 在关键节点写入，字段为"下单时的姓名/车牌/价格"，用于历史订单不被改名改价污染）。

---

## 4. 统一接口约定（CONV）

### 4.1 路径与终端隔离

| 终端 | 前缀 | 鉴权方式 | 说明 |
| --- | --- | --- | --- |
| 乘客端 | `/api/**` | `Authorization: Bearer <accessToken>`，`role=PASSENGER` | 移动 H5 / 小程序 |
| 司机端 | `/api/**` | 同上，`role=DRIVER` | 与乘客端同前缀，靠角色与资源归属区分；**同名路径必须由网关按角色路由或由服务内按角色裁剪数据** |
| 管理端 | `/dev-api/**` | 同上，`role=ADMIN` | 保留教师工程风格，便于对接既有后台模板 |
| 服务间 | `/internal/v1/**` | `X-Internal-Token`（环境变量注入）+ 来源网段限制 | 网关**显式拒绝**，返回 404，避免内部能力被外部探测 |
| SSE | `/api/connect` | 短时 ticket（见 4.2.3） | 不用长令牌进 URL |

- 统一小写、连字符分隔；不使用动词化路径（除原文已定的 `/order/add`、`/order/pay`）。
- 路径中资源 ID 用 `{orderId}` 形式；ID 在 JSON 中**一律为字符串**（防 JS 长整型精度丢失）。
- 尾斜杠不敏感由网关归一化；带空格的路径（`/api/driver-car /unbind`）实施为 `/dev-api/driver-car/unbind`，并在附录 A 登记差异。

### 4.2 鉴权与身份

1. 令牌：JWT，HS256（密钥由环境变量注入，不落库不下发前端）；有效期 `accessToken` 2 小时、`refreshToken` 7 天。
2. 载荷固定字段：`sub`(userId)、`role`(PASSENGER/DRIVER/ADMIN)、`terminal`(passenger/driver/admin)、`ver`(令牌版本，改密/禁用后自增使旧令牌失效)、`iat`、`exp`。
3. 网关做**签名与角色**校验；业务服务做**资源归属**校验（如订单 `passengerId == sub`），二者不可互相替代。
4. 同一手机号可同时是乘客与司机：令牌必须绑定 `terminal`，司机令牌不得调用乘客端接口，反之亦然（满足 01-001/02-001 与"普通身份不能调用后台接口"）。
5. 内部调用：`X-Internal-Token` 由 Nacos 配置下发，每服务独立密钥；同时透传 `X-Trace-Id` 与 `X-Request-Id`，不透传用户令牌。

#### 4.2.1 SSE 鉴权（补充）

`EventSource` 无法自定义请求头，因此：

1. `POST /api/sse/ticket` → 返回一次性 `ticket`（UUID，60 秒有效，绑定 userId + role，Redis 单次消费）。
2. `GET /api/connect?ticket=xxx` → 校验并升级为 SSE 长连接。
3. `GET /api/close` → 主动断开当前连接；`POST /api/push` 仅允许 `X-Internal-Token` 调用（原文该接口属服务端推送入口，普通终端调用一律 403）。

### 4.3 统一响应体

```json
{
  "code": "0",
  "message": "ok",
  "data": {},
  "traceId": "9f2c1e7ab34d4c1f",
  "requestId": "01HQ8Z6K3M9V2T",
  "timestamp": "2026-11-29T10:15:52+08:00"
}
```

- `code`：**字符串**业务码，`"0"` 表示成功；失败为 `DOMAIN_REASON` 形式（见 §9）。
- HTTP 状态码表达协议层结果，业务码表达领域结果，二者必须自洽（见 §9 映射表）。
- 分页在 `data` 内固定为 `{ "items": [], "total": 0, "page": 1, "size": 20, "hasMore": false }`。
- 失败时 `data` 为 `null`，可携带 `details`（字段级校验错误数组：`[{"field":"phone","message":"..."}]`）。
- **兼容说明**：若教师工程已有统一响应包装，字段名以其为准，在 `docs/api/conventions.md` 登记映射表，语义不变（`code` 的成功值仍为 0 语义）。

### 4.4 字段与单位（全局强制）

| 类型 | 口径 | 反例（禁止） |
| --- | --- | --- |
| 金额 | 整数**分**，字段名后缀 `Fen`（`amountFen`、`finalAmountFen`）；展示层自行除 100 | `"amount": 12.5`、浮点运算 |
| 距离 | 整数**米**，`distanceMeters` | 无单位 `distance: 3.2` |
| 时长 | 整数**秒**，`durationSeconds` | 分钟混用 |
| 经纬度 | GCJ-02（高德），字段 `lng`/`lat`，顺序**经度在前**，6 位小数，字符串传输 | `lat,lng` 混序、WGS-84 未声明 |
| 时间 | RFC3339 带偏移，`2026-11-29T10:15:52+08:00`；"今日"按 `Asia/Shanghai` 计算 | 无时区时间戳、`yyyy-MM-dd HH:mm:ss` 混用 |
| 布尔 | `true/false` | `0/1`、`"Y"` |
| 枚举 | 大写蛇形字符串（`IN_TRIP`） | 魔法数字（订单状态除外，见 §5.1） |
| 手机号 | 11 位数字字符串；对外展示脱敏 `138****8000` | 明文全量下发 |
| 空值 | 不返回 `null` 字段，或返回 `null` 均需在 yaml 声明；数组不用 `null` 代替 `[]` | 混用 |

**订单状态例外**：为兼容教师《概要》p9 的 1—9 状态表，`status` 仍用整数 1—9，同时必须返回 `statusName`（中文）与 `statusCode`（大写蛇形），三者由 `order-service` 单点映射，其他方不得自行翻译数字。

### 4.5 分页、排序、筛选

| 场景 | 参数 | 上限 | 说明 |
| --- | --- | --- | --- |
| 管理端列表 | `page`(1 起) `size` `sort=field,asc\|desc` | `size` ≤ 100，默认 20 | 白名单排序字段，禁止拼接原始 `sort` |
| 双端历史订单 | `page` `size` `statusGroup` `startDate` `endDate` | `size` ≤ 100，默认 20 | 强制 12 个月窗口；超出返回 `PARAM_OUT_OF_RANGE` |
| 时间筛选 | `startDate`/`endDate`，`yyyy-MM-dd`（含当天，按 Asia/Shanghai 解释） | — | 服务端负责时区换算 |

`statusGroup`（双端差异统一口径，由 A 维护映射）：`ALL` / `PENDING`(1) / `ACCEPTED`(2,3,4) / `IN_PROGRESS`(5) / `UNPAID`(6,7) / `PAID`(8) / `FINISHED`(8) / `CANCELLED`(9)。乘客端"已支付"与"已完成"同指 8，司机端"进行中"含 2—5，映射表见 §5.1。

### 4.6 幂等、并发与重复请求

| 操作 | 幂等方式 | 键作用域 | 重放行为 |
| --- | --- | --- | --- |
| 创建订单 `POST /api/order/add` | `Idempotency-Key`（必填） | `passengerId + key` | 返回首次结果，`data.replayed=true`，HTTP 200 |
| 接单 `PUT /api/order`（action=ACCEPT） | `(orderId, driverId, action)` 唯一 + `expectedVersion` | 订单级 | 已成功者返回成功；他人已接返回 409 `ORDER_ALREADY_ACCEPTED` |
| 取消/行程动作 | `expectedVersion` + 动作前置状态 | 订单级 | 已处于目标状态 → 200 幂等成功；非法跃迁 → 409 |
| 支付 `POST /api/order/pay` | `paymentRequestId`（客户端生成，必填） | `orderId + requestId` | 返回同一 `paymentId`，不重复扣款 |
| 支付通知（渠道回调） | 渠道 `notifyId` + `paymentId` 唯一 | 支付单级 | 重复通知返回成功但不重复入账 |
| 退款 `/dev-api/order/refund` | `refundRequestId`（必填） | `paymentId + requestId` | 返回同一 `refundId`；不同键但超额 → 409 |
| 提现 `POST /api/wallet` | `withdrawRequestId`（必填） | `driverId + requestId` | 同一 `withdrawalId`；并发用钱包行锁/版本号 |

- 幂等记录存 Redis（库 1），TTL 24 小时，同时落 `t_idempotency` 兜底（两者取先到者）。
- 同一键在首次请求**未完成**时再次到达：返回 409 `IDEMPOTENT_IN_PROGRESS`，客户端应轮询查询接口而非重试写入。
- 冲突返回：`409 VERSION_CONFLICT`，`data` 附带 `currentStatus`、`currentVersion`，客户端须刷新后由用户重新决策。

### 4.7 超时、重试与降级

| 调用类型 | 连接超时 | 读超时 | 自动重试 | 说明 |
| --- | --- | --- | --- | --- |
| 终端 → 网关（查询） | 3s | 5s | 前端最多 1 次 | 需求 §4.2.1 要求常规接口 ≤2s，超时即视为失败并提示重试 |
| 终端 → 网关（写） | 3s | 8s | **不自动重试** | 依赖幂等键人工/前端重试 |
| 服务间查询（Feign） | 1s | 2s | 2 次，退避 100ms/300ms | 仅幂等 GET |
| 服务间写（Feign） | 1s | 5s | **不重试** | 由调用方带幂等键重发 |
| 支付/退款渠道 | 3s | 10s | 不重试，转查询 | 超时一律先查原单，不新建 |
| Kafka 消费 | — | — | 至少一次 + 去重 | 失败进重试主题（3 次）+ 死信人工处理 |
| SSE 心跳 | — | — | 15s 一次 comment frame | 断线退避 1/2/4/8/15/30s，重连后必调补查接口 |

**未知结果处理**（支付、退款、结算）：一律"先查询、后补偿、不重复提交"。写操作超时不等于失败，前端必须展示"处理中"，并提供查询入口。

### 4.8 追踪、日志与脱敏

- 网关生成 `X-Trace-Id`（32 位 hex）与 `X-Request-Id`，全链路透传，日志必带 `service`、`version`、`traceId`、`userId`、业务主键。
- 日志**禁止**记录：验证码明文、完整令牌、身份证号、完整手机号、银行卡号、精确坐标轨迹（可用 geohash 前 6 位）。
- 响应头回传 `X-Trace-Id`，便于用户报障时定位。

### 4.9 上传

- `POST /api/upload-img`（乘客/司机）、`POST /dev-api/upload-img`（管理端）：`multipart/form-data`，字段名 `file`。
- 限制：`image/jpeg`、`image/png`；≤ 2MB；头像裁剪 1:1 由前端完成，服务端只校验比例容差 ±2%。
- 返回 `{ "fileId": "...", "url": "...", "width": 0, "height": 0 }`；`url` 为受控对象存储地址，不得为本地绝对路径。
- 证件照（`POST /api/driving-info`）允许 4 张（驾驶证正副页、行驶证正副页）+ 身份证正反 2 张，单张 ≤2MB。

### 4.10 异步消息与内部调用

- **同步**：查询类、需要即时结果的校验（资格、报价、路线、账单）走 Feign HTTP。
- **异步**：状态事实（订单状态变更、支付成功、退款成功、派单任务）走 Kafka，生产端必须写 `t_event_outbox` 再由投递器发送（INV-06）。
- 事件信封（全系统统一）：

```json
{
  "eventId": "evt_01HQ8Z6K3M9V2T",
  "eventType": "order.status.changed",
  "eventVersion": 1,
  "occurredAt": "2026-11-29T10:15:52+08:00",
  "traceId": "9f2c1e7ab34d4c1f",
  "aggregateId": "order:10086",
  "bizVersion": 7,
  "producer": "order-service",
  "payload": {}
}
```

- 消费端按 `eventId` 去重，按 `bizVersion` 拒绝旧事件覆盖新事实；处理失败进重试主题，3 次后进死信并告警。

---

## 5. 状态机与枚举（唯一口径）

### 5.1 订单状态与允许动作（A 维护，B/C/D 只读引用）

| status | statusCode | 中文 | 允许动作（action） | 动作执行者 | 目标状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | `CREATED` | 订单开始/待接单 | `ACCEPT` | 司机（C 页面调用） | 2 |
| 1 | | | `CANCEL` | 乘客/管理员 | 9 |
| 2 | `ACCEPTED` | 司机接单 | `DEPART_PICKUP` | 司机 | 3 |
| 2 | | | `CANCEL` | 乘客/司机/管理员（受 §5.2 约束） | 9 |
| 3 | `PICKING_UP` | 去接乘客 | `ARRIVE_PICKUP` | 司机（校验位置） | 4 |
| 3 | | | `CANCEL` | 乘客/司机/管理员 | 9 |
| 4 | `ARRIVED_PICKUP` | 到达乘客起点 | `BOARD`（接到乘客/开始行程） | 司机 | 5 |
| 4 | | | `CANCEL` | 乘客/司机/管理员 | 9 |
| 5 | `IN_TRIP` | 行程中（开始计费） | `ARRIVE_DEST`（到达目的地/结束计费） | 司机 | 6 |
| 6 | `ARRIVED_DEST` | 到达终点，未支付 | `SEND_BILL` → 结算出账（内部） | 订单服务 → 计价 | 6（带 billId） |
| 6 | | | `REQUEST_PAY` | 司机发起收款 | 7 |
| 6/7 | | | `PAY_SUCCESS` | 支付服务事实回写（系统） | 8 |
| 7 | `PAY_REQUESTED` | 发起收款 | `PAY_SUCCESS` | 系统 | 8 |
| 8 | `PAID` | 支付完成 | —（终态，可退款，不改订单状态） | D 退款 | 8 |
| 9 | `CANCELLED` | 订单取消 | —（终态，不可复活） | — | — |

要点：

- 状态 9 为终态，**任何路径不得从 9 回到其他状态**；"管理端修改状态"只能在同一订单的合法动作集合内迁移，不得跨过 9。
- 退款不新增订单状态数字（不写"10 已退款"），退款状态独立存放于 `t_refund.status` 与订单 `paymentStatus`（见 §5.3）。
- 状态推进必须写 `t_order_action_log`（actor、role、from、to、action、traceId、原因、位置引用），用于审计与异常恢复。

### 5.2 取消规则矩阵（建议口径，D3 评审后定稿）

依据《需求》§2.2.2 p13、《概要》§4.3.9 p58—59 与 §4.4.6 p77—78 存在角色差异，本表为**建议**，评审前不得作为验收依据。

| 状态 | 乘客 | 司机 | 管理员 | 费用处理 |
| --- | --- | --- | --- | --- |
| 1 待接单 | 允许 | — | 允许 | 无费用 |
| 2 已接单 | 允许 | 允许（3 分钟内免责） | 允许 | 建议：超时取消费 0 元起，待 D 定规则 |
| 3 去接乘客 | 允许 | 允许（需填原因） | 允许 | 记录原因，供投诉追溯 |
| 4 到达起点 | 允许 | 允许（需填原因） | 允许 | — |
| 5 行程中 | **不允许自助** | 不允许 | 允许（异常处置+原因） | 按实际行程计费或全额免单，需评审 |
| 6/7 待支付 | 不允许（应支付） | 不允许 | 允许（须联动退款） | 必须与 D05 退款联动，禁止"取消但账单未处理" |
| 8 已支付 | 不允许 | 不允许 | 不允许取消，走退款 | 退款不改订单状态 |
| 9 已取消 | 不允许 | 不允许 | 不允许 | — |

- 接单与取消竞争：以 `expectedVersion` + 行锁保证唯一结果；取消成功后 `order-service` 必须调用 `DELETE /internal/v1/dispatch/tasks/{orderId}` 终止派单，并向 C 推送 `order.status.changed`。
- 超时规则：待接单 15 分钟无司机接单 → 自动取消（系统动作，`actor=SYSTEM`）；派单任务 30 秒无响应 → 重派；`6/7` 状态超过 30 分钟未支付 → 提醒（**不自动关闭**，与《概要》"未支付 30 分钟自动关闭"表述冲突，列入待确认 §10）。

### 5.3 资金侧状态（D 维护，独立枚举）

| 枚举 | 取值 | 归属字段 |
| --- | --- | --- |
| 支付状态 | `UNPAID` / `PENDING` / `SUCCESS` / `FAILED` / `CLOSED` | `order.paymentStatus`（由 D 事实回写）、`payment.status` |
| 支付渠道 | `BALANCE`(余额) / `ALIPAY`(支付宝) / `WECHAT`(微信) —— 需求 §3.3.5 枚举 | `payment.channel`、`paySetting.defaultChannel` |
| 账单状态 | `NONE` / `CALCULATING` / `READY` / `FAILED` | `order.billStatus`、`bill.status` |
| 退款状态 | `PROCESSING` / `SUCCESS` / `FAILED` | `refund.status`（申请≠成功，必须区分） |
| 提现状态 | `APPLIED` / `PROCESSING` / `ARRIVED` / `REJECTED` | `withdrawal.status` |
| 钱包流水类型 | `INCOME`(订单收入) / `WITHDRAW`(提现) / `REFUND_DEDUCT`(退款扣回) / `ADJUST`(人工调整) | `walletTxn.type` |

金额约束：单笔支付 0.1—999.99 元（需求 §2.5.5）；`amountFen` 范围 10—99999，越界返回 `AMOUNT_OUT_OF_RANGE`。

### 5.4 其他枚举

| 枚举 | 取值 | 维护方 |
| --- | --- | --- |
| 司机工作状态 | `OFFLINE` / `ONLINE`(可接单) / `BUSY`(行程中) | C |
| 司机资格状态 | `UNSUBMITTED` / `PENDING` / `APPROVED` / `REJECTED` / `DISABLED`(禁止运营) | B |
| 司机运营状态（管理端展示） | 组合字段：`qualificationStatus` + `workStatus`，**禁止合并为单一 status** | B 组装、C 提供 workStatus |
| 车辆状态 | `IDLE`(未绑定) / `BOUND` / `DISABLED` | B |
| 指南状态 | `DRAFT` / `ENABLED` / `DISABLED` | B |
| 派单任务状态 | `CREATED` / `PUSHED` / `ACCEPTED` / `REJECTED` / `EXPIRED` / `CANCELLED` | C |
| SSE 事件类型 | `ORDER_STATUS` / `DRIVER_LOCATION` / `PAY_REQUEST` / `PAY_RESULT` / `CONNECTED` / `HEARTBEAT` | C |

---

## 6. 对外接口清单（按服务）

> 表头说明：**幂等**列 `Y`=必须带幂等键或天然唯一；`V`=用 `expectedVersion` 做条件更新；`—`=只读。**角色**列 P=乘客 D=司机 A=管理员。

### 6.1 auth-service（SVC-02，B）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| GET | `/api/verification-code` | 双端 | 获取登录验证码 | 匿名 | — | 参数 `phone`、`scene=LOGIN\|BIND_PHONE`；11 位校验；60s 限发、5 分钟有效、6 位数字；演示环境返回 `debugCode` 仅当 `app.sms.mock=true` |
| POST | `/api/verification-code-check` | 双端 | 校验验证码并注册/登录 | 匿名 | — | 入参 `phone`、`code`、`terminal`；不存在则自动注册；返回 `accessToken`/`refreshToken`/`userId`/`role`/`isNewUser` |
| POST | `/api/auth/refresh` | 双端 | 刷新令牌 | 匿名 | — | `[补充]` 入参 `refreshToken`；旧 refresh 立即失效（轮换） |
| POST | `/api/auth/logout` | 双端 | 退出登录 | P/D/A | — | `[补充]` 令牌加入黑名单至 exp |
| GET | `/api/users` | 双端 | 当前登录用户信息 | P/D | — | 返回 `userId`、`role`、`phone`(脱敏)、`nickname`、`avatarUrl`、`terminal` |
| POST | `/dev-api/user/login` | 管理 | 管理员账号密码登录 | 匿名 | — | 入参 `username`、`password`；失败区分"用户不存在/密码错误"；记录登录日志（时间、IP、终端） |
| GET | `/dev-api/user/info` | 管理 | 当前管理员信息 | A | — | 含角色与权限码集合 |
| PUT | `/dev-api/user/password` | 管理 | 修改密码 | A | — | 校验原密码；新密码 8—20 位含字母+数字+特殊字符；改后 `ver` 自增，其他终端令牌失效 |

### 6.2 user-service（SVC-03，B）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| GET | `/api/basic-user` | 双端 | 获取基本资料 | P/D | — | 含头像、昵称、手机号（脱敏）、注册时间 |
| PUT | `/api/user/setting` | 双端 | 修改昵称/头像 | P/D | — | 昵称 1—12 字符、非空、过敏感词；头像用 `fileId` |
| PUT | `/api/user/phone` | 乘客 | 修改手机号 | P | — | `[原文]` 乘客 PUT；需 `newPhone`+`code`；新号未注册 |
| POST | `/api/user/phone` | 司机 | 修改手机号 | D | — | `[原文]` 司机 POST；语义同上（差异登记附录 A） |
| POST | `/api/upload-img` | 双端 | 上传图片 | P/D | — | 见 §4.9 |
| GET | `/api/guide` | 双端 | 用户指南列表 | P（可匿名） | — | 参数 `category`、`keyword`；仅返回 `ENABLED` 且适用群体匹配项 |
| GET | `/api/guide/{guideId}` | 双端 | 指南详情 | P | — | `[补充]` |
| GET | `/api/driver-car-binding-relationship` | 司机 | 当前司机车辆绑定信息 | D | — | 返回 `driverId`、`carId`、车牌、车型、`qualificationStatus`、`boundAt` |
| POST | `/api/driving-info` | 司机 | 上传证件等审核信息 | D | — | 姓名、证件号、有效期、6 张图 `fileId`；提交后状态置 `PENDING`；驳回后可重提 |
| GET | `/api/driving-info` | 司机 | 查询审核状态与驳回原因 | D | — | `[补充]` 返回 `qualificationStatus`、`rejectReason`、`submittedAt`、`auditedAt` |
| GET | `/dev-api/driver-user/list` | 管理 | 司机列表 | A | — | `page/size`；筛选 `keyword`(姓名/手机号)、`qualificationStatus`、`workStatus`、`registerStart/End`；**`workStatus` 由 B 服务端聚合 C 的批量接口，不由前端二次拼装** |
| GET | `/dev-api/driver-user/detail` | 管理 | 司机详情 | A | — | 含证件、车辆、资格、工作状态、近 12 个月订单摘要（调 A） |
| PUT | `/dev-api/driver-user` | 管理 | 修改司机资料 | A | V | 不包含资格与工作状态字段 |
| PUT | `/dev-api/driver-user/status` | 管理 | 启用/禁止运营 | A | V | 入参 `driverId`、`disabled`、`reason`；禁用后必须通知 C 停止派单（事件 `driver.disabled`） |
| PUT | `/dev-api/driver-user/audit` | 管理 | 审核司机资质 | A | V | 入参 `driverId`、`result=PASS\|REJECT`、`reason`；通过后事件 `driver.approved`，C 方可允许上线 |
| PUT | `/dev-api/driver-car/bind` | 管理 | 绑定司机车辆 | A | Y | 车辆已绑定他人 → 409 `VEHICLE_BOUND_BY_OTHER`；在途订单存在时按 §5.2 约束 |
| PUT | `/dev-api/driver-car/unbind` | 管理 | 解绑司机车辆 | A | Y | 有在途订单 → 409；解绑后车辆回 `IDLE` |
| GET | `/dev-api/car/not-bind-list` | 管理 | 未绑定车辆列表 | A | — | — |
| GET | `/dev-api/car/list` | 管理 | 车辆列表 | A | — | 筛选 `plateNo`、`carType`、`cityCode` |
| GET | `/dev-api/car/detail` | 管理 | 车辆详情 | A | — | — |
| POST | `/dev-api/car` | 管理 | 新增车辆 | A | Y | 车牌号唯一；运营城市必须已开城（调 D） |
| PUT | `/dev-api/car` | 管理 | 修改车辆 | A | V | — |
| DELETE | `/dev-api/car` | 管理 | 删除车辆 | A | — | 二次确认；存在绑定司机或未完成订单 → 409 `RESOURCE_IN_USE`；历史订单保留引用（软删） |
| GET | `/dev-api/passenger-user/list` | 管理 | 乘客列表 | A | — | 筛选关键词、注册时间 |
| GET | `/dev-api/passenger-user/detail` | 管理 | 乘客详情 | A | — | 基础资料 + 历史订单组件数据（调 A 只读接口） |
| GET | `/dev-api/guide/list` | 管理 | 指南列表 | A | — | 含 `DRAFT`/`DISABLED` 全部状态 |
| GET | `/dev-api/guide/detail` | 管理 | 指南详情 | A | — | — |
| POST | `/dev-api/guide` | 管理 | 新增指南 | A | Y | 标题、内容（富文本）、适用群体必填；默认 `DRAFT` |
| PUT | `/dev-api/guide` | 管理 | 修改指南 | A | V | — |
| PUT | `/dev-api/guide/status` | 管理 | 启用/禁用指南 | A | V | 启用后对匹配群体可见 |
| DELETE | `/dev-api/guide` | 管理 | 删除指南 | A | — | 存在客户端引用时改软删，避免 404 |
| POST | `/dev-api/upload-img` | 管理 | 上传图片 | A | — | 见 §4.9 |
| PUT | `/dev-api/user/basic` | 管理 | 修改管理员资料 | A | — | 昵称、电话、邮箱；格式校验 |

### 6.3 order-service（SVC-04，A）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| POST | `/api/order/add` | 乘客 | 生成订单并呼叫司机 | P | Y | 必带 `Idempotency-Key`；入参 `quoteId`、`routeId`、起终点、`carType`；校验报价未过期、城市已开城；成功返回 `orderId`、`orderNo`、`status=1`、`version`；**建单后异步提交派单任务**，派单失败不回滚订单，返回 `dispatchStatus=FAILED` 供页面重试 |
| GET | `/api/order/current` | 双端 | 当前进行中订单 | P/D | — | 无则 `data=null`；用于"订单恢复"（需求 §3.1.1 p18—20） |
| GET | `/api/order/get-all-orders` | 双端 | 历史订单列表 | P/D | — | `statusGroup`、分页；12 个月、≤100 条 |
| GET | `/api/order/current-order-detail` | 双端 | 当前订单详情 | P/D | — | 原文语义为"当前单"；历史单请用下一行 |
| GET | `/api/order/{orderId}` | 双端 | 订单详情（按身份裁剪） | P/D/A | — | `[补充]` 乘客不见司机真实手机号全码；司机不见乘客支付明细以外的资金信息 |
| PUT | `/api/order` | 司机 | 变更订单状态 | D | V | 入参 `orderId`、`action`、`expectedVersion`；`action ∈ {ACCEPT, DEPART_PICKUP, ARRIVE_PICKUP, BOARD, ARRIVE_DEST, REQUEST_PAY, CANCEL}`；返回新 `status`/`version`；非法跃迁 409 |
| POST | `/api/order/{orderId}/cancel` | 双端 | 取消订单 | P/D | V | `[补充]` 入参 `reasonCode`、`reason`；按 §5.2 校验角色权限；成功后终止派单、通知双方 |
| GET | `/api/order/{orderId}/actions` | 双端 | 可执行动作列表 | P/D | — | `[补充]` 返回 `[{action, allowed, reason}]`，**前端按钮必须由服务端驱动**，避免两端规则漂移 |
| GET | `/dev-api/order/list` | 管理 | 订单列表 | A | — | 筛选：订单号精确、状态、时间区间（今日/本周/本月/自定义）、乘客/司机手机号模糊 |
| GET | `/dev-api/order/detail` | 管理 | 订单详情 | A | — | 行程、费用、支付/退款明细（调 D）、关联身份（调 B） |
| PUT | `/dev-api/order/status` | 管理 | 异常订单改状态 | A | V | 入参 `orderId`、`targetStatus`、`reason`（必填）；仅允许合法迁移；写审计日志；通知 C 刷新 |
| GET | `/dev-api/order/statistics` | 管理 | 订单量概览 | A | — | `[补充]` 今日/本周/本月订单数与完成率，供后台首页 |

### 6.4 pricing-service（SVC-05，D）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| GET | `/api/cities` | 双端 | 已开通城市列表 | P/D | — | `[补充]` 返回 `cityCode`、`name`、`serviceStartAt`、`carTypes`；替代直连高德 `district`（高德数据不等于开城，见 IF-03） |
| GET | `/api/forecast-price` | 乘客 | 路线距离/时长/预估价格 | P | — | 入参 `cityCode`、起终点、`carType`；内部调 C 取路线；返回 `quoteId`、`routeId`、`distanceMeters`、`durationSeconds`、`estimatedAmountFen`、`breakdown`、`ruleVersion`、`expiresAt`（10 分钟） |
| GET | `/api/quote/{quoteId}` | 乘客 | 校验/查询报价 | P | — | `[补充]` 下单前复核；过期返回 409 `QUOTE_EXPIRED` |
| GET | `/dev-api/price-rule/list` | 管理 | 开城价格规则列表 | A | — | 分页、按城市/车型筛选 |
| GET | `/dev-api/price-rule/detail` | 管理 | 规则详情 | A | — | 含起步价、起步公里、每公里价、每分钟价、规则版本 |
| POST | `/dev-api/price-rule` | 管理 | 新增城市/价格规则 | A | Y | 城市名称唯一（`cityCode`+`carType` 唯一）；价格为非负整数分，起步价 > 0；开城后 A/B/C 立即可用 |
| PUT | `/dev-api/price-rule` | 管理 | 修改规则 | A | V | **修改生成新 `ruleVersion`，不覆盖历史**；已生成订单沿用旧版本报价 |
| DELETE | `/dev-api/price-rule` | 管理 | 删除城市/规则 | A | — | 存在在途订单、运营司机或已绑定车辆 → 409（先停用后删除，软删保留统计） |

### 6.5 payment-service（SVC-06，D）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| POST | `/api/order/pay` | 乘客 | 发起订单支付 | P | Y | 入参 `orderId`、`paymentRequestId`、`channel`；校验订单 `status ∈ {6,7}`、`paymentStatus=UNPAID`、金额一致性；返回 `paymentId`、`payUrl`（沙箱）、`status=PENDING` |
| GET | `/api/pay/{paymentId}` | 乘客 | 支付结果查询 | P | — | `[补充]` 超时/未知结果必查此接口，按 `paymentId` 幂等 |
| POST | `/api/pay/notify/{channel}` | 渠道 | 支付异步通知 | 匿名+验签 | Y | `[内部语义]` 验签失败 400；重复通知返回成功但不重复入账；必须写 outbox 后通知 A |
| GET | `/api/pay/setting` | 乘客 | 获取支付设置 | P | — | 返回 `defaultChannel` |
| PUT | `/api/pay/setting` | 乘客 | 设置默认支付方式 | P | — | 枚举 `ALIPAY`/`WECHAT` |
| GET | `/api/wallet` | 司机 | 钱包概览 | D | — | `balanceFen`、`withdrawableFen`、`frozenFen`、`todayIncomeFen` |
| POST | `/api/wallet` | 司机 | 提现申请 | D | Y | 入参 `withdrawRequestId`、`amountFen`、`accountId`；`amountFen ≤ withdrawableFen`；生成 `withdrawalId`、`status=APPLIED`，余额转入冻结 |
| GET | `/api/wallet/transactions` | 司机 | 收支流水 | D | — | `[补充]` 分页、按类型/时间筛选 |
| GET | `/api/wallet/withdrawals` | 司机 | 提现记录 | D | — | `[补充]` 含状态与失败原因 |
| GET | `/api/wallet/accounts` | 司机 | 收款账户列表 | D | — | `[补充]` 银行卡脱敏返回 |
| POST | `/api/wallet/accounts` | 司机 | 绑定收款账户 | D | Y | `[补充]` 卡号加密存储，仅返回后四位 |
| DELETE | `/api/wallet/accounts/{accountId}` | 司机 | 解绑账户 | D | — | `[补充]` 有在途提现 → 409 |
| GET | `/internal/v1/stats/driver-today` | 内部 | 今日收入/完单数事实 | C | — | **本服务的唯一统计出口**：返回 `incomeFen`、`paidOrderCount`、`refundedFen`。对外的 `GET /api/bill/statistics` 由 C 汇总（见 6.6），**D 不实现该对外端点**，避免两处各算一遍 |
| PUT | `/dev-api/order/refund` | 管理 | 订单退款 | A | Y | 入参 `orderId`、`paymentId`、`refundRequestId`、`amountFen`、`reason`、`liability`；校验未退款、`amountFen ≤ 实付`、在途退款占用可退额；返回 `refundId`、`status=PROCESSING\|SUCCESS`；成功后事件通知 A |
| GET | `/dev-api/order/refund/{refundId}` | 管理 | 退款结果查询 | A | — | `[补充]` 申请≠成功，必须可查原申请 |

### 6.6 dispatch-service（SVC-07，C）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| GET | `/api/work-status` | 司机 | 获取接单状态 | D | — | 返回 `workStatus`、`operatingCityCodes`、`onlineSecondsToday`、`currentOrderId` |
| PUT | `/api/driver-user-work-status` | 司机 | 开始/结束接单 | D | V | 入参 `workStatus=ONLINE\|OFFLINE`；上线前校验 B 资格 `APPROVED` 且未禁用、已设运营城市、无未完成订单；不满足返回 409 `DRIVER_NOT_APPROVED`/`CITY_NOT_SET`/`ACTIVE_ORDER_EXISTS` |
| PUT | `/api/city/setting` | 司机 | 设置运营城市 | D | V | 入参 `cityCodes[]`；必须为 D 已开城城市，且与 B 车辆可运营城市求交；后续派单仅推送交集城市 |
| POST | `/api/point/upload` | 司机 | 上报位置 | D | Y | 入参 `orderId`(可空)、`lng`、`lat`、`collectedAt`、`seq`；乱序/过期（>60s）位置丢弃；仅接受本人令牌 |
| GET | `/api/point/track/{orderId}` | 双端 | 行程轨迹 | P/D | — | `[补充]` 按 `seq` 升序返回抽稀点（≤500 点）；越权订阅 403 |
| GET | `/api/bill/statistics` | 司机 | 今日流水/接单/在线时长 | D | — | 聚合：`todayIncomeFen`(D)、`todayOrderCount`(A，口径=当日接单数含已取消，需返回 `cancelledCount` 供核对)、`onlineSeconds`(C 自算)；金额不由本服务重算 |
| GET | `/api/dispatch/tasks/current` | 司机 | 当前派单任务 | D | — | `[补充]` 返回 `attemptId`、`orderId`、`expiresAt`、上车点；无任务 `data=null` |
| POST | `/api/dispatch/tasks/{attemptId}/reject` | 司机 | 拒单 | D | Y | 拒单后任务置 `REJECTED`，触发重派；同一 `attemptId` 重复拒单幂等 |

### 6.7 map-service（SVC-08，C）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| GET | `/api/map/districts` | 双端 | 行政区/城市列表 | P/D | — | `[补充]` 代理高德 `v3/config/district`，缓存 24h；**仅用于展示**，能否下单以 D 的开城为准 |
| GET | `/api/address/search` | 双端 | 地址搜索/模糊提示 | P/D | — | `[补充]` 入参 `keyword`、`cityCode`、`lng/lat`；返回 `name`、`address`、`lng`、`lat`、`adcode` |
| GET | `/api/route` | 双端 | 路线规划 | P/D | — | `[补充]` 入参起点终点、`strategy`；返回 `routeId`、`distanceMeters`、`durationSeconds`、`polyline`（少量抽稀点）；失败**不得返回 0 距离**，必须返回 503 `ROUTE_UNAVAILABLE` |
| GET | `/api/route/{routeId}` | 双端 | 复用已有路线 | P/D | — | `[补充]` 缓存命中，保证"地图展示、报价、订单"用同一条路线（IF-04） |

### 6.8 notify-service（SVC-09，C）

| 方法 | 路径 | 终端 | 用途 | 角色 | 幂等 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| POST | `/api/sse/ticket` | 双端 | 申请连接票据 | P/D | — | `[补充]` 一次性 ticket，60s 有效 |
| GET | `/api/connect` | 双端 | 建立 SSE 连接 | P/D | — | `ticket` 校验；`Content-Type: text/event-stream`；15s 心跳；仅推送与本人相关事件 |
| GET | `/api/close` | 双端 | 关闭连接 | P/D | — | 幂等 |
| POST | `/api/push` | 服务间 | 服务端推送入口 | 内部 | Y | 仅 `X-Internal-Token`；入参 `targets[]`、`eventType`、`orderId`、`bizVersion`、`payload`；普通终端调用 403 |

### 6.9 端点责任速查（交付节点）

| 成员 | D7 前必须可用 | D14 前 | D21 前 |
| --- | --- | --- | --- |
| A | `/api/order/add`、`/order/current`、`/order/current-order-detail` | `PUT /api/order`（接单/行程）、`/order/get-all-orders` | `/order/{id}/cancel`、`/dev-api/order/*`、支付结果落账 |
| B | `/verification-code*`、`/api/users`、`/dev-api/user/login`、`/driver-car-binding-relationship` | `/dev-api/driver-user/*`、`/driver-car/*`、`/car/*` | `/api/guide*`、`/dev-api/guide/*`、`/passenger-user/*`、`/user/*` |
| C | `/api/work-status`、`/driver-user-work-status`、`/city/setting`、`/point/upload`、`/map/*`、`/route` | `/api/connect`、`/push`、`/dispatch/tasks/*` | `/bill/statistics`、轨迹查询、重连补查完善 |
| D | `/api/cities`、`/forecast-price`、`/dev-api/price-rule/*` | `/api/order/pay`、`/pay/setting`、`/pay/{id}` | `/wallet*`、`/dev-api/order/refund`、账单出账 |

---

## 7. 内部契约清单（IF-01 — IF-18）

> 契约编号沿用《对接表》§5.2 的 IF-01—IF-16，新增 IF-17/IF-18。每项须在 `docs/api/contracts/IF-xx.md` 有独立文件（请求/响应样例、错误、超时、幂等、联调用例）。

| 编号 | 提供方 → 调用方 | 端点 / 通道 | 关键字段 | 超时 | 幂等 | 必验结果 |
| --- | --- | --- | --- | --- | --- | --- |
| IF-01 | auth → 全部 | `GET /internal/v1/auth/verify`（或网关内校验） | `userId`、`role`、`terminal`、`ver`、`exp` | 1s | — | 乘客不能操作他人订单；司机不能操作他人行程；普通身份不能调后台 |
| IF-02 | user → C/A | `GET /internal/v1/drivers/{driverId}/qualification` | `qualificationStatus`、`disabled`、`carId`、`plateNo`、`carType`、`operableCityCodes`、`qualVersion` | 1s | — | 无资格不派单/不接单；禁用/解绑与接单并发有明确处理；不得只信过期候选结果 |
| IF-03 | pricing → A/B/C | `GET /internal/v1/cities/{cityCode}/availability` | `cityCode`、`carType`、`opened`、`ruleVersion` | 1s | — | 行政区存在≠开城；删除/停用不能破坏在途订单 |
| IF-04 | map → pricing/A/page | `GET /api/route` | `routeId`、起终点、`distanceMeters`、`durationSeconds`、坐标系、生成时间 | 2s | — | 地图失败不得用 0 距离继续下单；展示/报价/订单同一路线 |
| IF-05 | pricing → order/page | `GET /api/forecast-price`、`GET /internal/v1/quotes/{quoteId}` | `quoteId`、`routeId`、`estimatedAmountFen`、`ruleVersion`、`expiresAt`、`breakdown` | 2s | — | 下单核验报价；过期/未开城/无规则明确失败；前端改金额无效 |
| IF-06 | order → 页面 | `POST /api/order/add` | 幂等键、`quoteId`、`routeId`；返回 `orderId`、`status`、`version`、报价快照 | 8s | Y | 重复点击只建一单；建单成功派单失败时返回可恢复真实状态 |
| IF-07 | order → dispatch | `POST /internal/v1/dispatch/tasks`、`DELETE /internal/v1/dispatch/tasks/{orderId}` | `orderId`、`bizVersion`、`cityCode`、上车点、`attemptId`、有效期 | 2s | Y | 重复任务去重；旧任务失效；取消后不再通知；接单最终由 A 确认 |
| IF-08 | order → C/页面 | `PUT /api/order`、`POST /api/order/{id}/cancel` | `action`、`expectedVersion`、位置引用、原因；返回新状态/拒绝原因 | 5s | V | 两司机抢单唯一成功；不能越阶段越权；A 确认取消后通知 C 停派 |
| IF-09 | dispatch → A/D/page | `POST /api/point/upload`、`GET /internal/v1/measurements/{orderId}` | `driverId`(取令牌)、`orderId`、`lng/lat`、`collectedAt`、`seq`、实际距离/时长摘要 | 2s | Y | 拒绝无权上传/订阅；乱序位置不覆盖新位置；目的地校验与计费取值可追溯 |
| IF-10 | notify → 终端 | `POST /api/push` + SSE | `eventId`、`eventType`、`orderId`、`bizVersion`、时间、最小 payload | 1s | Y | 重复消息不重复执行；断线可恢复；事件不是越权读订单的入口 |
| IF-11 | pricing → order | `POST /internal/v1/bills`、`GET /internal/v1/bills/{billId}` | `orderId`、`measurementRef`、起止时刻、实际距离/时长、`ruleVersion`；返回 `billId`、`finalAmountFen`、`breakdown`、`status` | 5s | Y | C 提交数据不触发二次出账；预估≠实付；行程结束≠结算成功；失败不得展示可支付假账单 |
| IF-12 | payment → 页面/渠道 | `POST /api/order/pay`、`GET /api/pay/{paymentId}` | `orderId`、`paymentRequestId`、`paymentId`、`amountFen`、`status`、`channel` | 10s | Y | 超时先查原支付；重复不重复扣款；网页跳转成功不算后端凭证 |
| IF-13 | payment → order | Kafka `payment.events` + `GET /internal/v1/payments/{paymentId}` 补查 | `eventId`、`orderId`、`paymentId`、`amountFen`、`result`、`confirmedAt` | 异步 | Y | D 成功而 A 超时可重投/补查；A 去重；旧事件不覆盖新事实 |
| IF-14 | payment → A/page | `PUT /dev-api/order/refund`、`GET /dev-api/order/refund/{refundId}` | `orderId`、`paymentId`、`refundRequestId`、`amountFen`、`reason`；返回 `refundId`、`status` | 10s | Y | 申请≠成功；不重复/不超额；在途退款占用额度；失败可查原申请 |
| IF-15 | order → 三端 | `GET /api/order/get-all-orders`、`/api/order/{orderId}`、`/dev-api/order/*` | 身份范围、`orderId`、分页/状态/日期、`status`+`version`、历史快照、账单引用 | 5s | — | 只见自身数据；历史不被改名改价污染；≤100 条/12 个月；三端状态一致 |
| IF-16 | payment/order/dispatch → C 汇总 | `GET /api/bill/statistics` | `driverId`(取令牌)、统计日期/时区、接单数口径、`todayIncomeFen`、`onlineSeconds` | 5s | — | 接单数不偷换为完单数；收入≠订单总价简单求和；退款后可核对；并发提现不透支 |
| IF-17 | user → dispatch（批量） | `POST /internal/v1/drivers/qualifications:batch` | `driverIds[]` → 资格、禁用、车辆、城市 | 2s | — | 管理端司机列表不产生 N+1 调用；资格变更事件最终一致 |
| IF-18 | order/dispatch → notify | Kafka `notify.events` | `eventId`、`targets`、`eventType`、`payload` | 异步 | Y | 推送失败不阻塞主流程；投递结果可查 |

### 7.1 关键链路时序

**A. 下单 → 派单 → 接单**

1. 乘客选点：`GET /api/route`（C）→ `routeId`；`GET /api/forecast-price`（D）→ `quoteId`（10 分钟有效）。
2. 乘客确认：`POST /api/order/add`（A），带 `Idempotency-Key`；A 校验 `quoteId` 未过期、城市已开城、无进行中订单 → 建单 `status=1`，写 outbox。
3. A 调用 C 的 `POST /internal/v1/dispatch/tasks`。候选司机须在线空闲、定位有效、资格通过，且车辆与司机均可在订单城市提供所选服务。按距上车点由近到远派单，司机上线补派也不设接驾距离上限。
4. C 通过 SSE 向司机推送 `ORDER_PUSH`。司机调用 `POST /api/dispatch/tasks/{attemptId}/reject` 主动拒单后，同一订单不再邀请该司机。30 秒未响应则任务转为 `EXPIRED`，冷却期内跳过该司机。两种情况均可重派，每次匹配默认最多实际邀请 3 次，详见 [IF-07](../api/contracts/IF-07.md)。
5. 司机接单：`PUT /api/order`（action=ACCEPT，`expectedVersion`）；A 原子更新 `1→2` 并写归属；**C 收到成功响应后才显示"接单成功"**；失败（他人已接/资格失效）返回 409。
6. A 发 `order.status.changed`（bizVersion+1）→ C 停派并通知乘客；乘客端刷新 `GET /api/order/current`。

**B. 行程结束 → 出账 → 支付 → 订单完成**

1. 司机点"到达目的地"：`PUT /api/order`（action=ARRIVE_DEST）→ A 校验位置（C 提供，阈值配置化，示例 500m）→ `5→6`。
2. A → `POST /internal/v1/bills`（D）：带 `measurementRef`（C 的行程事实版本）、实际距离/时长、`ruleVersion`；D 出账 `finalAmountFen`，返回 `billId`；A 落 `billId`、`billStatus=READY`。**出账失败时 `status` 保持 6 且 `billStatus=FAILED`，页面显示"结算处理中，可重试"，不得展示金额 0 的可支付账单。**
3. 司机发起收款：`PUT /api/order`（action=REQUEST_PAY）→ `6→7`；A → `POST /api/push`（PAY_REQUEST）→ 乘客端。
4. 乘客支付：`POST /api/order/pay`（D，`paymentRequestId`）→ 沙箱 `payUrl` → 渠道回调 `POST /api/pay/notify/{channel}`（验签）。
5. D 写 `t_payment=SUCCESS` + 钱包收入流水 → 发 `payment.succeeded`（outbox）→ A 消费（按 `eventId` 去重、`bizVersion` 比较）→ `7→8`，写 `paidAt`、`paymentId`。
6. A 发 `order.status.changed` → C 推送乘客/司机；D 的 `/api/bill/statistics` 与 A 的订单数在司机首页可核对。

**C. 退款（管理端）**

1. 管理端 → `PUT /dev-api/order/refund`（D），带 `refundRequestId`；D 校验 `amountFen ≤ 实付 − 已退 − 在途`。
2. D 执行渠道退款 → `PROCESSING`/`SUCCESS` → 发 `refund.succeeded` → A 更新 `paymentStatus=REFUNDED`（**不改订单 status**）、写审计。
3. 管理端页面刷新订单详情（A）与退款记录（D），二者可交叉核对；钱包侧 `REFUND_DEDUCT` 流水冲减司机收入。

---

## 8. 事件与 SSE 目录

### 8.1 Kafka 主题

| Topic | 生产方 | 消费方 | 事件类型 | 分区键 |
| --- | --- | --- | --- | --- |
| `order.events` | order | payment、dispatch、notify | `order.created`、`order.status.changed`、`order.cancelled`、`order.paid` | `orderId` |
| `payment.events` | payment | order、notify、dispatch（统计） | `payment.created`、`payment.succeeded`、`payment.failed`、`refund.processing`、`refund.succeeded`、`refund.failed` | `orderId` |
| `dispatch.events` | dispatch | order、notify | `dispatch.task.created`、`dispatch.task.rejected`、`dispatch.task.expired`、`dispatch.no_driver` | `orderId` |
| `driver.events` | user | dispatch、notify | `driver.approved`、`driver.rejected`、`driver.disabled`、`driver.unbound`、`driver.car.bound` | `driverId` |
| `notify.events` | order/payment/dispatch | notify | 任意需推送事件（统一转发） | `targetUserId` |
| `*.DLT` | 各消费组 | 人工 | 消费失败 3 次后转死信 | 原键 |

约定：`eventVersion` 从 1 起，破坏性变更才 +1；消费端必须容忍**未知新增字段**，不得因未知字段反序列化失败。

### 8.2 SSE 事件（推给终端的最终形态）

| eventType | 触发 | payload 最小字段 | 终端动作 |
| --- | --- | --- | --- |
| `CONNECTED` | 连接建立 | `connectionId`、`serverTime` | 触发一次全量补查 |
| `ORDER_STATUS` | 订单状态变更 | `orderId`、`status`、`statusCode`、`bizVersion`、`occurredAt` | 若 `bizVersion` > 本地版本则刷新订单 |
| `ORDER_PUSH` | 新派单任务 | `attemptId`、`orderId`、`origin`、`dest`、`distanceMeters`、`estimatedAmountFen`、`expiresAt` | 弹窗+铃声，`expiresAt` 倒计时 |
| `DRIVER_LOCATION` | 司机位置更新（仅订单关联乘客） | `orderId`、`lng`、`lat`、`collectedAt` | 仅移动标记，不改订单状态 |
| `PAY_REQUEST` | 司机发起收款 | `orderId`、`billId`、`finalAmountFen` | 跳转支付页/弹窗 |
| `PAY_RESULT` | 支付结果 | `orderId`、`paymentId`、`status` | 刷新订单，展示成功/失败 |
| `HEARTBEAT` | 15s | `serverTime` | 无需处理（保活） |

**断线恢复**：客户端重连后必须调 `GET /api/order/current`（或对应详情）恢复真实状态，**不得依赖补发的历史事件**；服务端不保证事件不丢，只保证"可补查"。

---

## 9. 错误码与 HTTP 映射

| HTTP | 含义 | 业务码（示例） | 客户端处理 |
| --- | --- | --- | --- |
| 200 | 成功（含幂等重放） | `0` | 正常渲染；`data.replayed=true` 时不重复提示 |
| 400 | 参数/格式错误 | `INVALID_PARAM`、`PHONE_INVALID`、`NICKNAME_INVALID`、`FILE_TYPE_UNSUPPORTED`、`FILE_TOO_LARGE` | 字段级提示，保留用户输入 |
| 401 | 未认证/令牌失效 | `UNAUTHENTICATED`、`TOKEN_EXPIRED`、`TOKEN_REVOKED` | 清令牌，跳登录 |
| 403 | 已认证但无权 | `FORBIDDEN`、`RESOURCE_NOT_OWNED`、`SUBSCRIBE_FORBIDDEN` | 提示无权，不重试 |
| 404 | 资源不存在 | `ORDER_NOT_FOUND`、`RESOURCE_NOT_FOUND`、`QUOTE_NOT_FOUND` | 提示并返回列表 |
| 409 | 状态/并发/幂等冲突 | `ORDER_STATE_CONFLICT`、`ORDER_ALREADY_ACCEPTED`、`VERSION_CONFLICT`、`ACTIVE_ORDER_EXISTS`、`QUOTE_EXPIRED`、`CITY_NOT_OPEN`、`OUT_OF_SERVICE_AREA`、`DRIVER_NOT_APPROVED`、`DRIVER_DISABLED`、`VEHICLE_BOUND_BY_OTHER`、`CANCEL_NOT_ALLOWED`、`PAYMENT_ALREADY_PAID`、`REFUND_EXCEEDS_PAID`、`WITHDRAW_INSUFFICIENT`、`IDEMPOTENT_IN_PROGRESS`、`RESOURCE_IN_USE` | 展示原因 + 刷新数据；`VERSION_CONFLICT` 必须刷新后重新决策 |
| 422 | 业务规则不满足（可读） | `AMOUNT_OUT_OF_RANGE`、`DRIVER_TOO_FAR`、`SETTLEMENT_REQUIRED`、`NO_DRIVER_AVAILABLE`、`CITY_NOT_SET` | 提示可操作的下一步 |
| 429 | 限流 | `RATE_LIMITED`、`VERIFY_CODE_TOO_FREQUENT` | 倒计时重试 |
| 500 | 服务内部错误 | `INTERNAL_ERROR` | 展示 traceId，提供重试 |
| 502/503 | 依赖不可用 | `UPSTREAM_UNAVAILABLE`、`MAP_UNAVAILABLE`、`ROUTE_UNAVAILABLE`、`PAYMENT_CHANNEL_ERROR` | 降级提示；**不得展示为"操作成功"** |
| 504 | 依赖超时 | `UPSTREAM_TIMEOUT`、`PAYMENT_UNKNOWN` | 转"处理中"+ 查询入口 |

补充规则：

- `PAYMENT_UNKNOWN` 专用于"渠道未返回明确结果"：前端必须显示"支付结果确认中"，并通过 `GET /api/pay/{paymentId}` 轮询（间隔 2s，最多 15 次）。
- 所有 4xx/5xx 响应体结构一致，`message` 为**可直接展示给用户的中文**，`code` 供程序判断；二者不可混用（禁止把 `ORDER_STATE_CONFLICT` 直接弹给用户）。
- 错误信息不得泄露内部表名、SQL、堆栈、密钥。

---

## 10. 交付、评审与变更

### 10.1 契约交付物（每个服务一套）

1. `docs/api/<service>.yaml`：OpenAPI 3.0，覆盖本文该服务全部端点（含示例与错误）。
2. `docs/api/contracts/IF-xx.md`：跨服务契约，双方签字（Issue 评论即可）。
3. Mock：`prism mock docs/api/<service>.yaml` 或 WireMock，**Mock 与真实服务同契约**，调用方先接 Mock 不算联调完成。
4. 测试数据构造脚本 + 可重放请求（curl/HTTP 文件）。

### 10.2 评审门禁

| 变更类型 | 需要谁确认 | 是否阻塞合并 |
| --- | --- | --- |
| 新增字段（可选、向后兼容） | 提供方 + 主要调用方 | 否（记录即可） |
| 新增端点 | 提供方 + 调用方 | 是（调用方确认可用） |
| 删除/改名/改类型/改单位/改枚举语义 | 提供方 + **全部**调用方 + A 汇总 | 是（须附迁移方案） |
| 状态机/取消规则/资金规则变更 | A + D + C + B | 是（须更新 §5 与本文件版本号） |
| 路径或鉴权方式变更 | 全部 + 复核发布人 | 是 |

### 10.3 变更记录

| 版本 | 日期 | 变更 | 影响 | 确认人 |
| --- | --- | --- | --- | --- |
| v1.0 | 2026-11-29 | 首版：服务目录、统一约定、端点清单、IF-01—IF-18、事件目录、错误码 | 全项目 | 待四人评审签字 |

### 10.4 待确认事项（与接口相关，未定前按本文默认实现）

| 编号 | 事项 | 默认口径 | 决策人 | 期限 |
| --- | --- | --- | --- | --- |
| Q-01 | 支付方式：虚拟账户 / 第三方 / 支付宝沙箱三处表述不一致 | 统一走**支付宝沙箱 + 内部虚拟余额**双通道，`channel` 枚举保留三者 | D 提交教师 | D3 |
| Q-02 | 建单时点：看路线是否生成草稿 | **呼叫时创建正式订单**，报价阶段只生成 `quoteId` | A+C | D3 |
| Q-03 | 取消权限：乘客/司机/管理员分状态规则 | 按 §5.2 建议表 | A+C+D | D3 |
| Q-04 | 退款状态表示：是否新增订单状态数字 | **不新增**，退款状态独立于 `t_refund` | A+D | D3 |
| Q-05 | 未支付 30 分钟是否自动关闭（《概要》与需求冲突） | **不自动关单**，仅提醒 + 标记异常 | A+D | D5 |
| Q-06 | 位置校验阈值（起点/终点） | 配置化，起点 500m、终点 500m 为初值，可按城市覆盖 | A+C | D7 |
| Q-07 | 今日统计口径：接单数是否含取消、流水是实收还是扣佣后 | 接单数含取消并单列 `cancelledCount`；流水=实收 | C+A+D | D7 |
| Q-08 | 表名/服务名是否与教师 SQL 一致 | 本文表名为建议值，对齐后回填 §3 | 四人 | D3 |
| Q-09 | 响应包装是否沿用教师工程既有结构 | 沿用则登记映射，`code` 成功语义不变 | B | D3 |
| Q-10 | 证件 OCR 是否必做 | 不做自动 OCR，人工审核 + 照片清晰度校验 | B 提交教师 | D5 |

---

## 附录 A 教师原文接口 → 本项目映射

### A.1 教师《概要》§6.1 运行模块 → 本项目服务

| 原文模块 | 本项目服务 | 说明 |
| --- | --- | --- |
| 验证码服务 | `auth-service` | 合并登录/令牌 |
| 乘客端服务 / 司机端服务 | `user-service` + 各域服务 | 原文按终端分服务，本项目按业务域分；避免同一业务逻辑两处实现 |
| 价格服务 | `pricing-service` | 含开城、规则、报价、账单 |
| 地图服务 | `map-service` | 高德适配 |
| 订单服务 | `order-service` | 状态机唯一写入口 |
| 运维管理服务 | 分散至 B/A/D 各域的 `/dev-api` 端点 | 原文明细不足以支撑单一服务；后台为前端聚合 |
| 消息推送服务 | `notify-service` | SSE |
| 第三方支付系统服务 | `payment-service` | 沙箱适配 |
| 订单匹配 | `dispatch-service` 内 `DispatchEngine` | 未独立部署，契约不受影响 |

### A.2 原文路径瑕疵与实施路径

| 原文 | 问题 | 实施路径 | 备注 |
| --- | --- | --- | --- |
| `/api/driver-car /unbind` | 路径含空格 | `/dev-api/driver-car/unbind` | 保留语义，修正格式 |
| `http:/host:port/api/order/current-order-detail` | 缺斜杠、非 HTTPS | `https://{host}/api/order/current-order-detail` | 统一 HTTPS |
| `/api/driver-user-work-status` | 疑似遗漏层级（原文 §5.3 提及"工作状态路径有排版遗漏"） | 保留原文路径，同时在 yaml 中标注 `deprecated` 备选 | 待与教师工程核对 |
| 乘客 `PUT /api/user/phone` vs 司机 `POST /api/user/phone` | 方法不一致 | 均按原文保留（终端隔离，不冲突） | 统一文档登记，不改 |
| `/api/*` 与 `/dev-api/*` 同名路径 | 三端可能冲突 | 网关按前缀 + 角色路由；`/dev-api` 仅 ADMIN | 见 §4.1 |
| `/api/users` vs `/dev-api/user/info` | 语义相近 | 前者=当前登录用户（双端），后者=管理员信息 | 不合并 |
| 高德 `restapi.amap.com/v3/config/district` 直连 | 前端直连第三方、暴露 key、无开城语义 | 改为 `GET /api/map/districts` 代理 + `GET /api/cities` 开城判断 | 安全与业务双重原因 |

### A.3 原文接口索引完整性说明

教师《需求》§5.1—5.3 与《概要》§5.1—5.3 仅给出"方法 + 路径 + 一句话用途"，**不含请求/响应字段、错误码、幂等语义**。本文 §4、§6、§9 即为其补齐部分；凡本文新增字段，均以"不改变原文路径与用途"为前提，属实现层补充，不构成需求变更。

---

## 附录 B 一分钟自检清单（提交 PR 前）

- [ ] 新增端点是否已登记到本文 §6 与对应 `docs/api/*.yaml`？
- [ ] 请求是否有 `Idempotency-Key` 或 `expectedVersion`（写操作）？
- [ ] 金额是否用 `*Fen` 整数？距离米、时长秒、坐标 GCJ-02 且经度在前？
- [ ] 是否从令牌取 `userId`，而非信任入参？
- [ ] 是否做了资源归属校验（不只是角色校验）？
- [ ] 失败是否返回 §9 中的业务码，而非裸 500 或"成功但无数据"？
- [ ] 状态变更是否只经 `order-service`，且写了 `action_log`？
- [ ] 跨服务写是否改为"调用接口 / 发事件 + outbox"？
- [ ] 日志是否含 `traceId` 且未打印敏感字段？
- [ ] 是否补了契约文档与可重放请求样例？
