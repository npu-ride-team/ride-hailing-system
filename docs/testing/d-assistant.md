# D 账单助手与异常分析（28–33）

| 编号与参考 | 应用与代码位置 |
| --- | --- |
| 28 [朴素贝叶斯](https://scikit-learn.org/stable/modules/naive_bayes.html) | 乘客查实际账单后打开[账单助手](../../frontend/d/src/components/FareAssistant.vue)。[本地分类](../../services/pricing/src/main/java/cn/npu/pricing/QuestionModel.java)识别差额、里程、时长、规则及范围外问题 |
| 29 [检索增强生成](https://arxiv.org/abs/2005.11401) · [结构化输出](https://docs.ollama.com/capabilities/structured-outputs) | [服务端](../../services/pricing/src/main/java/cn/npu/pricing/FareAssistant.java)先核验订单权限，按报价取锁定规则与结算分项，附原单和版本。[回答生成](../../services/pricing/src/main/java/cn/npu/pricing/EvidenceWriter.java)默认使用受约束的事实句，避免模型生成金额 |
| 30 [近邻检索](https://scikit-learn.org/stable/modules/neighbors.html) | 管理端「资金核查」展开[资金异常分析](../../frontend/d/src/components/RiskReview.vue)。[三个近邻](../../services/payment/src/main/java/cn/npu/payment/DifferenceGuide.java)根据实记与应记比例、差额匹配模拟复核案例。仅建议检查方向、单位、重复或舍入，证据不足时提示人工比对 |
| 31 [稳健异常检测](https://www.itl.nist.gov/div898/handbook/eda/section3/eda35h.htm) | [风控提示](../../services/payment/src/main/java/cn/npu/payment/RiskAnalysis.java)检查 10 分钟内同账户至少 4 笔同类申请。近 24 小时每类最多 1,000 笔，满 8 笔后按中位数与绝对偏差中位数找偏高金额。差额至少 10 元，避免几分钱波动误报。逐笔对账仍按分核对 |
| 32 [决策树](https://scikit-learn.org/stable/modules/tree.html) | [生成器](../../deploy/d-services/ai/generate_cases.py)从有理数计费样例学习金额分界，追加分界附近输入。[JUnit](../../services/pricing/src/quality/java/cn/npu/pricing/LearnedCasesTest.java)按独立算式验证 2,035 组输入。命令见[质量检查](./d-quality.md) |
| 33 [评测脚本](../../deploy/d-services/ai/evaluate.py) | 调高当前价格后再问历史账单，检查意图、数字、拒答、引用与延迟。2026-12-13 本机 14/14 个固定样例命中，11/11 个计费问题引用正确，耗时中位数 123.7 ms，P95 为 298.7 ms。仅反映这组本地样例 |

复验时打包两项 D 服务后执行 `python deploy/d-services/ai/evaluate.py`。脚本自行启动 H2 和本地替身。账单问答使用 `POST /api/pricing/orders/{orderId}/assistant`，只读风险提示使用 `GET /api/finance/risk-analysis`，不自动扣款或更改单据。

默认全程本地推理。仅在宿主机已运行本地 Ollama 时可设置 `D_OLLAMA_MODEL`，向回环地址发送类别和费用事实，由模型安排句序。若缺句、改写金额或超时，回退本地结果。本次未启动 Ollama，未接入云模型。费率与资金决策始终由业务程序执行。
