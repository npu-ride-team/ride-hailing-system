# 网约车系统

西北工业大学《互联网系统综合项目实践》四人团队项目。

- 组织：<https://github.com/npu-ride-team>
- 仓库：<https://github.com/npu-ride-team/ride-hailing-system>
- 当前形态：**一套模块化单体后端 + 三端 Vue 前端**，可本地运行，尚未配置自动部署。
- 协作指南：[Git四人协作指南](docs/Git四人协作指南.md)
- 需求分工：[需求分工与接口对接表](docs/网约车系统需求分工与接口对接表.md)
- 接口与端口权威：[服务接口目录](docs/design/service-catalog.md)
- 云服务器入口：[华为云使用指南](deploy/README.md)
- 许可证：沿用远程仓库已有的 MIT LICENSE。

D 的城市计价和资金可以使用独立的双服务演示环境。构建、运行、MySQL 验收与恢复命令见 [D 独立服务说明](deploy/d-services/README.md)，实测结果见 [D 基础需求验收](docs/testing/d-foundation.md)。
费用差额、路线熔断、资金通知接管和跨服务追踪见 [D 技术增强](docs/D技术增强.md)。

---

## 最终架构：一个后端、一个数据库、一次部署

2026-12 完成 C 侧三服务与远端单体的收敛。地图、派单、推送不再是三个独立进程，
而是同一个 Spring Boot 应用内的三个模块：

```text
backend/                         唯一后端（Spring Boot 3.3 / JDK 21 / :8080）
├─ cn.npu.ride                   订单、身份、城市计价、账单、支付、钱包
│  └─ integration/               统一装配与 C 所需的本地 Port 适配器
└─ com.rh
   ├─ common / web3              统一响应、错误码、traceId、身份解析
   ├─ dispatch                   司机状态、位置轨迹、候选筛选、派单引擎、发件箱
   ├─ map                        高德区划/地址/路线 + 两级缓存
   └─ notify                     一次性 ticket、SSE 连接、心跳、幂等投递

frontend/passenger               乘客端（Vue 3，:5173）
frontend/driver                  司机端（Vue 3，:5174）
frontend/admin                   管理端（Vue 3，:9528）
database/                        建库脚本；表结构在 backend/src/main/resources/
deploy/                          MySQL / Redis / 后端 / 三端编排
```

关键边界：

- 订单状态只由 `OrderService` 原子迁移；C 通过 `OrderPort` 的本地实现调用它，不再维护第二本订单账。
- C 的对外状态码仍为 1—9，只在端口适配层转换；前端与契约文档不受内部英文状态名影响。
- 派单 → 推送在同一进程内直接调用，去掉了 HTTP 跳转与 contract-mock；发件箱仍保留，
  保证推送失败可重试且不阻塞建单。
- 三端统一请求 `/api/**` 到后端 `:8080`；SSE 仍通过一次性 ticket 鉴权并关闭代理缓冲。

## A 订单基础联调

[三端启动、真实叫车与异常验收步骤](docs/testing/a-orders.md) · 乘客端和司机端用不同账号登录。没有高德密钥时可主动选择「西安演示路线」。乘客下单会进入同一套派单、行程、计价和模拟支付流程。订单管理在管理端「订单管理」中。

## 快速启动（本地 H2，零外部依赖）

需要 **JDK 21** 与 Maven 3.6.3+：

```powershell
$env:RIDE_ADMIN_PASSWORD = Read-Host '设置初始管理员密码 至少12位'
.\start-local.ps1 -Build
```

打开 <http://localhost:8080> 是原有三角色联调页；三端 Vue 页面单独启动：

```bash
cd frontend
npm install
npm run dev:driver      # :5174
npm run dev:passenger   # :5173
npm run dev:admin       # :9528
```

H2 文件库位于 `backend/data/ride`（已忽略）。Redis 可选：未启动时派单退化为 MySQL 查询、
SSE ticket 退回进程内存储；启动后自动使用 GEO 与 Redis 原子票据。

### 司机端体验完整流程

1. 打开 <http://localhost:5174>，输入账号密码（≥8 位），点「注册新司机并进入」；
   本地默认 `RH_DEMO_ENABLED=true`，会自动审核通过。
2. 「运营城市」选择「西安」并保存。
3. 回到工作台点「出车接单」。
4. 点右下角「造一单」（仅 dev 显示）。这次造的是 **真实订单 + 真实派单任务**，
   不再是替身数据。
5. 1 秒内出现派单抽屉 →「立即接单」；
6. 依次「出发接乘客 / 到达上车点 / 接到乘客 / 到达目的地 / 发起收款」。

对应接口链路：

```text
POST /__mock__/order
  → OrderService.create（真实订单）
  → DispatchEngine.createTask（真实候选筛选 + outbox）
  → LocalNotifyPort → DeliveryService → SSE
PUT /api/order (ACCEPT)
  → LocalOrderPort → OrderService.action
  → DispatchEngine.handleOrderCallback(ACCEPTED)
```

## Docker 一键启动

```bash
cp deploy/.env.example deploy/.env       # 修改口令，填高德 Key
cd deploy
docker compose -f compose.dev.yaml -f compose.apps.dev.yaml --env-file .env up -d --build
```

首次使用或从旧三服务版本升级时，需要重建 MySQL 数据卷以创建 `ride` 库：

```bash
docker compose -f deploy/compose.dev.yaml down -v
```

旧版 `deploy/.env` 若已存在，请补充 `RIDE_DB_USER`、`RIDE_DB_PASSWORD`、`RIDE_ADMIN_PASSWORD`
与 `RH_DEMO_ENABLED`，或直接按 `.env.example` 重新生成；旧的 `RH_DISPATCH_TARGET`、
`RH_NOTIFY_BASE_URL` 等变量已不再使用。

端口：

| 端口 | 用途 |
| --- | --- |
| 8080 | 统一后端 |
| 5173 / 5174 / 9528 | 乘客端 / 司机端 / 管理端 |
| 3307 / 6379 | MySQL / Redis（容器） |

## 构建与测试

```bash
# 后端：单元 + 契约测试 + 打包
mvn -B -f backend/pom.xml verify

# 三端前端
cd frontend && npm run build
```

## 账号与演示开关

- 管理员：设置 `RIDE_ADMIN_PASSWORD`（至少 12 位）后启动，用户名默认 `admin`。
- 司机/乘客：通过 `/api/auth/register` 或页面注册。
- `RH_DEMO_ENABLED=true` 才开放：
  - `POST /api/integration/demo-driver`：把当前司机标为审核通过；
  - `POST /__mock__/order`：按司机当前位置造真实订单并触发派单。
- 部署到联网环境时必须设置 `RH_DEMO_ENABLED=false`。

## 文档索引

- 统一后端结构：`backend/README.md`、`database/README.md`
- C 设计背景（收敛前）：`docs/design/c-architecture.md`
- 跨服务契约：`docs/api/contracts/IF-04.md`、`IF-07.md`、`IF-09.md`、`IF-10.md`
- C 验收记录：`docs/testing/c-acceptance.md`
- 单体交付与验收：`docs/D同学交付与验收.md`
- 协作与开发计划：`docs/Git四人协作指南.md`、`docs/开发计划V0.3：职责分工、研发流程与部署交付（审阅）.md`

> 历史文档中出现的 `backend-services/`、`:8093/:8094/:8095`、contract-mock 与三 schema
> 描述的是收敛前形态，仅作设计演进记录，不再是运行方式。

## 安全提示

高德 Key、数据库口令一律只放在 `deploy/.env` 与 `frontend/.env.local`（均已被 `.gitignore` 忽略）。
若 Key 曾出现在聊天记录或截图中，请到高德控制台重置后再使用。
