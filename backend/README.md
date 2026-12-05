# 后端

A 负责订单，B 负责身份与资料，C 负责地图调度，D 负责城市计价资金；各人承担业务域前后端与验证。D 的操作和验收见 [D 同学交付与验收](../docs/D同学交付与验收.md)。

已生成Java17、Spring Boot2.7.18、Spring JDBC后端。使用Maven3.6.3+在本目录执行 `mvn package` 构建并运行测试，再执行 `java -jar target/ride-backend-0.1.0.jar`。建议直接使用根目录start-local.ps1，确保工作目录一致。

订单创建和状态变更统一通过订单模块。A B C 不各自直接更新订单状态。认证、计价和通知使用统一接口；同一订单被重复接单、重复支付时应得到可解释且一致的结果。

默认端口8080，仅本机访问，健康检查/api/health，页面/。默认H2数据保存在backend/data，重启后令牌失效、订单保留。默认没有管理员密码；设置RIDE_ADMIN_PASSWORD至少12位即可首次创建admin，已有密码不会被重置。

环境变量包括SERVER_ADDRESS（局域网设0.0.0.0）、SERVER_PORT、RIDE_ADMIN_USERNAME、RIDE_ADMIN_PASSWORD，以及DB_URL、DB_USER、DB_PASSWORD。真实密码不进入仓库。

切换MySQL8时先创建独立UTF8MB4数据库及业务用户；DB_URL设置为jdbc:mysql://127.0.0.1:3306/ride?serverTimezone=Asia/Shanghai，并配置用户名密码。schema.sql负责建表；H2数据不会自动迁移。当前自动测试基于H2，真实MySQL尚待验证。

API见docs/api/本地接口.md，启动及验收见docs/明早联调操作.md。当前单进程、原生HTML联调页，不是最终微服务架构和Vue三端；未接入真实地图、短信、支付、Redis、Nacos或Kafka。
