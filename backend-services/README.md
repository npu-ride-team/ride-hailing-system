# backend-services —— C 的三服务实现（微服务线）

本目录是 C 负责的地图 / 调度 / 推送三个服务，与同级的 `backend/`（本地联调单体）是**两条并行的实现线**，
互不参与对方的构建：

| 目录 | 内容 | 构建方式 | 默认端口 |
| --- | --- | --- | --- |
| `backend/` | `cn.npu.ride` 单体（Spring Boot 2.7 + H2/MySQL），含计价、支付、订单联调页面 | `mvn -f backend/pom.xml package` | 8080 |
| `backend-services/` | `com.rh.*` 三服务（Spring Boot 3.3 + MySQL + Redis），C 的交付实现 | `mvn -f backend-services/pom.xml package` | 8093/8094/8095 |

## 结构

```
backend-services/
├─ pom.xml                 聚合 4 个模块（本目录是独立 Maven 根，不继承 backend/）
├─ Dockerfile              多阶段：一次 mvn package，三个 runtime stage 各取一个 jar
├─ maven-settings.xml      阿里云镜像（构建慢时使用）
├─ platform/
│  ├─ rh-common            零依赖契约内核：统一响应体、错误码、ULID、地理/时间工具
│  └─ rh-web3              Spring Boot 3 横切：traceId、统一异常、身份解析、内部令牌
└─ services/
   ├─ dispatch-service     司机工作状态、位置轨迹、派单引擎、发件箱中继（8093）
   ├─ map-service          高德区划/地址/路线 + 两级缓存（8094）
   └─ notify-service       一次性 ticket、SSE 连接、心跳、幂等投递（8095）
```

## 运行

容器（推荐，含 MySQL/Redis 与三端前端）：

```bash
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build dispatch-service map-service notify-service
```

本地直跑（需先有 MySQL 与 Redis，并执行 `database/bootstrap/00_create_schemas.sql`）：

```bash
mvn -f backend-services/pom.xml -DskipTests package
java -jar backend-services/services/dispatch-service/target/dispatch-service-0.1.0-SNAPSHOT.jar
java -jar backend-services/services/map-service/target/map-service-0.1.0-SNAPSHOT.jar
java -jar backend-services/services/notify-service/target/notify-service-0.1.0-SNAPSHOT.jar
```

表结构由各服务内 `src/main/resources/db/migration/V*.sql` 经 Flyway 自动创建，
`database/bootstrap/` 只负责建库与账号。

## 设计说明

- 服务边界、时序、数据模型与取舍：`docs/design/c-architecture.md`
- 跨服务契约：`docs/api/contracts/IF-04.md`（路线）、`IF-07.md`（派单）、`IF-09.md`（位置/轨迹）、`IF-10.md`（SSE）
- 验收用例与实测记录：`docs/testing/c-acceptance.md`
