# C 侧验收用例与执行记录

> **历史记录**：V1—V11 在微服务形态下执行通过。2026-12 收敛为模块化单体后，接口契约不变，
> 但端口统一为 :8080、数据库统一为 `ride`；其中接单/行程链路已用真实订单复验，见根 README。
> 第 8 节保留旧版分档派单的实测记录。现行同城派单规则与待验场景见第 9 节。

| 项 | 内容 |
| --- | --- |
| 文档编号 | DOC-TEST-C-001 |
| 版本 | v1.1（全量执行） |
| 首版 | 2026-11-29（仅装配层验证） |
| 本轮执行 | 2026-12-05 15:00—15:12（Docker 全栈，MySQL 8 + Redis 7 真实落库） |
| 环境 | Windows 11、JDK 21、Docker 29.9.3、Compose v5.7.1、高德 Web 服务（真实 Key） |
| 结论 | **V1—V11 全部通过**；过程中发现并修复 4 个缺陷（见 §0） |

## 0. 本轮验证发现并修复的缺陷

| # | 现象 | 根因 | 修复 |
| --- | --- | --- | --- |
| D1 | 收车（`PUT work-status OFFLINE`）返回 500 | `Times.toDb(null)` 抛 NPE —— 收车要把 `online_since` 置空 | `Times.toDb/toDb(OffsetDateTime)` 允许 null；SQL 参数改用 `SqlParameterValue(Types.TIMESTAMP, null)` |
| D2 | `GET /api/connect` 返回 500 JSON，SSE 完全建不起来（推送全部记为 offline） | 返回 `ResponseEntity<SseEmitter>` 被 `HttpEntityMethodProcessor` 当普通消息体，报 "No converter for SseEmitter" | 返回类型改为 `SseEmitter` 本身；失败分支手写 JSON 并返回 null；响应头改由 `HttpServletResponse` 设置 |
| D3 | 同一路线第二次请求 `cached=false` | 缓存里存的是**上一次的响应**（含 `cached=false`），命中时原样返回 | `readCache` 命中后强制 `cached=true` |
| D4 | 无数据时响应里 `data` 字段整个消失 | 全局 `NON_NULL` 把 null 也吞掉，与契约"data 显式为 null"不符 | `rh-web3` 加 Jackson mixin，只对 `ApiResponse.data` 强制 ALWAYS，`details` 等仍省略 |

> D1 与 D2 都是"快乐路径能跑、真实入口必炸"的类型：D1 影响司机最高频动作（收车），D2 会让整条实时链路
> 静默失效（推送结果全为 `OFFLINE`，看起来像"没人在线"）。这正是首轮"只做装配验证"漏掉的部分。

## 1. 装配与接口契约

| 编号 | 用例 | 期望 | 实测 | 结论 |
| --- | --- | --- | --- | --- |
| V0-1 | 后端构建 | 6 模块 BUILD SUCCESS | 通过（含三服务镜像构建） | ✅ |
| V0-2 | 三端前端构建 | driver/passenger/admin 均产出 | 通过 | ✅ |
| V0-3 | 三服务启动 | `Started *Application`，health 含 db+redis | `/actuator/health` 三服务均 UP，db/redis UP | ✅ |
| V0-4 | 未携带身份头 | 401 `UNAUTHENTICATED` + traceId | 一致 | ✅ |
| V0-5 | 内部接口缺令牌 | 404 `RESOURCE_NOT_FOUND` | 一致 | ✅ |
| V0-6 | SSE 无票据 | 401 `SSE_TICKET_INVALID`（JSON） | 一致 | ✅ |
| V0-7 | 终端调 `/api/push` | 403（先鉴权后校验，不泄露字段结构） | 一致 | ✅ |
| V0-8 | 无数据成功响应 | `"data": null` 且不出现 `details` | 一致（修复 D4 后） | ✅ |
| V0-9 | 参数校验失败 | 400 + `details:[{field,message}]` + `data:null` | 一致 | ✅ |
| V0-10 | 时间格式 | `2026-12-05T15:0x:xx+08:00` | 一致 | ✅ |

## 2. 真实高德接入

| 编号 | 用例 | 结果 |
| --- | --- | --- |
| V8-1 | 城市列表 | 390 个城市，含北京/上海/天津/重庆（修复直辖市缺失后） |
| V8-2 | 地址搜索 | `keyword=国贸` 返回「国贸(地铁站)」等，含经纬度/adcode |
| V8-3 | 路线规划 | 国贸→三里屯 `4086m / 1216s`，polyline 有效 |
| V8-4 | 缓存复用 | 冷 `cached=false` → 热 `cached=true`，`routeId` 不变；`GET /api/route/{id}` 200；不存在 → 404 `ROUTE_NOT_FOUND`；`t_route_cache` 落库（AMAP） |

## 3. 落库用例（V1—V11）

| 编号 | 场景 | 实测结果 |
| --- | --- | --- |
| V1 | 服务启动与建表 | Flyway 建出 rh_dispatch 6 表 / rh_map 2 表 / rh_notify 3 表，`flyway_schema_history` 成功 | ✅ |
| V2 | 上线四项校验 | D002 未提交→409 `DRIVER_NOT_APPROVED`；D003 审核中→409；D004 禁用→409 `DRIVER_DISABLED`；D005 无车→409「尚未绑定车辆」；D001 未设城市→422 `CITY_NOT_SET`；设城市后 `effective=[110100,310100]`、`ignored=[330100:CAR_TYPE_UNSUPPORTED, 440300:CITY_NOT_OPEN]`；出车→200 ONLINE；重复出车→200 幂等；过期 version→409 `VERSION_CONFLICT` 带 `currentStatus/currentVersion`；收车→200，`onlineSince` 清除、在线时长结算 | ✅ |
| V2+ | BUSY 时出车 | 409 `ACTIVE_ORDER_EXISTS` + `data.orderId` | ✅ |
| V2+ | GEO 索引 | `GEOPOS geo:drivers:110100 D001` 返回正确坐标 | ✅ |
| V3 | 派单推送 | 建单后 ≤1s：`event:CONNECTED`（含 connectionId）→ `HEARTBEAT` → `ORDER_PUSH`（attemptId/origin/dest/distance/预计金额/expiresAt 齐全）；`tasks/current` 显示 `PUSHED`、`expiresInSeconds=25` | ✅ |
| V4 | 接单与停派 | A 返回 200（订单 1→2）→ A 回调 `DELETE?reason=ACCEPTED` → 任务 `ACCEPTED`、司机 `BUSY` 且 `currentOrderId=o_1002` | ✅ |
| V5 | 接单冲突 | 错误版本→409 `VERSION_CONFLICT`（任务仍 `PUSHED`，不被假接单改写）；他人先接→409 `ORDER_ALREADY_ACCEPTED` + `driverId` | ✅ |
| V6 | 行程推进 | 2→3→4→5→6 每步 200 且 version+1；状态 6 再 `BOARD`→409 `ORDER_STATE_CONFLICT`；支付完成回调 `COMPLETED` 后司机回 `ONLINE`、任务保留 `ACCEPTED` | ✅ |
| V7 | 位置与轨迹 | `accepted=true,lastSeq=n`；seq 回退→`SEQ_OUT_OF_ORDER,lastSeq=3`；5 分钟前采集→`STALE`；乘客/司机查轨迹 200（2 点、701m、5s）；无关乘客→403 `SUBSCRIBE_FORBIDDEN`；`measurements` 返回 `measurementRef=o_1002:2:3`；带单号上报触发乘客侧 `DRIVER_LOCATION`（按订单 3s 节流） | ✅ |
| V8 | 地图 | 见 §2 | ✅ |
| V9 | SSE 断线重连（服务端侧） | 重启 notify：客户端流中断（curl exit 18）；`connections` 由 1→0→1；新 ticket 重连成功并重新收到 `CONNECTED`。客户端退避（1/2/4/8/15/30s）+ 重连补查由 `SseClient` 实现，需在 `/realtime` 页人工观察 | ✅（服务端） |
| V10 | ticket 单次消费 | 首次 200 `text/event-stream`；同一 ticket 第二次→401 `SSE_TICKET_INVALID` | ✅ |
| V11 | 30s 超时 | 造单后不操作，30s 后任务 `EXPIRED`；`tasks/current` 返回 `data:null` | ✅ |

## 4. 附加验证

| 项 | 结果 |
| --- | --- |
| 拒单 | `POST .../reject` → 200 `{reassigned:false, closed:true}`，任务 `REJECTED`；他人拒单→403 `RESOURCE_NOT_OWNED` |
| outbox | 7 条事件全部 `SENT`，`pending=0 sending=0 dead=0` |
| 管理端监控 | ADMIN → 200（onlineDrivers=1，任务分布、outbox 统计）；DRIVER → 403 |
| 三端代理表 | 经 `:5174`：`/api/work-status`、`/api/dispatch/*`→8093；`/api/route`→8094；`/api/sse/ticket`→8095；`/api/cities`、`/api/order/*`、`/__mock__/*`→18080，7 条全部 200 |
| SSE 经代理 | 过 `:5174` 建连 18s 内收到 `CONNECTED` + 2 次 `HEARTBEAT`（未被代理缓冲） |

## 5. 已知未实现 / 后续事项

- ~~拒单后自动重派与半径递增（3km→5km→8km，≤3 轮）~~、~~30s 过期重派~~：已于 2026-12-19 实现，见 §8。
- ~~`GET /api/bill/statistics` 今日统计聚合~~：已于 2026-12-19 实现，见 §8。
- ~~乘客端下单/等待/车辆跟踪页面~~：已于 2026-12-19 实现，见 §8。
- 仍待完成：OpenAPI 文件、Playwright 自动化；网关联调（B）；`NO_DRIVER` 的跨服务契约（G2）若拆回多进程需补 A 侧 `dispatch-result` 端点。

## 6. 复现命令

```bash
# 一键全栈（容器内跑后端与三端）
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build
```

重置到干净状态（只清 C 的 8 张表 + 缓存 + 替身，不动表结构）：

```sql
DELETE FROM rh_dispatch.t_dispatch_task; DELETE FROM rh_dispatch.t_driver_location;
DELETE FROM rh_dispatch.t_event_outbox; DELETE FROM rh_dispatch.t_driver_online_duration;
DELETE FROM rh_dispatch.t_driver_work_status; DELETE FROM rh_map.t_route_cache;
DELETE FROM rh_notify.t_notify_delivery; DELETE FROM rh_notify.t_notify_event;
```

```bash
docker exec rh-redis redis-cli FLUSHDB
curl -X POST localhost:18080/__mock__/reset
```

可重放请求：`tools/http/vertical-slice.http`、`map.http`、`notify.http`。

## 7. 模块化单体复验（2026-12-05）

收敛后不再用 contract-mock，也不手工改库。新增 `UnifiedFlowTest` 固化以下链路，实测通过：

| 项 | 结果 |
| --- | --- |
| 后端构建 | `mvn -f backend/pom.xml verify`，共 21 个测试通过 |
| 统一入口 | 仅 `:8080`；三端经 `:5173/:5174/:9528` 代理均返回 200 / health UP |
| 身份 | 真实注册/登录令牌同时用于 A/B/D 接口与 C 的 `AuthContext`，令牌优先于 X-Dev 头 |
| 订单 | 造单写入 `ride_orders`，C 读取同一行；状态码在 `LocalOrderPort` 映射为 1—9 |
| 派单 | `POST /__mock__/order` 真实调用 `DispatchEngine`，候选、任务、outbox 均落 `ride` 库 |
| 行程 | ACCEPT → DEPART_PICKUP → ARRIVE_PICKUP → BOARD → ARRIVE_DEST → REQUEST_PAY，最终 status=7 |
| SSE | ticket → `/api/connect` 收到 `CONNECTED`，3s 探测正常保持；Redis 缺失时 ticket 退回进程内 |
| 数据库 | H2（本地）与 MySQL 8（容器）均建表、派单、接单成功 |
| 部署 | `backend/Dockerfile` 构建成功；Compose 中仅一个后端容器 `rh-c-dev-backend-1` |

复现：

```bash
mvn -B -f backend/pom.xml verify
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build
```

可重放请求：`tools/http/unified-flow.http`。

> 第 6 节中的三 schema、8080/8093/8094/8095 和 contract-mock 命令是收敛前记录，勿再执行。

## 8. 2026-12-19 补齐：多轮重派、乘客下单与跟踪、今日统计

> 自动回归：`backend/src/test/java/cn/npu/ride/DispatchReassignTest.java`（3 个用例）。
> 环境：本地 H2 测试库（`dispatch_reassign_test`）+ Redis 可选；`mvn -B -f backend/pom.xml verify` 共 25 个测试全部通过，`frontend` 三端 `npm run build` 通过。

| 编号 | 场景 | 实测结果 | 结论 |
| --- | --- | --- | --- |
| C03-1 | 拒单重派 | 三名在线司机分别位于上车点 0km、约 4km、约 7km；第 1 轮派最近司机，拒单后第 2 轮按 5km 档派给 4km 司机，再拒单后第 3 轮按 8km 档派给 7km 司机；已拒司机不再收到同一单任务 | ✅ |
| C03-2 | 最大轮次 | 第 3 轮拒单后返回 `reassigned=false, closed=true`；任务全部 `REJECTED`、无有效任务；订单事件写入 `NO_DRIVER_AVAILABLE`（订单保持 `WAITING`，不置失败终态） | ✅ |
| C03-3 | 30s 超时重派 | 过期任务由 `DispatchTimeoutJob` 置 `EXPIRED` 并重派到下一轮候选（round=2，派给 4km 司机，任务 `PUSHED`） | ✅ |
| C03-4 | 取消后不再派单 | 乘客取消后订单 `CANCELLED`、`C` 侧有效派单任务关闭，无 `PUSHED` 任务残留 | ✅ |
| C04-1 | 乘客下单 | `POST /api/passenger/orders` 经 `OrderService` 建单并触发 `DispatchEngine.createTask`；返回 `orderId` 与派单结果（无候选时派单 422 但订单保留） | ✅ |
| C04-2 | 进度与轨迹权限 | 本单乘客可查 `GET /api/order/{orderId}` 与 `GET /api/point/track/{orderId}`；其他乘客查订单 403、轨迹 403 `SUBSCRIBE_FORBIDDEN` | ✅ |
| C04-3 | 乘客端页面 | 新增乘客登录/注册、首页「呼叫车辆」、`/order/:orderId` 行程进度与车辆跟踪页（地图 + 司机轨迹 + 状态步骤 + 取消）；未登录时地图匿名可用 | ✅ |
| C06-1 | 今日统计聚合 | `GET /api/bill/statistics`（司机）返回 `todayIncomeFen`（D 账本 INCOME 事实转分）、`todayOrderCount` / `cancelledCount`（A 当日 `accept` 事件）、`onlineSeconds`（C 在线区间）；非司机 403 | ✅ |
| C06-2 | 全量回归 | `mvn -B -f backend/pom.xml verify`：25 tests, 0 failures；`frontend` `npm run build` 通过 | ✅ |

补充说明：

- 重派实现：`DispatchProperties.radiusScheduleMeters`（默认 `3000,5000,8000`）+ `maxRounds=3`；`CandidateFilter.find` 支持指定半径与排除司机集合；`DispatchEngine.reassign` 在拒单与超时后统一执行；`DispatchTimeoutJob` 改为调用 `DispatchEngine.expireOverdue`。
- 终态回写：`OrderPort.recordNoDriverAvailable`（单体实现写入 `ride_events.action=NO_DRIVER_AVAILABLE`），不改变订单状态，符合 IF-07。
- 乘客下单接口属统一后端的 A→C 衔接：订单状态仍只由 `OrderService` 创建/迁移，`C` 只负责派单。
- 仍待完成：OpenAPI 文件、Playwright 自动化、网关联调（B）与目标域名/部署环境验证（部署阶段）。

## 9. 同城派单回归场景（待共享环境验收）

按 [IF-07](../api/contracts/IF-07.md)，接驾距离只影响顺序。Redis GEO 默认预查 3 公里，合格候选不足一批时查全城并重排。每次匹配默认最多实际邀请 3 次。下表列出预期结果，前述历史实测不覆盖本次变更。

| 场景 | 操作 | 预期结果 |
| --- | --- | --- |
| 远距离首派 | 仅一名同城合格司机在线空闲、定位有效，距上车点 12 公里。乘客发单 | 首轮即推送，司机可查看并接单 |
| 近到远重派 | 同城合格司机分别距上车点 1、4、12 公里。最近司机拒单，第二名司机超时 | 按 1、4、12 公里依次邀请。主动拒单者不再收到该单，漏接者在冷却期内不再收到该单 |
| 上线补派 | 先发单，在匹配窗口内让唯一同城合格司机于 12 公里外上线并上报有效位置 | 原订单触发补派，乘客无需重新下单 |
| 资格与位置 | 分别安排运营城市不符、车型不符、定位过期的近处司机和同城合格的远处司机 | 跳过不合格司机，邀请远处司机 |
