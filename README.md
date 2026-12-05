# ride-hailing-system

网约车系统——互联网系统综合项目实践课程。

Vue 3 + Spring Boot 微服务；四人分工见 `docs/design/service-catalog.md`（接口与端口权威）、
`网约车系统需求分工与接口对接表.md`（责任域）、`开发计划V0.3`（流程与交付）。

---

## C 侧（地图 / 调度 / 推送）快速启动

C 负责 `dispatch-service(8093)`、`map-service(8094)`、`notify-service(8095)`，以及三端前端的
公共布局、司机端全部页面、乘客端地图能力、管理端派单监控。

### 1. 启动中间件（MySQL + Redis）

```bash
cp deploy/.env.example deploy/.env          # 首次：按需改口令；把高德 Web 服务 Key 填进 AMAP_WEB_KEY
docker compose -f deploy/compose.dev.yaml --env-file deploy/.env up -d
docker compose -f deploy/compose.dev.yaml ps  # 两个容器都应为 healthy
```

> MySQL 映射到宿主机 **3307**，避免与本机已装的 3306 冲突。
> 若没有 Docker，也可用本机 MySQL：手工执行 `database/bootstrap/00_create_schemas.sql`，
> 并把 `RH_DB_PORT` / `RH_DB_PASSWORD` 指过去。

### 2. 启动后端

```bash
cd backend-services
mvn -DskipTests package                      # 首次会下载依赖
mvn -pl services/map-service      spring-boot:run   # :8094
mvn -pl services/dispatch-service spring-boot:run   # :8093
mvn -pl services/notify-service   spring-boot:run   # :8095
```

三个服务的表由 Flyway 自动创建；`GET /actuator/health` 应显示 db 与 redis 均 UP。

### 3. 启动契约替身（A/B/D 未就绪时）

```bash
cd tools/contract-mock
npm install --cache ../.npm-cache
npm start                                    # :18080
```

它模拟 B 的资格、D 的开城、A 的订单动作，字段与错误码与 service-catalog 一致。
A/B/D 交付后，把 `RH_USER_BASE_URL` / `RH_ORDER_BASE_URL` / `RH_PRICING_BASE_URL` 指向真实服务即可。

### 4. 启动前端

```bash
cd frontend
cp .env.local.example .env.local             # 填高德 JS API Key 与安全密钥
npm install --cache ../.npm-cache
npm run dev:driver                           # 司机端 :5174
npm run dev:passenger                        # 乘客端 :5173
npm run dev:admin                            # 管理端 :9528
```

### 5. 走一遍垂直切片

1. 打开 `http://localhost:5174` → 选择 `D001`（资质通过）进入工作台；
2. 「运营城市」选北京市 → 保存；
3. 「出车接单」→ 状态变为接单中；
4. 点右下角「造一单」（仅 dev 显示，等价于 `POST /__mock__/order`）；
5. 1 秒内弹出派单抽屉（30s 倒计时）→「立即接单」；
6. 依次点「出发接乘客 / 到达上车点 / 接到乘客 / 到达目的地」；
7. 打开「实时链路」页可见 SSE 状态、事件与重连记录。

可重放的请求集合在 `tools/http/`（`vertical-slice.http`、`map.http`、`notify.http`）。

### 6. 一键启动全栈 dev（Docker 内运行三端与后端）

```bash
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build
```

- 叠加编排：原 `compose.dev.yaml` 提供 MySQL/Redis，`compose.apps.dev.yaml` 追加 contract-mock(:18080)、dispatch(:8093)、map(:8094)、notify(:8095) 与三端 dev server(:5173/:5174/:9528)。
- 容器内互访只用服务名；A/B/D 未就绪时依赖地址统一指向 `http://contract-mock:18080`。
- 修改前端源码会热更新（源码 bind mount 进容器，依赖保留在匿名卷 `/app/node_modules`）。
- 首次构建下载 Maven/Node 依赖较慢，建议 `COMPOSE_PARALLEL_LIMIT=1` 限制并行度。

---

## 目录约定

| 路径 | 内容 |
| --- | --- |
| `backend-services/platform/rh-common` | 零依赖契约内核（统一响应体、错误码、ULID、地理/时间工具） |
| `backend-services/platform/rh-web3` | Spring Boot 3 专用 Web 横切（traceId、统一异常、身份、内部令牌） |
| `backend-services/services/*` | C 的三个服务；队友的服务可放在同层，但不进 C 的 Maven reactor |
| `frontend/packages/*` | 三端共享包（设计变量、HTTP/SSE、地图、移动组件） |
| `frontend/{driver,passenger,admin}` | 三端应用 |
| `tools/contract-mock` | A/B/D 契约替身（临时，不属交付物） |
| `database/bootstrap` | 建库建账号脚本（表结构在服务内 Flyway） |
| `deploy/` | compose、代理配置、环境变量样例 |

## 文档

- 设计说明：`docs/design/c-architecture.md`
- 跨服务契约：`docs/api/contracts/IF-04.md`、`IF-07.md`、`IF-09.md`、`IF-10.md`
- 验收用例（C 侧）：`docs/testing/c-acceptance.md`

## 安全提示

高德 Key、数据库口令一律只放在 `deploy/.env` 与 `frontend/.env.local`（均已被 `.gitignore` 忽略）。
若 Key 曾出现在聊天记录/截图中，请到高德控制台重置后再使用。
