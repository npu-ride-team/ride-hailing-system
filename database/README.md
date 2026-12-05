# database —— 建库脚本与演示数据

## 唯一权威来源

**表结构（DDL）的唯一权威来源是各服务内的 Flyway 迁移**，不在本目录维护：

| 服务 | 迁移目录 |
| --- | --- |
| dispatch-service | `backend-services/services/dispatch-service/src/main/resources/db/migration/` |
| map-service | `backend-services/services/map-service/src/main/resources/db/migration/` |
| notify-service | `backend-services/services/notify-service/src/main/resources/db/migration/` |

理由：《开发计划 V0.3》§5.2 允许「根目录 database/ 或服务内迁移目录」二选一。本项目选服务内，
因为每个服务独占自己的 schema，服务自包含才能在容器/CI 中自动迁移，且不会与队友互相覆盖。

## 本目录内容

| 路径 | 用途 | 是否自动执行 |
| --- | --- | --- |
| `bootstrap/00_create_schemas.sql` | 建 `rh_dispatch` / `rh_map` / `rh_notify` 三个 schema 与独立账号 | MySQL 容器首次初始化时自动执行 |

## 何时会「迁移不生效」

MySQL 官方镜像只在 **数据卷为空** 时执行 `docker-entrypoint-initdb.d`。若改了
`00_create_schemas.sql`，需要先删卷再起：

```bash
docker compose -f deploy/compose.dev.yaml down -v
docker compose -f deploy/compose.dev.yaml --env-file deploy/.env up -d
```

表结构变更请改对应服务下的 `V<N>__xxx.sql`，服务启动时由 Flyway 自动执行，**不要**手改已执行过的脚本。

## 验证

```bash
mysql -h127.0.0.1 -P3307 -urh_dispatch -prh_dispatch_pwd -e "show tables" rh_dispatch
```
