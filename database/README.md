# database —— 建库脚本与表结构约定

统一后端只使用**一个数据库** `ride`，进程内通过 `cn.npu.ride`（A/B/D）与 `com.rh`
（C：地图/派单/推送）两个包协作。

| 表结构来源 | 说明 |
| --- | --- |
| `backend/src/main/resources/schema.sql` | 用户、订单、计价、账单、钱包与资金流水 |
| `backend/src/main/resources/schema-c.sql` | 司机工作状态、位置、派单任务、发件箱、路线缓存、推送事件 |

应用启动时按 `spring.sql.init.schema-locations` 顺序执行两份脚本，同时兼容
H2（本地默认）与 MySQL 8（Docker）。**不再使用 Flyway，也不再有三个独立 schema。**

## 本目录内容

| 路径 | 用途 | 是否自动执行 |
| --- | --- | --- |
| `bootstrap/00_create_schemas.sql` | 建 `ride` 库与 `ride_app` 账号 | MySQL 容器首次初始化时自动执行 |

## 已有旧数据卷

MySQL 镜像只在**数据卷为空**时执行 `docker-entrypoint-initdb.d`。如果此前运行过三服务版本，
需要重建开发数据卷（会清空本地演示数据）：

```bash
docker compose -f deploy/compose.dev.yaml down -v
docker compose -f deploy/compose.dev.yaml -f deploy/compose.apps.dev.yaml \
  --env-file deploy/.env up -d --build
```

或手动执行 `bootstrap/00_create_schemas.sql` 后重启后端。

## 验证

```bash
mysql -h127.0.0.1 -P3307 -uride_app -p -e "show tables" ride
curl http://localhost:8080/api/health
```

H2 本地默认库位于 `backend/data/ride.mv.db`（已被 `.gitignore` 忽略）。
