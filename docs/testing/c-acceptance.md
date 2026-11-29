# C 侧验收用例与执行记录

| 项 | 内容 |
| --- | --- |
| 文档编号 | DOC-TEST-C-001 |
| 版本 | v1.0 |
| 日期 | 2026-11-29 |
| 环境 | Windows 11 · JDK 21.0.8 · Maven 3.10 · Node 22.22 · 高德 Web 服务（真实 Key） |
| 状态 | **部分执行**：不依赖数据库的项已实测通过；依赖 MySQL/Redis 的项待环境就绪后补齐（见最后一列） |

> 说明：本轮开发环境未安装 Docker，本机 MySQL 3306 有口令未知的既有实例，因此"需要落库"的用例
> 只完成了装配层面验证（Spring 容器、鉴权、参数校验、响应体、失败语义、真实高德调用）。
> 补齐方式见 `README.md` 第 1—2 步，然后按本表逐条执行即可。

## 1. 装配与接口契约（已实测）

| 编号 | 用例 | 命令/入口 | 期望 | 实测 | 结论 |
| --- | --- | --- | --- | --- | --- |
| V0-1 | 后端全量构建 | `cd backend && mvn -DskipTests package` | BUILD SUCCESS，6 个模块 | 通过 | ✅ |
| V0-2 | 三端前端构建 | `cd frontend && npm run build` | driver / passenger / admin 均产出 | 通过（1 个 driver chunk 690KB 警告，gzip < 300KB） | ✅ |
| V0-3 | dispatch 容器装配 | `java -jar dispatch-service...jar` | 日志出现 `Started DispatchApplication` | 6.0s 启动成功 | ✅ |
| V0-4 | 未携带身份头 | `GET /api/work-status` | 401 `UNAUTHENTICATED` + traceId/requestId/timestamp | 一致 | ✅ |
| V0-5 | 携带 dev 身份头 | 同上 + `X-Dev-User-Id/Role` | 进入业务层（DB 不可用时应为 500 `INTERNAL_ERROR` 而非 401） | 一致 | ✅ |
| V0-6 | 内部接口未带令牌 | `POST /internal/v1/dispatch/tasks` | **404** `RESOURCE_NOT_FOUND`（伪装成不存在） | 一致 | ✅ |
| V0-7 | SSE 无票据建连 | `GET /api/connect` | 401 `SSE_TICKET_INVALID`（JSON 而非事件流） | 一致 | ✅ |
| V0-8 | 终端调用推送接口 | `POST /api/push`（body 合法、无内部令牌） | **403** `FORBIDDEN`（先鉴权后校验） | 一致 | ✅ |
| V0-9 | 内部令牌调用推送 | 同上 + `X-Internal-Token` | 通过鉴权（DB 不可用 → 500，说明已进入业务层） | 一致 | ✅ |
| V0-10 | ticket 需身份 | `POST /api/sse/ticket`（无头） | 401 `UNAUTHENTICATED` | 一致 | ✅ |
| V0-11 | 坐标非法 | `GET /api/route?originLng=999...` | 400 `INVALID_PARAM`，`details[0].field=originLng` | 一致 | ✅ |
| V0-12 | 起终点重合 | 同一坐标起终点 | 400 `INVALID_PARAM`「起点与终点过近」 | 一致 | ✅ |
| V0-13 | 未配置地图 Key | `GET /api/map/districts`（不设 `AMAP_WEB_KEY`） | 503 `MAP_UNAVAILABLE` | 一致 | ✅ |
| V0-14 | 全部响应格式 | 上述任意响应 | `code/message/data/traceId/requestId/timestamp`，时间 `+08:00` | 一致 | ✅ |

## 2. 真实高德接入（已实测）

| 编号 | 用例 | 结果 |
| --- | --- | --- |
| V8-1 | 城市列表 | `GET /api/map/districts?level=city` → 390 个城市，**包含北京/上海/天津/重庆**（修复了"直辖市缺失"的经典坑） |
| V8-2 | 地址搜索 | `keyword=国贸&cityCode=110100` → 返回「国贸(地铁站)」等 3 条，含经纬度与 adcode |
| V8-3 | 路线规划 | 国贸→三里屯 → `distanceMeters=4086`、`durationSeconds=980`、polyline 有效（非 0 距离） |
| V8-4 | 缓存不可用时降级 | 停掉数据库后同一路线仍返回 200（缓存写库失败只降级，不阻断下单链路） |

## 3. 需要 MySQL/Redis 的用例（待执行）

补齐环境后按下表执行，结果回填到"实测"列。

| 编号 | 场景 | 步骤 | 通过标准 |
| --- | --- | --- | --- |
| V1 | 服务启动 | 起 MySQL/Redis → 三个服务 | `/actuator/health` 的 db、redis 均 UP；Flyway 建出 8 张表 |
| V2 | 上线校验 | ① D002 出车 ② 未设城市出车 ③ 有当前单出车 ④ D001 出车 | ① 409 `DRIVER_NOT_APPROVED` ② 422 `CITY_NOT_SET` ③ 409 `ACTIVE_ORDER_EXISTS` ④ 200 且 `GEOSEARCH geo:drivers:110100` 能查到该司机 |
| V3 | 派单推送 | 出车后 `POST /__mock__/order` | 司机端 ≤1s 弹出抽屉 + 30s 倒计时；`curl -N 'localhost:8095/api/connect?ticket=...'` 可见 `CONNECTED` 与每 15s `HEARTBEAT` |
| V4 | 接单 | 点接单 | mock A 返回 200 → 回调 `DELETE?reason=ACCEPTED` → 任务 `ACCEPTED`、司机 `BUSY`、页面进接驾 |
| V5 | 接单冲突 | mock 设 `?scenario=conflict` | 页面提示"订单状态已变化"并刷新，不前进（无乐观推进） |
| V6 | 行程推进 | 2→3→4→5→6 | 每步 200 且 `version` +1；跳步（如 2 直接 BOARD）返回 409 `ORDER_STATE_CONFLICT` |
| V7 | 位置与轨迹 | 5s 上报；随后回退 seq | `t_driver_location` 有序入库；`GET /api/point/track/{orderId}` ≤500 点；回退包 `accepted=false, reason=SEQ_OUT_OF_ORDER, lastSeq=当前值` |
| V9 | SSE 断线重连 | 停 notify 5s 后恢复 | 前端日志出现 `reconnecting`，退避 1/2/4s；重连后自动补查 `order/current` + `work-status` |
| V10 | ticket 安全 | 同一 ticket 二次 connect | 第二次 401 `SSE_TICKET_INVALID` |
| V11 | 30s 超时 | 造单后不操作 | 30s 后 `t_dispatch_task.status=EXPIRED`，司机端抽屉自动关闭 |

## 4. 已知未实现（Phase 3/4）

- 拒单后自动重派与 3 轮半径递增；30s 过期重派（当前只置 `EXPIRED`）。
- `GET /api/bill/statistics` 今日统计聚合（金额 D + 接单数 A + 在线时长 C）。
- 乘客端下单/等待/车辆跟踪页面（Phase 2）。
- OpenAPI 文件与 Playwright 自动化（Phase 4）。

## 5. 复现命令

```bash
# 中间件
docker compose -f deploy/compose.dev.yaml --env-file deploy/.env up -d

# 后端（三个终端）
cd backend && mvn -DskipTests package
mvn -pl services/dispatch-service -am spring-boot:run
mvn -pl services/map-service      -am spring-boot:run
mvn -pl services/notify-service   -am spring-boot:run

# 契约替身
cd tools/contract-mock && npm install --cache ../.npm-cache && npm start

# 前端
cd frontend && npm run dev:driver
```

可重放请求：`tools/http/vertical-slice.http`、`map.http`、`notify.http`。
