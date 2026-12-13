# D 独立数据库、压测与故障实验（20–22）

[实验入口](../../deploy/d-services/quality/resilience.py)只向新建的本机测试栈发送请求。每次生成随机端口、身份和凭证，结束时关闭两个 JVM、网关和临时数据库。A、B、C 均为接口替身，支付渠道为模拟支付宝。

| 编号 | 实现与验收口径 | 参考 |
| --- | --- | --- |
| 20 Testcontainers | 为计价、资金分别创建 MySQL 8.0.44 容器和独立用户。仅绑定回环地址，第二个容器启动失败时释放第一个 | [MySqlContainer](https://testcontainers-python.readthedocs.io/en/latest/modules/mysql/README.html) · [SDK 配置测试](../../deploy/d-services/quality/test_container_config.py) |
| 21 k6 | [压测脚本](../../deploy/d-services/quality/load.js)预置每个迭代专属的待支付账单，再并发执行报价、支付、提交提现。同一司机钱包承受并发写入，核实所有请求状态、金额、到账通知和冻结额 | [共享迭代](https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/shared-iterations/) · [阈值](https://grafana.com/docs/k6/latest/using-k6/thresholds/) |
| 22 故障注入 | 在路线返回、写入分录、投递支付结果三个位置注入故障，用数据库、HTTP 和原单重试检查恢复情况 | [故障实验原则](https://principlesofchaos.org/) · [MySQL CHECK](https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html) |

在仓库根目录先用 Java 17 打包两个服务，确保 `k6` 在 PATH 中，或通过 `--k6` 指定可执行文件。以下两种环境分开执行，容器失败不会自动转入原生模式。

```sh
# Docker Engine + Python 3.12，建议在虚拟环境安装
python -m pip install -r deploy/d-services/quality/requirements.txt
python deploy/d-services/quality/test_container_config.py
python deploy/d-services/quality/resilience.py --database containers
# 或本机提供 mysqld、mysql、mysqldump 8，脚本自行初始化临时目录
python deploy/d-services/quality/resilience.py --database native --vus 4 --iterations 24
```

加 `--scenario faults` 单跑故障，或 `--scenario load` 单跑压测。压测每轮报价 15 元，支付预置账单 20 元，申请提现 5 元。逐笔和余额对账均应无差异。短程采样只用于比较测试条件下的表现。

**实测边界**　2026-12-13 本机的 Testcontainers 4.15.0 与 Docker SDK 通过 2 项离线测试，验证端口、数据库配置和启动失败清理。Docker 引擎命名管道不存在，容器启动未验证。下列故障和负载结果来自原生临时 MySQL 8.0.44。

- 路线响应延迟 3.5 秒，报价返回 503，数据库中没有产生报价。移除延迟后报价恢复。
- 临时约束拒绝写入收入分录，支付返回 500，余额为 0，支付单、分录、流水、审计、待发事件均为 0 条。解除约束后重试成功。
- 在接收端离线时中断资金进程，重启后原单重试，最终只有 1 个事件、1 笔收入 20 元。
- k6 的 4 个虚拟用户完成 24 轮，72 次请求均通过。报价、支付、提现的 P95 分别为 227.41、454.63、290.33 毫秒。可用金额增加 360 元，冻结增加 120 元，对账无差异。
- 提高到 8 个虚拟用户时，首次出现本地网关拒绝连接。将两个 Python 替身的[连接等待队列](https://docs.python.org/3.12/library/socketserver.html#socketserver.BaseServer.request_queue_size)从 5 提至 64，业务服务的并发限制保持原值。用 `--vus 8 --iterations 48` 重跑，144 次请求均通过，报价、支付、提现 P95 分别约 1.09、1.04、1.01 秒。可用金额增加 720 元，冻结增加 240 元，对账无差异。
