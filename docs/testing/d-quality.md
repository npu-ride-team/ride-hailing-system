# D 软件质量与依赖检查（23–27）

工具放在 [计价](../../services/pricing/pom.xml)与[资金](../../services/payment/pom.xml)模块的 `quality` 配置，输出到各模块 `target/quality`。不改变团队公共流水线。

| 编号与技术参考 | 应用、问题与本机结果（2026-12-13） |
| --- | --- |
| 23 [JaCoCo](https://www.jacoco.org/jacoco/trunk/doc/maven.html) | 定位遗漏测试的代码行。`site/jacoco/index.html` 中计价 594/702 行（84.6%），资金 881/1,038 行（84.9%） |
| 24 [ArchUnit](https://www.archunit.org/userguide/html/000_Index.html) | [计价](../../services/pricing/src/quality/java/cn/npu/pricing/BoundariesTest.java)和[资金](../../services/payment/src/quality/java/cn/npu/payment/BoundariesTest.java)限制相互导入、跨域私有类依赖及核心计算层引用 HTTP 适配代码 |
| 25 [jqwik](https://jqwik.net/docs/current/user-guide.html) | [属性测试](../../services/pricing/src/quality/java/cn/npu/pricing/FarePropertyTest.java)生成 1,500 组距离、时长和费率，检查总额、单调性及舍入 |
| 26 [PIT](https://pitest.org/quickstart/maven/) | [单价边界用例](../../services/pricing/src/test/java/cn/npu/pricing/RoundingBoundaryTest.java)最初仅捕获 8/10 个变异。加入非 1 单价后检测出乘除替换，最终为 10/10。另测资金 `Ledger` 为 17/18，余下变异将正数判断改成非负判断，零金额已在同一条件中提前拒绝 |
| 27 [CycloneDX](https://github.com/CycloneDX/cyclonedx-maven-plugin) · [OSV](https://google.github.io/osv.dev/post-v1-querybatch/) | 生成 `bom.json` 并[按公开组件坐标查询](../../deploy/d-services/check-osv.py)。计价从 17/51 降至 0/65，资金从 17/43 降至 0/58（匹配公告的组件数 / 本次扫描组件数）。结果在各自的 `osv.json` |

## 复验

使用 JDK 17、Maven 3.9 和带 scikit-learn 的 Python，联网生成清单。计价 32 项、资金 54 项测试全部通过，包含质量配置新增用例。

```sh
python deploy/d-services/ai/generate_cases.py
mvn -B -f services/pricing/pom.xml -Pquality verify "-Dd.learnedCases=true" org.pitest:pitest-maven:mutationCoverage
mvn -B -f services/payment/pom.xml -Pquality verify org.pitest:pitest-maven:mutationCoverage
python deploy/d-services/check-osv.py --public-packages
```

OSV 查询仅发送白名单内的第三方组件名和版本。第 111 项将 D 的两个独立服务迁至 [Spring Boot 4.1.3](https://docs.spring.io/spring-boot/4.1/system-requirements.html)，验证了 Java 17、Jakarta、Jackson 3 和 MySQL。新版构建显式输出清单，扫描脚本拒绝旧清单和不匹配的服务版本。

前端在 [package.json](../../frontend/d/package.json) 限定 js-beautify 下的 glob 14.0.6 和 minimatch 11.0.13。进入 frontend/d 依次运行 `npm ci`、`npm test`、`npm run build`、`npm audit` 和 `npm audit --omit=dev`。37 项测试通过，完整审计由 5 项中等风险降至 0，运行依赖保持 0。以上结果只覆盖本次扫描的版本，不含团队默认应用、实验侧车和容器镜像。

升级前先备份需保留的旧 H2 文件，用旧版导出 SQL，再导入新版空库并核账。本轮在新建的隔离数据库验证，未迁移个人库。

Windows 下若 PIT 子进程提示找不到 CoverageMinion，本次用英文路径的临时源码副本和 Maven 缓存离线运行通过。
