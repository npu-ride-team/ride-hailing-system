# C 侧设计说明：地图 / 调度 / 推送

> **历史设计（2026-12 已收敛）**：本文描述三服务阶段的边界与取舍。当前交付为模块化单体，
> 三个模块仍在 `backend/src/main/java/com/rh/{dispatch,map,notify}`，但共用 :8080、同库、同进程；
> 运行方式以仓库根 `README.md` 为准。

| 项 | 内容 |
| --- | --- |
| 文档编号 | DOC-DESIGN-C-001 |
| 版本 | v1.0（Phase 1 实现） |
| 更新日期 | 2026-11-29 |
| 责任人 | C（地图定位、路线、派单、司机工作状态、位置上报、消息推送） |
| 上位文档 | `docs/design/service-catalog.md`（接口与端口唯一权威） |

## 1. 服务边界

| 服务 | 端口 | 数据表 | 独占写入 | 说明 |
| --- | --- | --- | --- | --- |
| dispatch-service | 8093 | t_driver_work_status / t_driver_location / t_dispatch_task / t_driver_online_duration / t_event_outbox | 司机工作状态、运营城市、位置轨迹、派单任务、在线时长 | 含 `DispatchEngine`（不单独部署） |
| map-service | 8094 | t_route_cache | 路线缓存 | 高德适配 + 缓存 + 失败降级 |
| notify-service | 8095 | t_notify_event / t_notify_delivery | SSE 连接与投递记录 | 单实例内存连接表 |

跨域只读一律走接口，不跨库 JOIN（INV-04）。C 的三个服务共用一套 `rh-web3` 横切（traceId、统一异常、身份解析、内部令牌）。

## 2. 为什么不用网关 / Nacos / Kafka（Phase 1 的取舍）

| 缺省 | 替代 | 代价 | 何时切换 |
| --- | --- | --- | --- |
| 网关（B 负责） | 前端 Vite 按路径前缀分表代理到三个服务 | 路径表需人工维护；`/api/order/pay` 必须排在 `/api/order` 前 | gateway 就绪后只填 `VITE_API_GATEWAY` |
| 注册中心 | `rh.deps.*.base-url` 写死 + 环境变量覆盖 | 无自动发现与负载均衡 | 单实例演示足够 |
| Kafka | `t_event_outbox` + 300ms 定时 relay（HTTP 投递，指数退避，8 次转死信） | 秒级延迟；需自建死信处理 | 切换时只换 relay 的发送通道，payload 不变 |
| Redis（可选） | 司机 GEO、序号 CAS、ticket、节流 | 无 Redis 时自动退化：GEO→MySQL 查询、序号→数据库唯一索引、节流→不节流 | 已实现全部降级路径 |

## 3. 关键时序

### 3.1 上线 → 派单 → 接单

```
司机端                dispatch                notify             mock/真实 A/B/D
  │ PUT work-status ────▶│
  │                     ├─ B 资格 APPROVED?（fail closed）
  │                     ├─ 已设运营城市？
  │                     ├─ A 当前订单为空？
  │                     ├─ UPDATE ... version=? → ONLINE + 开在线会话 + GEOADD
  │◀── 200 {workStatus:ONLINE,version} ─┤
  │                                         │
A 建单 ── POST /internal/v1/dispatch/tasks ─▶│
  │                                         ├─ 同城合格司机按距上车点由近到远排序
  │                                         ├─ INSERT task (UNIQUE order_id+active_flag)
  │                                         └─ outbox ORDER_PUSH ──▶ notify ──SSE──▶ 司机端
  │                                         
司机点接单 ── PUT /api/order(ACCEPT) ──▶ A（A 原子确认 1→2）
A 回调 ── DELETE /internal/...?reason=ACCEPTED ──▶ dispatch：任务 ACCEPTED，司机 BUSY
```

要点：
- **接单成功与否由 A 决定**，C 只在收到回调后改 `BUSY`；C 不提供"接单"端点，避免两处改订单。
- 建单与推送分离（outbox），推送失败不影响订单创建。
- 当前单体按 [IF-07](../api/contracts/IF-07.md) 筛选在线空闲、位置有效且符合城市、资格与车型要求的司机。初次派单、重派和司机上线或更新定位触发的补派均无接驾距离上限。
- Redis GEO 默认预查上车点周围 3 公里。数据库复核后不足一批（默认 20 人）或 Redis 不可用时，查询全城并重新排序。整批司机都被占用时继续查下一批。
- 每次匹配默认最多发出 3 次邀请，跳过被占用的候选不占轮次。拒单后排除该司机，30 秒未响应则任务转为 `EXPIRED`，冷却期内跳过该司机。两种情况均按距离顺序尝试下一位。

### 3.2 位置 → 轨迹 → 行程事实

```
司机端（5s/15s）──POST /api/point/upload(seq)──▶ dispatch
    ├─ 采集时间 >60s → STALE
    ├─ Redis Lua: seq 必须递增 → 否则 SEQ_OUT_OF_ORDER(lastSeq)
    ├─ INSERT (driver_id,seq) UNIQUE（幂等）
    ├─ UPDATE work_status.last_fix → GEOADD（多城市）
    └─ 有 orderId：节流 3s → outbox DRIVER_LOCATION → 该单乘客

A（到达校验）/ D（计费）──GET /internal/v1/measurements/{orderId}──▶ dispatch
    返回距离/时长/首末点/点数/measurementRef
```

## 4. 数据模型要点

| 表 | 关键约束 | 为什么 |
| --- | --- | --- |
| t_driver_work_status | PK(driver_id)；`version` 乐观锁；JSON 存运营城市 | 一个司机一行，避免"多端各存一份状态" |
| t_driver_location | `UNIQUE(driver_id, seq)` | 唯一的乱序/重复最后防线 |
| t_dispatch_task | `UNIQUE(order_id, active_flag)`（生成列，终态为 NULL） | 一单只能有一个有效任务，靠数据库而非应用自觉 |
| t_driver_online_duration | `UNIQUE(driver_id, open_flag)` | 一人最多一个未结束在线会话 |
| t_event_outbox | `UNIQUE(event_id)`；`idx(status,next_retry_at)` | 至少一次投递 + 可重试 |
| t_route_cache | `UNIQUE(route_key)`、`UNIQUE(route_id)` | 同一路线同一 routeId |
| t_notify_event | `UNIQUE(event_id)` | 推送幂等 |
| t_notify_delivery | `UNIQUE(event_id,user,role)` | 每个目标一行，能回答"到底推没推出去" |

时间口径：`DATETIME(3)` 存 **UTC**（JDBC `connectionTimeZone=UTC`），"今日"在 Java 用 `Asia/Shanghai` 算日界，禁止 SQL `CURDATE()`。

DDL 唯一权威来源：各服务 `src/main/resources/db/migration/V*.sql`（Flyway）。`database/bootstrap/` 只建库建账号。

## 5. 前端结构

```
frontend/
├─ vite.proxy.ts          三端共用代理表（最长前缀优先）
├─ packages/tokens        滴滴风格设计变量 + 金额/状态格式化
├─ packages/api           http 封装、错误映射、SseClient
├─ packages/map           amap-jsapi-loader、MapCanvas（含降级）
├─ packages/ui-mobile     RhButton/RhSheet/RhCountdown/OrderPushSheet/...
├─ driver/       :5174    C 主力：工作台、接驾/行程、运营城市、实时日志
├─ passenger/    :5173    C 的地图选点/路线；下单支付页面由 A/D 挂载
└─ admin/        :9528    公共布局壳 + 派单监控；其余页面由 A/B/D 挂载
```

路由挂载约定：`import.meta.glob('../features/**/routes.ts')` 自动收集，各成员只新增自己的 `features/<owner>-<domain>/routes.ts`，不改公共 router。

司机工作台阶段由服务端事实派生：`BOOT → OFFLINE → IDLE → PUSHED → PICKUP → ARRIVED → TRIP → SETTLE → DONE`。按钮只信服务端动作，失败不乐观推进。

## 6. 可观测与排障

| 观测点 | 位置 | 用途 |
| --- | --- | --- |
| traceId / requestId | 所有响应头与日志 | 用户报障定位 |
| `GET /api/dispatch/monitor` | dispatch（ADMIN） | 在线司机、任务分布、outbox 积压/死信 |
| `GET /api/notify/stats` | notify | SSE 连接数与在线用户 |
| `/realtime` 页面 | 司机端 | 连接状态、重连次数、事件流水（可导出） |

排障顺序（SSE 收不到）：ticket 是否成功 → `/api/connect` 是否 200 且 `text/event-stream` → `t_notify_delivery` 是否 `OFFLINE` → 代理是否关闭缓冲。

## 7. 与队友的契约缺口（不阻塞 Phase 1）

| 编号 | 事项 | 建议 | 对方 |
| --- | --- | --- | --- |
| G1 | 接单/取消后停派 | `DELETE /internal/v1/dispatch/tasks/{orderId}?reason=` | A |
| G2 | 派单终态回写 | A 增 `dispatch-result` 端点 | A |
| G3 | 今日接单数 | A 增 `stats/driver-today` | A |
| G4 | 到达校验位置 | `measurements` 增加 `lastPoint`（已实现） | A |
| G5 | 批量资格 | `qualifications:batch`（已实现调用） | B |
| G6 | 身份来源 | `rh.auth.mode=dev-headers` ↔ `gateway` | B |

## 8. 已知偏差与理由

| 计划 | 实际 | 理由 |
| --- | --- | --- |
| 每服务复制一份 Web 横切 | 抽成 `rh-web3`（仅 C 的三个 Boot 3 服务依赖） | 三份重复会漂移；`rh-common` 仍零依赖、`--release 17`，不影响 B 的 Boot 2.7 |
| 移动端用 Vant 4 | 自研 `ui-mobile` 组件 | 滴滴风格需要深度定制，Vant 主题覆盖成本高于自研；同时减少一个依赖 |
| 管理端用 Element Plus | 自研管理端布局壳（本期只有监控页） | 目前仅一个页面，引入 1MB 依赖不划算；B/D 建页面时可按需引入 |
| 契约 Mock 写在 Java 服务内 | 独立 Node 服务 `tools/contract-mock` | 浏览器与后端必须看到同一份订单状态，进程内 Mock 做不到 |

## 9. 后续阶段

- **Phase 2**：~~乘客端地图选点/路线确认/车辆跟踪~~（2026-12-19 已实现，见 `docs/testing/c-acceptance.md` §8）、轨迹越权用例（已补 `DispatchReassignTest`）、route 缓存命中验证（V8-4）。
- **Phase 3**：~~拒单重派~~、~~30s 过期重派~~、~~`NO_DRIVER_AVAILABLE` 回写~~、~~今日统计聚合~~（2026-12-19 已实现 `/api/bill/statistics`，历史验收见 `c-acceptance.md` §8，现行派单规则见 §3.1）。
- **Phase 4**：网关与真实服务联调、nginx SSE 代理、镜像与 compose、OpenAPI 定稿、T02/T04/T05/T10 自动化。
