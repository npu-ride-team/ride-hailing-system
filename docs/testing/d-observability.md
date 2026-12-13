# D 计价与资金监控（16–19）

| 编号与参考 | 解决的问题、应用与代码 |
| --- | --- |
| 16 [Prometheus](https://prometheus.io/docs/prometheus/latest/configuration/configuration/) | [计价](../../services/pricing/src/main/java/cn/npu/pricing/ServiceMetrics.java)记录报价总时长与次数，[资金](../../services/payment/src/main/java/cn/npu/payment/ServiceMetrics.java)提供近 15 分钟支付结果、积压、死信和最近对账。独立令牌保护 `/internal/prometheus`，不公开业务单号 |
| 17 [Grafana 自动配置](https://grafana.com/docs/grafana/latest/administration/provisioning/) | [六个面板](../../deploy/d-services/monitor/ride.json)集中看成功率、报价均耗时、待送达事件、对账差异、服务错误和日志。窗口内没有支付时成功率留空 |
| 18 [Alertmanager](https://prometheus.io/docs/alerting/latest/configuration/) | [告警规则](../../deploy/d-services/monitor/alerts.yml)识别异常支付、通知积压、对账不平或停跑、服务失联。[本地接收器](../../deploy/d-services/monitor/receiver.py)仅输出告警名与状态 |
| 19 [Alloy 与 Loki](https://grafana.com/docs/alloy/latest/reference/components/loki/loki.process/) | [采集管线](../../deploy/d-services/monitor/config.alloy)只保留请求方法、路由模板、状态和耗时，过滤请求标识与无关日志。日志查询按服务名筛选 |

## 复验

独立 Compose 在 [D 服务启动步骤](../../deploy/d-services/README.md)的基础上叠加 [compose.monitor.yml](../../deploy/d-services/compose.monitor.yml)，另设随机 `D_MONITOR_TOKEN`（至少 32 个字符）和独立 `D_GRAFANA_PASSWORD`。Grafana、Prometheus、Alertmanager 分别仅绑定本机 3000、9090、9093 端口。请使用独立演示项目和单实例服务，资金量规为整库快照。

在仓库根运行以下命令。可执行文件放入 PATH，或给两个 Python 脚本传入 `--tools 便携工具目录`。运行前打包 D 两个服务。

```sh
promtool test rules deploy/d-services/monitor/rules-test.yml
amtool check-config deploy/d-services/monitor/alertmanager.yml
alloy validate deploy/d-services/monitor/config.alloy
python deploy/d-services/monitor/test_monitor.py
python deploy/d-services/monitor/test_logs.py
```

2026-12-13 在本地启动 Prometheus 和 Alertmanager。两个服务均拒绝无令牌采集，模拟 3 笔支付失败后收到告警。规则测试覆盖触发、持续时间和恢复。[指标测试](../../deploy/d-services/monitor/test_monitor.py)执行了看板的 5 条 PromQL 查询。[日志测试](../../deploy/d-services/monitor/test_logs.py)用 Alloy 向 Loki 发送两个服务的样例日志，查询只返回 2 条脱敏结果。Grafana 面板已预配置，便携包下载超时，未验证实际渲染。Docker 组合未启动。
