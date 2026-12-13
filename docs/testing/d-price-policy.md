# D 调价方案与试算（34–38）

在独立工作台进入「城市与计价」，选择已开通城市，在「价格规则」填入拟定单价，再到「调价方案」试算或存草稿。仅显式发布后启用演示策略。报价时刻由服务端确定，按北京时间计算，金额以分表示。

| 编号 | 应用与问题 | 代码和设计依据 |
| --- | --- | --- |
| 34 夜间计价 | 以开始小时为含、结束小时为不含，支持 22 时到次日 6 时跨午夜。命中时一次性加收 | [Schedule.at](../../services/pricing/src/main/java/cn/npu/pricing/PricePolicies.java) · [ZonedDateTime](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/time/ZonedDateTime.html) |
| 35 节假日计价 | 管理员指定日期和每单加价，重复日期只记一次。可与夜间费叠加，报价、账单单列两项 | [费用明细](../../frontend/d/src/components/FareDetails.vue) · [LocalDate](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/time/LocalDate.html) |
| 36 规则审批 | 草稿经审核后发布，可撤回。保存四步的操作者和时间，行锁防止重复发布 | [管理接口](../../services/pricing/src/main/java/cn/npu/pricing/PricePolicyApi.java) · [MySQL 锁定读](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking-reads.html) |
| 37 定时生效 | 新报价按生效时间选版本。撤回后回到上一可用版本，已报价的行程仍按原规则和原附加费结算 | [计价](../../services/pricing/src/main/java/cn/npu/pricing/Pricing.java) · [版本及快照表](../../services/pricing/src/main/resources/db/migrations/V5__price_policy.sql) · [Effectivity](https://martinfowler.com/eaaDev/Effectivity.html) |
| 38 调价模拟 | 以同一距离、时长和试算时刻比较既有方案与拟定方案。试算不保存报价、不改变规则 | [试算表单](../../frontend/d/src/components/PricePolicies.vue) · [可控时钟](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/time/Clock.html) |

**接口**　管理员以 `/api/pricing/policies` 为前缀，POST 保存草稿，GET 按 `cityCode`、`vehicleType`、`page` 查询，POST `/{id}/APPROVE`、`/{id}/PUBLISH`、`/{id}/WITHDRAW` 逐步操作，POST `/simulate` 试算。[可运行请求样例](../../services/pricing/test-price-policy.py)包含完整参数。报价和账单的 `baseFen` 已含 `nightFen`、`holidayFen`，不要再次相加。

**演示限制**　单管理员模拟环境可自行审核。设置 `D_POLICY_INDEPENDENT_REVIEW=true` 后要求另一管理员审核。留空生效时间表示发布即生效，排期需按生效先后发布。城市车型首次发布审批方案后，原快速发布入口对此组合关闭。回退不支持 V5 的服务前应停止写入，避免旧版直接取最高版本。

**独立实测**　[5 项后端用例](../../services/pricing/src/test/java/cn/npu/pricing/PricePolicyTests.java)与 [3 项组件用例](../../frontend/d/tests/price-policies.test.js)通过。打包计价服务后，仓库根运行 `python services/pricing/test-price-policy.py`。在临时 MySQL 上，5 公里 10 分钟原价 15 元，起步费提高 1 元、模拟时段加 2 元、指定日期加 3 元，试算与正式报价均为 21 元。撤回后新报价回到 15 元，原行程按 7 公里 20 分钟结算为 26 元。
