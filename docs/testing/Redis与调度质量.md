# Redis 与调度质量

对应[需求分工与接口对接表](../网约车系统需求分工与接口对接表.md)中的 IF-02、04、07、09。业务接口与数据库表保持兼容。代码路径从 `backend/src/main/java/com/rh` 起算。

| 环节 | 改动和检查点 | 代码 |
| --- | --- | --- |
| 位置入库 | 司机行锁、采集时间和数据库唯一索引决定是否接收。事务提交后才更新 Redis 位置及序号，回滚不留假位置或错误序号 | `dispatch/domain/service/LocationService`、`dispatch/infra/redis/SeqGuard` |
| 城市 GEO | Lua 同步维护坐标与采集时间，拒绝回退位置。每次写入最多清理 64 个过期成员，两倍定位有效期无写入即整桶过期 | `dispatch/infra/redis/DriverGeoIndex` |
| 派单 | 数据库批量排除未过期的待接邀请。核验城市、精度、距离、车型与资格，无可用缓存候选时回查并批量补索引。正式派单前仍锁定司机再检查 | `dispatch/domain/service/{CandidateFilter,DispatchEngine}`、`dispatch/infra/persistence/WorkStatusRepository` |
| 缓存故障 | 首次失败进入 OPEN，冷却期间跳过 Redis，届时仅放行一次真实请求探测。失败继续冷却，成功恢复。日志仅记操作类型和异常类别 | `common/cache/RedisGate`、`map/infra/cache/CacheStore` |
| 路线 | 单进程合并同一坐标和策略的并发请求。命中时核对数据库中的路线键、编号、距离、时间和有效期。缓存不超过原快照剩余寿命 | `map/domain/service/RouteService`、`map/infra/persistence/RouteCacheRepository` |

## 如何观察

调度和地图共用熔断状态。首次请求前为 UNKNOWN，正常为 UP，故障为 OPEN，恢复探测为 HALF_OPEN。冷却默认 5 秒，可用 `RH_CACHE_REDIS_COOLDOWN` 调整。首次连接超时可用 `SPRING_DATA_REDIS_CONNECT_TIMEOUT` 覆盖。管理端按实测请求观察状态，空闲时不会定时探测。

| Micrometer 指标 | 维度 | 含义 |
| --- | --- | --- |
| `ride.redis.operations` | operation、result | success 为命令返回，error 为执行异常，skipped 为冷却或探测期间跳过 |
| `ride.dispatch.candidates` | source | geo、database、none 分别为 GEO 找到候选、回查数据库找到候选、两者均无候选。按匹配轮次统计 |
| `ride.map.cache` | result | hit、miss 统计 Redis 取值结果，读取失败和跳过不计入分母。业务仍需解析和校验 |

## 隔离复验

常规测试 `RedisGateTest` 和 `RouteCacheQualityTest` 不需要实际 Redis，覆盖单探测、迟到响应、重试、并发回源与报价快照校验。真实实例演练为单独的 `RedisRecoveryIT`。在仓库根目录使用 JDK 21 和 Maven，指定已安装且可信的本地 redis-server 可执行文件。

```powershell
$env:RIDE_REDIS_TEST_EXECUTABLE = (Get-Command redis-server.exe -ErrorAction Stop).Source
mvn.cmd -B -f backend/pom.xml "-Dtest=RedisRecoveryIT" test
```

测试自建随机回环端口、一次性口令、关闭持久化的 Redis 和 H2 内存库。仅强制停止自己创建的测试进程。无需提供共享库或 Redis 地址，不能以此测试替换线上服务。

本轮使用 Windows、JDK 21、Redis 5.0.14.1 和 H2。Redis 可执行文件来自 [Maven Central 的 embedded-redis 1.4.3](https://repo.maven.apache.org/maven2/com/github/codemonstur/embedded-redis/1.4.3/)，仅用于本机隔离验证。项目和 CI 未新增二进制依赖。

1. 检查地图读写、TTL、位置排序、乱序输入、回滚与推送节流。限取一位司机时，最近司机有待接邀请，仍能选到下一位。
2. 停止临时 Redis 后，同一位置仍能匹配到合规司机。演练将冷却设为 2 秒，实测 1 次失败、101 次跳过，包含一次 GEO 回填和 100 次缓存读取。
3. 空实例重启后，过冷却期首次查询从数据库恢复位置，下一次直接命中 GEO。状态回到 UP，恢复计数 1。五轮候选中 GEO 命中 2 轮、数据库返回 3 轮。

本轮未验证 Redis 集群或多机部署。司机位置为派单提示，网络故障期间数据库仍是业务判断依据。索引部分缺失时，已命中的合格司机可能优先于暂未补入索引的更近司机。该测试不验证真实高德连通性或实车定位精度。
