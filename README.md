> D 业务本地联调版已补齐城市价格、报价账单、模拟支付、钱包提现与退款，见 [交付与验收](docs/D同学交付与验收.md)。旧文档中的三端分工及 D 包办后端描述已过时。

# 网约车系统

西北工业大学《互联网系统综合项目实践》四人团队项目。

- 组织：<https://github.com/npu-ride-team>
- 仓库：<https://github.com/npu-ride-team/ride-hailing-system>
- 当前状态：已提供可本地运行的 Spring Boot 后端和三角色联调页面；尚未配置自动部署。
- 协作指南：[Git四人协作指南](docs/Git四人协作指南.md)
- 开发计划：[职责分工、研发流程与部署交付](docs/开发计划V0.3：职责分工、研发流程与部署交付（审阅）.md)
- 需求分工：[需求分工与接口对接表](docs/网约车系统需求分工与接口对接表.md)
- 接口与端口权威：[服务接口目录](docs/design/service-catalog.md)
- 云服务器入口：[华为云使用指南](deploy/README.md)
- 许可证：沿用远程仓库已有的 MIT LICENSE。引入第三方代码前需核对其许可。

---

## 仓库里有两条后端实现线（动手前先读这段）

| 目录 | 是什么 | 技术栈 | 构建 | 端口 |
| --- | --- | --- | --- | --- |
| `backend/` | 本地联调单体：订单、计价、支付/钱包、联调工作台页面 | Spring Boot 2.7 + H2（可用 `DB_URL` 指向 MySQL）+ JDK 17 | `mvn -f backend/pom.xml package` | 8080 |
| `backend-services/` | C 的地图 / 调度 / 推送三服务（微服务线） | Spring Boot 3.3 + MySQL + Redis + JDK 21 | `mvn -f backend-services/pom.xml package` | 8093 / 8094 / 8095 |

两者**互不参与对方的构建**，可以同时运行（端口不冲突）。最终采用哪套、如何收敛，由 D4 架构评审决定；
在此之前谁也不要为了合并去改另一套的 `pom.xml`。

## 项目目录

```text
backend/              本地联调单体（Boot 2.7）：src/main/java/cn/npu/ride
backend-services/     C 的三服务（Boot 3.3）：platform/rh-*、services/{dispatch,map,notify}
frontend/passenger/   乘客端（Vue 3）
frontend/driver/      司机端（Vue 3）
frontend/admin/       管理端（Vue 3）
frontend/packages/    三端共享包（设计变量、HTTP/SSE、地图、移动组件）
tools/contract-mock   A/B/D 契约替身（临时，不属交付物）
database/             建库账号脚本（表结构在服务内 Flyway / 单体 schema.sql）
docs/                 团队协作、开发计划、需求分工、接口契约与验收
deploy/               容器编排、代理配置、服务器与部署说明
.github/              Pull Request 模板
```

## 线路 A：本地联调单体（8080）

需要 Java 17 和 Maven 3.6.3+，首次构建需要网络。从仓库根目录执行：

```powershell
$env:RIDE_ADMIN_PASSWORD = Read-Host '设置初始管理员密码 至少12位'
.\start-local.ps1 -Build
```

打开 <http://localhost:8080> 即为三角色联调工作台。默认 H2 文件数据库免安装 MySQL，数据存于
`backend/data`（已被 `.gitignore` 忽略）；这是第一阶段替代模式，尚未满足最终 MySQL + 微服务架构要求。

向可信局域网或 Tailscale 提供服务时使用 `.\start-local.ps1 -Lan`，再配置防火墙仅允许队友连接 8080。

## 线路 B：C 三服务 + 三端前端（Docker 全栈）

### 1. 一键启动

```bash
cp deploy/.env.example deploy/.env      # 首次：按需改口令；把高德 Web 服务 Key 填进 AMAP_WEB_KEY
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build
```

`compose.dev.yaml` 提供 MySQL(3307) / Redis(6379)，`compose.apps.dev.yaml` 追加 contract-mock(:18080)、
dispatch(:8093)、map(:8094)、notify(:8095) 与三端 dev server(:5173/:5174/:9528)。
容器内互访只用服务名；A/B/D 未就绪时依赖地址统一指向 `http://contract-mock:18080`。

### 2. 不用容器时（手工）

```bash
cd backend-services
mvn -DskipTests package
mvn -pl services/dispatch-service spring-boot:run   # :8093
mvn -pl services/map-service      spring-boot:run   # :8094
mvn -pl services/notify-service   spring-boot:run   # :8095

cd ../tools/contract-mock && npm install && npm start      # :18080

cd ../frontend && cp .env.local.example .env.local         # 填高德 JS API Key 与安全密钥
npm install && npm run dev:driver                          # :5174（乘客 :5173 / 管理 :9528）
```

三个服务的表由 Flyway 自动创建；`GET /actuator/health` 应显示 db 与 redis 均 UP。

### 3. 走一遍垂直切片

1. 打开 <http://localhost:5174> → 选 `D001`（资质通过）进工作台；
2. 「运营城市」选择你所在城市（如西安市）→ 保存；
3. 「出车接单」→ 状态变为接单中；
4. 点右下角「造一单」（仅 dev 显示，等价于 `POST /__mock__/order`，按司机当前位置造单）；
5. 1 秒内弹出派单抽屉（30s 倒计时）→「立即接单」；
6. 依次点「出发接乘客 / 到达上车点 / 接到乘客 / 到达目的地」；
7. 「实时链路」页可看 SSE 状态、事件流水与重连记录。

可重放请求集合在 `tools/http/`（`vertical-slice.http`、`map.http`、`notify.http`）。

## 端口一览

| 端口 | 用途 |
| --- | --- |
| 8080 | 本地联调单体（`backend/`） |
| 8093 / 8094 / 8095 | dispatch / map / notify |
| 5173 / 5174 / 9528 | 乘客端 / 司机端 / 管理端（Vite dev） |
| 18080 | 契约替身 contract-mock |
| 3307 / 6379 | MySQL / Redis（容器，3307 避开本机 3306） |

## 开始协作

已有当前工作目录的同学继续在该目录工作；其他成员克隆一次：

```powershell
git clone https://github.com/npu-ride-team/ride-hailing-system.git
cd ride-hailing-system
git switch -c feat/你的任务名
```

采用 `main + 短期功能分支 + Pull Request`。每个任务独立开分支，由另一位成员检查后合并，
不增加长期 `develop` 分支。具体同步、提交、冲突处理和合并方法见 Git四人协作指南。

## 第一阶段目标

先打通乘客下单、司机接单、开始行程、结束行程、模拟支付、管理端查看订单的流程。
技术版本、真实成员姓名、接口和订单状态表由团队确认后更新文档。

## 文档索引

**单体线（A/B/D）**

- [交付与验收](docs/D同学交付与验收.md)、[Git四人协作指南](docs/Git四人协作指南.md)
- [开发计划](docs/开发计划V0.3：职责分工、研发流程与部署交付（审阅）.md)、[需求分工与接口对接表](docs/网约车系统需求分工与接口对接表.md)

**C 线（地图 / 调度 / 推送）**

- 设计说明：`docs/design/c-architecture.md`（服务边界、时序、取舍、契约缺口）
- 跨服务契约：`docs/api/contracts/IF-04.md`（路线）、`IF-07.md`（派单）、`IF-09.md`（位置/轨迹）、`IF-10.md`（SSE）
- 验收用例与实测记录：`docs/testing/c-acceptance.md`
- 目录说明：`backend-services/README.md`、`database/README.md`

## 安全提示

高德 Key、数据库口令一律只放在 `deploy/.env` 与 `frontend/.env.local`（均已被 `.gitignore` 忽略）。
若 Key 曾出现在聊天记录或截图中，请到高德控制台重置后再使用。

## 本地原始资料

教师课件、案例目录和压缩包位于本项目文件夹的上一层，保持原位，不属于项目仓库。
团队需要共享时使用课程允许的渠道。
