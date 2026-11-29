-- 由 MySQL 容器首次初始化时自动执行（挂载到 /docker-entrypoint-initdb.d）。
-- 手动执行：mysql -h127.0.0.1 -P3307 -uroot -p < database/bootstrap/00_create_schemas.sql
--
-- 职责边界：
--   本文件只负责「建库 + 建账号 + 授权」。
--   表结构（DDL）的唯一权威来源是各服务内的 Flyway 迁移：
--     backend/services/dispatch-service/src/main/resources/db/migration/
--     backend/services/map-service/src/main/resources/db/migration/
--     backend/services/notify-service/src/main/resources/db/migration/
--   见 database/README.md。

CREATE DATABASE IF NOT EXISTS `rh_dispatch`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS `rh_map`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS `rh_notify`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 每个服务独立账号，避免服务之间误写对方 schema（service-catalog INV-04）
CREATE USER IF NOT EXISTS 'rh_dispatch'@'%' IDENTIFIED BY 'rh_dispatch_pwd';
CREATE USER IF NOT EXISTS 'rh_map'@'%'      IDENTIFIED BY 'rh_map_pwd';
CREATE USER IF NOT EXISTS 'rh_notify'@'%'   IDENTIFIED BY 'rh_notify_pwd';
CREATE USER IF NOT EXISTS 'rh_reader'@'%'   IDENTIFIED BY 'rh_reader_pwd';

GRANT ALL PRIVILEGES ON `rh_dispatch`.* TO 'rh_dispatch'@'%';
GRANT ALL PRIVILEGES ON `rh_map`.*      TO 'rh_map'@'%';
GRANT ALL PRIVILEGES ON `rh_notify`.*   TO 'rh_notify'@'%';

-- 只读账号：联调用（管理端/其他服务排障时不带写权限）
GRANT SELECT ON `rh_dispatch`.* TO 'rh_reader'@'%';
GRANT SELECT ON `rh_map`.*      TO 'rh_reader'@'%';
GRANT SELECT ON `rh_notify`.*   TO 'rh_reader'@'%';

FLUSH PRIVILEGES;
