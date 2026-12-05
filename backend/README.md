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

默认端口 8080，仅监听本机。建议从仓库根目录执行 `start-local.ps1`，确保 H2 的
工作目录一致（`backend/data/ride`）。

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
| `RH_DEMO_ENABLED` | 本地演示审核与造单入口，联网必须 `false` |
| `AMAP_WEB_KEY` / `AMAP_SIGN_PRIVATE_KEY` | 高德 Web 服务 Key，仅服务端使用 |

真实口令与 Key 不进入仓库。接口与端口以 `docs/design/service-catalog.md` 为准。
