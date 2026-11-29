# D 业务交付与验收

本轮按业务分工完成本仓库已有 Spring Boot 单进程联调架构内的 D1—D6 代码。A负责订单，B负责身份资格，C负责地图调度，D负责城市计价资金；每人承担业务域对应前后端。用户已明确允许自测后直接合入main，不要求非作者审批。合并不替代团队验收。

## 功能与入口

| 工作包 | 实现与入口 |
| --- | --- |
| D1 | `/pricing.html`：管理员开通/停用城市、发布城市车型价格、查询全部历史版本；不物理删除历史数据；有活动订单不允许停用 |
| D2 | 同页创建15分钟有效报价，绑定订单；行程完成后用实际距离时长形成不可覆盖账单，订单模块同步账单金额 |
| D3 | `/finance.html`：默认方式、余额/微信/支付宝模拟支付、失败及未知结果、查询、管理员补查；成功支付和订单确认在同一数据库事务内完成 |
| D4 | 同页钱包、流水、模拟充值、司机提现申请；申请扣减可用余额，管理员批准标记模拟到账，驳回返还；并发操作锁定钱包 |
| D5 | 同页管理退款、部分退款、累计可退金额校验、重复请求保护、退款查询与订单事件；余额渠道退回乘客钱包，外部模拟渠道记录模拟退款 |
| D6 | PR/push构建工作流、产物提交号与SHA256；容器与演示Compose配置；离线H2备份、校验恢复、只读冒烟、独立HTTP验收和恢复验证脚本 |

订单页 `/` 提供两个入口链接。页面使用已有标签页 sessionStorage 的登录凭证，也能独立登录。管理员初始化依照 backend/README.md 注入环境变量，不存在硬编码通用密码。

## 启动

项目根目录执行 `./start-local.ps1 -Build`。若默认产物被旧Java进程锁定，先在旧终端停止该服务，或使用不同产物名构建到独立包：

```powershell
./tmp/tools/apache-maven-3.9.9/bin/mvn.cmd -B "-Dmaven.repo.local=tmp/m2" -f backend/pom.xml package -Dride.artifactName=ride-backend-d-full
```

该 Maven 路径是本机已有工具路径，其他成员可使用已安装的 `mvn`。如要沿用当前账号数据，进入backend目录、停止旧服务后运行新包；不要同时打开同一H2库。使用其他端口和独立DB_URL可并行试用，但账号不自动共享。

## 一次完整业务验收

1. 管理员在城市页配置XIAN/西安和STANDARD规则。例：起步10元含3公里、超出2元/公里、总时长0.1元/分钟。此为演示参数，不是未经确认的最终价格。
2. 乘客生成5公里10分钟报价，预估15元；使用同页表单将报价绑定到订单。
3. 管理员通过司机审核；司机在订单页开启接单，依次接单、到达、开始行程、结束行程。
4. 司机在城市计价页为该订单录入实际7公里20分钟，形成20元账单；随后回订单页发起收款。
5. 乘客在资金页使用ALIPAY或WECHAT模拟付款，选择SUCCESS。支付单成功、订单PAID、司机收入20元。重复同一请求不重复入账。
6. 选择UNKNOWN时订单保持待支付，禁止新支付，管理员核对该支付后确认成功或失败。失败后可开始另一笔支付操作。
7. 司机提现5元，钱包可用余额15元，申请PENDING；管理员驳回后返还至20元，重复驳回不重复返还。批准只记录模拟PAID，不调用银行。
8. 管理员退款3元，司机余额17元，订单保留履约PAID事实，独立退款单SUCCESS并写入订单退款事件；在查询中核对退款金额。重复键不重复退款，累计超额或余额不足均拒绝。

## 资金API契约

前缀 `/api/finance`，使用现有Bearer身份；错误沿用 `{message}`。金额为元、正数、两位小数，最大9999999.99。资金事实保存在 money_* 表；代码不调用真实外部支付、短信或银行。

| 方法和路径 | 请求/权限 |
| --- | --- |
| GET /wallet、GET /ledger | 当前登录用户自己的钱包和最近100条流水 |
| GET /summary | 当前用户累计收入、累计退款及全部流水净额，可与钱包余额核对 |
| PUT /preference | 乘客；channel为BALANCE、WECHAT、ALIPAY |
| POST /topups | 管理员二次密码验证；ownerId、amount、requestKey、password，仅演示充值 |
| POST /orders/{id}/payments | 本人乘客；requestKey、channel、outcome；outcome为SUCCESS、FAILURE、UNKNOWN，均为显式模拟结果 |
| GET /orders/{id}/payments | 订单乘客、承接司机或管理员 |
| POST /payments/{id}/resolve | 管理员；approved、password，核对未知支付；重复相同结果幂等 |
| POST /withdrawals | 司机；amount、accountLabel、requestKey、password，账户仅用演示标识 |
| GET /withdrawals | 本人提现；管理员查看最近100条全体提现 |
| POST /withdrawals/{id}/review | 管理员；approved、password，批准或驳回 |
| POST /orders/{id}/refunds | 管理员；amount、requestKey、reason、password |
| GET /orders/{id}/refunds | 订单乘客、承接司机或管理员 |

同一业务的重试沿用同一个requestKey。页面保留请求键直到点击“开始另一笔操作”，网络失败可安全重试。不同输入复用退款/提现键返回409。资金写入、流水与订单确认采用数据库事务和行锁；不允许余额负数。

新订单入口为 `POST /api/quoted-orders`，传quoteId、origin、destination；相同报价重复建单返回原订单，改变起终点拒绝；先锁城市再建单以协调停用。原 `/api/orders` 和旧固定估价保留给旧演示，不代表新计价路径；报价订单不能走旧 `/pay` 快捷操作，必须使用资金API。

## 数据和恢复

现有schema.sql为本仓库唯一建表入口，新增fare_*和money_*表，未改旧表结构，不删除账号或订单；本轮未另建第二套迁移脚本。后续改已有表结构应先落实版本化迁移方案，不能把CREATE IF NOT EXISTS当成全部升级机制。

```powershell
# 必须先停止打开此H2库的后端；脚本拒绝备份被占用的库
./deploy/backup-h2.ps1
# 将下面备份目录替换为脚本输出；恢复到独立新文件，禁止覆盖原库
./deploy/restore-h2.ps1 -BackupDirectory ./output/backups/实际备份目录 -DestinationFile ./backend/data/recovery-test/ride.mv.db
```

校验SHA256后启动独立后端指向恢复文件，重新登录，检查账号、订单、账单、余额和退款关联。验证后再安排正式切换。备份含账号和业务信息，仅保存在忽略目录，不上传Git。MySQL须采用其备份恢复工具，本H2脚本不能用于MySQL。

## 自动检查

```powershell
./tmp/tools/apache-maven-3.9.9/bin/mvn.cmd -B "-Dmaven.repo.local=tmp/m2" -f backend/pom.xml test
node --check backend/src/main/resources/static/pricing.js
node --check backend/src/main/resources/static/finance.js
python deploy/verify-demo.py backend/target/ride-backend-d-full.jar
```

HTTP验收脚本自动创建临时数据库、随机测试密码、隐藏后端进程及独立端口，完成完整链路后停服、离线备份、恢复到新文件、重启并核对余额与退款；结束时只清理它自己的临时目录。不会停止用户现有服务或访问原账号库。

CI工作流在push/PR上测试和构建，上传提交号、SHA256和测试报告；不含部署密钥、不自动发布公网。是否在GitHub实际运行成功需查看该次Actions结果，配置文件存在不等于远端检查已通过。

本轮本机验证：20项自动测试通过，包含并发支付、并发提现、余额支付退款、部分退款与越权检查；三个前端脚本语法通过；完整HTTP链路及离线备份恢复验收通过，恢复后重启核对账户、订单、钱包余额与退款记录一致。被占用库备份及覆盖已有文件的恢复均按预期被拒绝。GitHub CI结果另行确认。

容器配置供具备Docker的环境使用，本机尚未执行Docker验收：

```powershell
docker build -f deploy/Dockerfile --build-arg JAR_FILE=backend/target/ride-backend-d-final.jar -t ride-backend:local .
# 将example复制为本地未跟踪环境文件并填写临时演示配置后执行
docker compose --env-file deploy/.env.d-demo -f deploy/compose.d-demo.yml up -d
```

测试与正式环境须使用不同D_ENV、D_PORT及配置，数据卷按项目名隔离；共享/正式环境应把D_IMAGE设为经过测试的不可变镜像摘要并外置凭证。当前仅绑定127.0.0.1，公网访问需团队另行配置反向代理与HTTPS。Compose重启不等于迁移或回滚；离线H2备份应先停止该容器，不能对活动数据卷直接复制。

## 尚需团队和环境验收的范围

- 当前是Spring Boot单进程与原生HTML联调实现，尚非最终Vue三端及微服务部署；没有擅自删除教师要求的技术清单。这些跨团队架构任务不等于D已单方完成。
- 路线与实际计费输入仍由手动演示提供，C尚需接入可信路线/轨迹；未知支付通过管理员模拟补查，尚未连接支付供应商。
- 司机/车辆与停城并发运营约束须由B/C联调补齐；本轮保证新报价建单与城市停用协调，旧演示入口仍保留。
- 本轮只提供演示提现和退款；实际资金、生产密钥、限额、外部通知验签与银行状态不在已验收范围。
- 正式公网部署、HTTPS、微服务CI汇总、数据库选择、跨服务可靠消息、运行值班及公共发布责任仍按两份基准共同确认。本地代码通过不表示30天计划所有交付节点已完成。
