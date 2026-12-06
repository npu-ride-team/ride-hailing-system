-- 由 MySQL 容器首次初始化时自动执行（挂载到 /docker-entrypoint-initdb.d）。
-- 手动执行：mysql -h127.0.0.1 -P3307 -uroot -p < database/bootstrap/00_create_schemas.sql
--
-- 统一后端只有一个数据库 `ride`。表结构由应用启动时执行：
--   backend/src/main/resources/schema.sql
--   backend/src/main/resources/schema-c.sql
-- 本文件只负责建库、建账号与授权。

CREATE DATABASE IF NOT EXISTS `ride`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'ride_app'@'%' IDENTIFIED BY 'ride_app_pwd';
GRANT ALL PRIVILEGES ON `ride`.* TO 'ride_app'@'%';

FLUSH PRIVILEGES;
