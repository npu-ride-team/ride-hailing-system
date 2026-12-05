# database —— 建库脚本与表结构约定

本仓库有**两条并行的后端实现线**，表结构来源不同，先看清楚再改：

| 实现线 | 目录 | 表结构来源 | 默认库 |
| --- | --- | --- | --- |
| 本地联调单体（A/D） | `backend/` | `backend/src/main/resources/schema.sql`（应用启动时初始化） | H2 文件库 `./data/ride`，可用 `DB_URL` 指向 MySQL |
| C 的三服务 | `backend-services/` | 各服务内 Flyway 迁移 `src/main/resources/db/migration/V*.sql` | MySQL：`rh_dispatch` / `rh_map` / `rh_notify` |

## C 三服务的 DDL 唯一权威来源

**表结构不在本目录维护**，在各服务内：

| 服务 | 迁移目录 |
| --- | --- |
| dispatch-service | `backend-services/services/dispatch-service/src/main/resources/db/migration/` |
| map-service | `backend-services/services/map-service/src/main/resources/db/migration/` |
| notify-service | `backend-services/services/notify-service/src/main/resources/db/migration/` |

理由：《开发计划 V0.3》§5.2 允许「根目录 database/ 或服务内迁移目录」二选一。本项目选服务内，
因为每个服务独占自己的 schema，服务自包含才能在容器 / CI 中自动迁移，且不会与队友互相覆盖。

## 本目录内容

| 路径 | 用途 | 是否自动执行 |
| --- | --- | --- |
| `bootstrap/00_create_schemas.sql` | 建 `rh_dispatch` / `rh_map` / `rh_notify` 三个 schema 与独立账号 | MySQL 容器首次初始化时自动执行 |

## 编写约定

- 编号递增、不复用：`V001__init.sql`、`V002__add_driver_status.sql`；
- **已在共享环境执行过的脚本不要改写**，要变更就新增下一个编号；
- 合并前检查编号是否与他人冲突、表结构是否与单体线的 `schema.sql` 语义一致（同名字段口径要统一）；
- 不提交真实数据备份、导出文件或用户数据（`.gitignore` 已忽略 `*.sql.gz` / `*.dump`）。

## 何时会「迁移不生效」

MySQL 官方镜像只在 **数据卷为空** 时执行 `docker-entrypoint-initdb.d`。若改了
`bootstrap/00_create_schemas.sql`，需要先删卷再起：

```bash
docker compose -f deploy/compose.dev.yaml down -v
docker compose -f deploy/compose.dev.yaml --env-file deploy/.env up -d
```

表结构变更请改对应服务下的 `V<N>__xxx.sql`，服务启动时由 Flyway 自动执行。

## 验证

```bash
# 三服务库
mysql -h127.0.0.1 -P3307 -urh_dispatch -p -e "show tables" rh_dispatch

# 单体线（H2）由应用自己建表，直接看启动日志或访问 :8080
```
