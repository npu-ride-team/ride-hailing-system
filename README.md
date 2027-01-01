# 网约车系统

西北工业大学《互联网系统综合项目实践》四人团队项目。

**本机三端联调**　在仓库根目录的 PowerShell 执行 `.\start-unified.ps1`，打开 [行间出行](http://127.0.0.1:8083/)。所有角色共用一个地址，登录后按身份进入工作台。地图配置、角色操作顺序和测试命令见[一体化联调指南](docs/testing/一体化联调.md)。

**三端 80 项验收**　按[功能清单与代码索引](docs/testing/80项功能与验收.md)查找操作入口、升级注意事项、已测范围和待验证项。

**A订单模块**　[联调与一键验收](docs/testing/A订单联调与验收.md)、[录屏与答辩提纲](docs/testing/A订单录屏与答辩.md)

**第二阶段系统质量**　[查看七项改进、实测数据与复验命令](docs/testing/第二阶段系统质量验收.md)，包括 MySQL 查询、Redis 故障、并发资金、重启恢复、会话权限、运行告警和移动端弱网。

**第三阶段自动化预验收**　[查看 T01—T13 逐项结果、历史车辆补档方法与复验命令](docs/testing/第三阶段自动化预验收.md)。

**多车型运营**　[城市分档定价、车辆绑定提示、司机自愿兼接与乘客比价](docs/testing/多车型运营与自愿兼接.md)。

**四人共享联调**　只在主机运行上述后端，另开一个 PowerShell 执行 `.\start-unified.ps1 -ShareOnly`。组员按[连接说明](docs/testing/一体化联调.md#四人共用一台主机)加入。四台电脑读写主机上的同一份账号、审核、订单与钱包数据，组员不启动自己的后端或数据库。

- 组织：<https://github.com/npu-ride-team>
- 仓库：<https://github.com/npu-ride-team/ride-hailing-system>
- 当前形态：**一套模块化单体后端 + 三端 Vue 前端**，可本地运行，尚未配置自动部署。
- 协作指南：[Git四人协作指南](docs/Git四人协作指南.md)
- 代码风格：[统一规则、首次配置与格式化命令](docs/development/code-style.md)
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
- 一体化页面通过同源 `/api/**` 调用后端。独立开发使用默认后端端口 `8080`。SSE 通过一次性 ticket 鉴权。

## 启动与联调

准备 JDK 21、Maven 3.9 和 Node.js 22.12+ 或 24。在仓库根目录执行

```powershell
.\start-unified.ps1
```

在 [统一入口](http://127.0.0.1:8083/) 登录。[界面状态](http://127.0.0.1:8083/api/ui/manifest) 中 `integrated` 应为 `true`。默认数据库为 `backend/data/unified.mv.db`，临时联调可加 `-Memory`。

1. 为前端配置高德 JS API 密钥及安全密钥，为后端配置高德 Web 服务密钥。未取得有效高德驾车路线时无法报价和叫车。
2. 乘客和司机分别注册，管理员审核司机、绑定车辆并核对已开通城市与车型计价规则。
3. 司机选择工作城市、出车并允许设备定位。乘客在「地图叫车」搜索起终点，预估后确认叫车。系统依据车辆、城市、真实位置和工作状态匹配司机。
4. 司机按实际位置推进接驾和行程。确认送达后，系统为有报价的行程生成实际账单并自动发起收款，乘客核对金额后自行支付。教学支付和提现只更新项目内的账务数据，不涉及真实资金划转。

同机不同标签页可检查身份、选点、报价和状态同步。完整行程需设备实际到达相应位置，详见[一体化联调指南](docs/testing/一体化联调.md)。

### 独立开发

单独运行 `start-local.ps1 -Build` 时默认后端地址为 `http://localhost:8080`。若 `/api/ui/manifest` 中 `integrated` 为 `false`，静态页面仅提供历史订单查询、钱包、个人资料、管理员审核和计价等功能。叫车与司机作业使用一体化入口。

独立前端开发在 `frontend` 中执行 `npm ci`，按需运行 `npm run dev:passenger`、`npm run dev:driver` 或 `npm run dev:admin`。代理和页面说明见 [frontend/README.md](frontend/README.md)。

## Docker 一键启动

```bash
cp deploy/.env.example deploy/.env       # 修改口令，填高德 Key
cd deploy
docker compose -f compose.dev.yaml -f compose.apps.dev.yaml --env-file .env up -d --build
```

已有部署配置请核对 `RIDE_DB_USER`、`RIDE_DB_PASSWORD`、`RIDE_ADMIN_PASSWORD` 和高德服务配置。旧环境升级前先备份并核对 `ride` 库和账号设置，保留已有数据卷。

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

在仓库根目录打开新的 PowerShell 窗口执行浏览器回归。测试使用隔离库和真实高德服务，命令会消耗地图调用额度。

```powershell
.\start-unified.ps1 -BuildOnly
node.exe frontend/d/tests/browser-accounts.mjs backend/target/ride-combined-local.jar tmp/revision-screens --require-unified --amap
```

仅隔离自动化测试可由测试程序设置浏览器位置。人工验收使用设备定位，设备实地验证须另行记录。

## 账号

- 首次启动可通过 `RIDE_ADMIN_USERNAME` 和 `RIDE_ADMIN_PASSWORD` 设置初始管理员。默认用户名为 `admin`，密码至少 12 位，已有账号沿用原密码。
- 乘客与司机在登录页自行注册，在「个人中心」维护资料和密码。详见[账号接口和本地验收](docs/api/contracts/IF-01.md)。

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

前端高德 JS 配置放在 `frontend/.env.local`。服务端高德 Web 服务密钥放在 `backend/.env.local` 或后端环境变量。部署凭据在部署环境配置，请勿提交密钥、数据库口令或本地环境文件。
若 Key 曾出现在聊天记录或截图中，请到高德控制台重置后再使用。
