# D 软件质量与依赖检查（23–27）

工具放在 [计价](../../services/pricing/pom.xml)与[资金](../../services/payment/pom.xml)模块的 `quality` 配置，输出到各模块 `target/quality`。不改变团队公共流水线。

| 编号与技术参考 | 应用、问题与本机结果（2026-12-13） |
| --- | --- |
| 23 [JaCoCo](https://www.jacoco.org/jacoco/trunk/doc/maven.html) | 定位遗漏测试的代码行。`site/jacoco/index.html` 中计价 572/683 行（83.7%），资金 741/895 行（82.8%） |
| 24 [ArchUnit](https://www.archunit.org/userguide/html/000_Index.html) | [计价](../../services/pricing/src/quality/java/cn/npu/pricing/BoundariesTest.java)和[资金](../../services/payment/src/quality/java/cn/npu/payment/BoundariesTest.java)限制相互导入、跨域私有类依赖及核心计算层引用 HTTP 适配代码 |
| 25 [jqwik](https://jqwik.net/docs/current/user-guide.html) | [属性测试](../../services/pricing/src/quality/java/cn/npu/pricing/FarePropertyTest.java)生成 1,500 组距离、时长和费率，检查总额、单调性及舍入 |
| 26 [PIT](https://pitest.org/quickstart/maven/) | [单价边界用例](../../services/pricing/src/test/java/cn/npu/pricing/RoundingBoundaryTest.java)最初仅捕获 8/10 个变异。加入非 1 单价后检测出乘除替换，最终为 10/10。范围仅为计价核心 `Fares.Rule` |
| 27 [CycloneDX](https://github.com/CycloneDX/cyclonedx-maven-plugin) · [OSV](https://google.github.io/osv.dev/post-v1-querybatch/) | 生成 `bom.json` 并[按公开组件坐标查询](../../deploy/d-services/check-osv.py)。计价 51 个、资金 43 个组件，各有 17 个组件匹配公告，两服务有重叠。详情在本地 `osv.json`，需结合实际调用复核和安排升级 |

## 复验

使用 JDK 17、Maven 3.9 和带 scikit-learn 的 Python，联网生成清单。计价 30 项、资金 44 项测试全部通过，包含质量配置新增用例。

```sh
python deploy/d-services/ai/generate_cases.py
mvn -B -f services/pricing/pom.xml -Pquality verify "-Dd.learnedCases=true" org.pitest:pitest-maven:mutationCoverage
mvn -B -f services/payment/pom.xml -Pquality verify
python deploy/d-services/check-osv.py --public-packages
```

OSV 查询只发送白名单中的第三方组件名称和版本。[Trivy 本地扫描](../../deploy/d-services/quality-scan.py)可改用 `python deploy/d-services/quality-scan.py --cache 本地数据库目录`，需要预先准备[漏洞数据库](https://trivy.dev/latest/docs/target/sbom/)。本次 Trivy 数据库下载失败，Java 扫描结果来自 OSV。前端 `npm audit --omit=dev` 为 0，升级 D 的 Vitest 后完整审计仍有 5 项中等风险的开发依赖。公告匹配不等于已验证可利用。
