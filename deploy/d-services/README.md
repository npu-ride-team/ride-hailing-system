# D 城市计价和资金服务

这是仓库的独立 D 运行方式。团队主入口继续使用根目录说明中的 JDK 21 模块化单体。D 演示使用两个独立 Java 进程和独立数据库，A/B/C 接口由本地替身提供。启动时生成临时身份和二次验证口令，适用于演示数据。

## 从源码启动个人演示

在仓库根目录使用 JDK 17、Maven、Node 22.12+ 和 Python 3.10+。以下命令生成前后端制品并启动演示。

```sh
mvn -B -f services/pricing/pom.xml verify
mvn -B -f services/payment/pom.xml verify
npm --prefix frontend/d ci
npm --prefix frontend/d test
npm --prefix frontend/d run build
python deploy/d-services/run.py
```

浏览器打开终端打印的回环地址。切换角色时使用该次运行的临时令牌，管理员操作或提现时输入本次运行的二次验证口令。管理员可查西安价格，乘客选择 `XIAN / STANDARD / demo-route` 报价，终端显示替身创建的订单号。司机用这个号结算，乘客支付，管理员可部分退款。结束时 Ctrl+C 关闭进程并清理临时数据。复现指定端口可加 `--port 8090`。

默认演示使用两个独立的 H2 临时库。配置 `mysql`、`mysqld` 和 `mysqldump` 到 PATH 后加 `--mysql`，即可在 Windows 上启动一套临时 MySQL 8 实例。程序使用随机端口、新数据目录、随机口令和两个仅能访问本域库的账号。验收和恢复演练使用同样的隔离方式。

## 跨进程验收与回退

```sh
python deploy/d-services/verify.py --evidence output/d-acceptance
```

证据目录须为新目录。脚本走浏览器同一网关，验证报价、结算、并发付款、接收方掉线、丢失确认、资金进程重启、部分退款和对账。暂停写入后分别对两个库执行 mysqldump、核验 SHA-256、恢复到新库，在原库保留的情况下切换应用连接，并核对待发事件和余额。输出 JSON 和 asciinema v2 终端回放。用 `asciinema play output/d-acceptance/recovery.cast` 可回看现场输出。时间和吞吐量只代表该次实验。

如有已验证的上一版，将它的两个可执行 JAR 放入同一目录，文件名为 `pricing-service.jar` 和 `payment-service.jar`，追加 `--previous-jars 目录`。脚本会在恢复库上运行“当前版→上一版→当前版”，检查历史账单、余额和对账。正式切换前还应核对新增状态、事件版本及表结构兼容性；无法对旧应用证明兼容时应保留写入数据，转向前修复。

## 容器与模块构建

在仓库根执行前述构建。为本地 Compose 提供两个不同的数据库口令 `D_PRICING_DB_PASSWORD`、`D_PAYMENT_DB_PASSWORD`，内部令牌 `D_INTERNAL_TOKEN` 使用随机十六进制字符串。将 `D_PEER_URL` 指向从容器网络可访问、实现下列接口的测试适配器（示例 `http://peer:8099`）。D 镜像参数为 `D_PRICING_IMAGE` 和 `D_PAYMENT_IMAGE`，验收过的版本可用不可变镜像摘要启动。环境变量在本机按环境注入。

```sh
docker compose -f deploy/d-services/compose.yml build
docker compose -f deploy/d-services/compose.yml up -d --wait
docker compose -f deploy/d-services/compose.yml ps
docker compose -f deploy/d-services/compose.yml down
```

默认入口为 `http://127.0.0.1:8090`，计价、资金、数据库在容器内网。Compose 的 DNS 服务名用于服务发现，网关转发浏览器请求。资金结果进入本地数据库持久队列，经 HTTP 投递给接收端。阶段一的这个传输选择方便验证掉线和重放，后续可根据团队约定替换为 Kafka 等传输。D 的 GitHub Actions 工作流单独构建两镜像、启动临时 MySQL、路由和契约替身，执行浏览器首页、身份、报价和钱包冒烟，最后销毁这次流水线的临时卷。公共后端流水线与生产发布依团队安排。

Compose 环境中可用以下命令离线备份和独立恢复。先停止本项目两个写服务，恢复目标使用不同项目名和两个空数据库。两份转储和清单应保存在受控目录，单独记录实际版本。恢复后核验账单、钱包、退款和待发通知，再决定切换。

```sh
docker compose -f deploy/d-services/compose.yml stop pricing payment
python deploy/d-services/backup.py backup --project ride-d-foundation --revision <Git提交号> --directory output/d-backup-01
docker compose -p d-recovery -f deploy/d-services/compose.yml up -d --wait pricing-db payment-db
python deploy/d-services/backup.py restore --project d-recovery --directory output/d-backup-01
```

## 接口与数据归属

| 接口 | 个人演示契约 |
| --- | --- |
| B 身份 | D 向替身发送 `GET /internal/identity`，携带原 Bearer 和内部令牌，返回主体 id 和 role。二次验证用 `POST /internal/reauth`。浏览器通过 `GET /api/session` 获取本次角色。 |
| C 路线 IF-04 | D 读取 `GET /internal/routes/{id}` 和 `GET /internal/orders/{id}/measurement`。样例为预估 5000 米、600 秒，实际 7000 米、1200 秒。 |
| A 订单 | D 读取 `GET /internal/orders/{id}` 核验订单、报价引用、乘客司机、城市和状态。停城查询 `GET /internal/cities/{code}/occupancy` 汇总 A/B/C 对订单、车辆、运营司机的占用。 |
| IF-03/05/11 | D 城市、规则、报价和账单入口位于 `/pricing/api/pricing/`。旧版外部接口使用元、公里、分钟，独立服务使用整数分、米、秒。默认沿用旧报价有效期 900 秒，可用 `D_QUOTE_SECONDS` 配置。 |
| IF-12/14/16 | D 的支付、退款、提现、钱包和报表入口位于 `/payment/api/finance/`。请求中的金额只用于明确的退款或提现操作，支付金额从计价服务内部账单获取。 |
| IF-13 | 资金表更新、流水与待发事件同事务。D 投递 `POST /internal/events`，携带 eventId、eventType、orderId、paymentId、金额分和发生时间。相同 eventId 接收端需幂等处理。 |
| 运行检查 | 两个服务均提供 `GET /health`。管理员从资金 operations 接口查看待发、重试和失败情况。对账资源、敏感操作和数据导入的使用方式见两个服务自带的说明。 |

个人演示仅使用模拟资金。部署到共享环境前，应与 A/B/C 确认契约、报价有效期、停城并发保护、身份信任和事件接收规则，并选定唯一生产写入方。旧主工程的数据导入需要先暂停业务写入，在独立库完成试迁移和核账；演示启动流程不会自动导入现有账号库。
