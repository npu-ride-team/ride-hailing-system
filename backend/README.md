# backend —— 统一后端

这是仓库唯一后端，负责订单、身份、城市计价、账单、支付、钱包，以及地图、派单、实时推送。
成员分工仍然是：A 订单、B 身份资料、C 地图调度、D 计价资金；C 的能力现在作为
`com.rh.*` 模块在同一个进程内运行。

技术栈：**Java 21、Spring Boot 3.3.5、Spring JDBC、H2 / MySQL 8、Redis（可选）**。

```bash
mvn -B verify                     # 单元、契约、资金与并发测试
mvn -B -DskipTests package        # 生成 target/ride-backend-0.1.0.jar
java -jar target/ride-backend-0.1.0.jar
```

直接运行后端默认监听 `127.0.0.1:8080`。从仓库根目录执行 `start-local.ps1` 可保持 H2 工作目录一致，默认数据库在 `backend/data/ride`。检查 `GET /api/ui/manifest`，当 `integrated` 为 `false` 时，静态页面仅提供历史订单查询、钱包、个人资料、管理员审核和计价等功能。

## 一体化运行

从仓库根目录执行 `.\start-unified.ps1`，打开 [统一入口](http://127.0.0.1:8083/)，确认 `integrated` 为 `true`。脚本将前端与后端打成同一应用，默认使用 `backend/data/unified.mv.db`。启动参数、地图配置和浏览器回归见[一体化联调指南](../docs/testing/一体化联调.md)。

- 乘客搜索地点后按高德路线编号报价，使用同一报价和幂等键提交订单。路线失效时需重新规划。
- 司机资格与车辆由管理员审核。司机工作台采集设备定位，系统据此筛选候选、发送派单并校验行程节点。
- 司机结算后由乘客本人核对账单并支付。支付和提现保留教学渠道，仅操作系统内账务。

## 包结构

| 包 | 职责 |
| --- | --- |
| `cn.npu.ride` | 用户、订单状态机、计价规则/报价/账单、钱包/支付/退款、静态联调页 |
| `cn.npu.ride.integration` | 统一装配、登录令牌身份解析、C 的本地 Port 适配器、C 兼容 API |
| `com.rh.common` | 统一响应体、错误码、ULID、坐标与时间工具 |
| `com.rh.web3` | traceId、统一异常、身份过滤器与参数解析、内部令牌 |
| `com.rh.dispatch` | 工作状态、位置轨迹、候选筛选、派单、超时任务、发件箱 |
| `com.rh.map` | 高德区划/地址/路线、Redis + DB 缓存、失败降级 |
| `com.rh.notify` | SSE ticket、连接注册、心跳、幂等投递 |

## 统一后的关键变化

1. 原 `CityClient / OrderClient / UserClient / NotifyClient` 四个 HTTP 适配器被本地 Port
   实现替代，不再需要下游端口或 contract-mock。
2. 订单状态仍由 `OrderService` 单点迁移；C 的 1—9 状态码在 `LocalOrderPort` 边界转换。
3. 原三套 `application.yml` 合并为本目录一份；`schema.sql` + `schema-c.sql` 同库建表。
4. `Clock`、配置绑定和身份解析各保留一份，避免多服务 Bean 冲突。

## 环境变量

| 变量 | 说明 |
| --- | --- |
| `SERVER_ADDRESS` / `SERVER_PORT` | 监听地址与端口，默认 `127.0.0.1:8080` |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | 默认 H2 文件库；容器内指向 MySQL `ride` |
| `RH_REDIS_HOST` / `RH_REDIS_PORT` / `RH_REDIS_PASSWORD` | 可选；缺失时自动降级 |
| `RIDE_ADMIN_USERNAME` / `RIDE_ADMIN_PASSWORD` | 首次启动创建管理员，密码至少 12 位 |
| `AMAP_WEB_KEY` / `AMAP_SIGN_PRIVATE_KEY` | 高德 Web 服务 Key，仅服务端使用 |

真实口令与 Key 不进入仓库。接口与端口以 `docs/design/service-catalog.md` 为准。
