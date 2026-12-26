# 代码风格统一验证记录

基准提交：`27ee71a3661b98ed339ad8dde77bc9d68beb31b8`。验证日期：2026-12-26。

本次以阿里 Java 规范中的排版、命名和控制分支约定为基础，统一现有 Java、Web、Python、PowerShell、SQL 及常用配置文件。功能依据是既有测试和格式前后的结构对照；自动工具通过不代表整本阿里手册的设计要求均已满足。

## 修改范围

- Java：统一 4 空格排版、导入顺序、显式导入和分支花括号；修正 35 个私有静态常量名及其引用；将 `LocalJobs` 移至同包同名文件，保留类、方法和 Spring bean 的身份。
- Web：统一 Vue、JS、TS、HTML、CSS 的排版。少数会影响模板空白或事件处理结果的位置有局部保留说明。
- Python、PowerShell、SQL：统一排版，工具在写入前检查语法树或非空白 token。PowerShell 使用 UTF-8 BOM 和 CRLF，避免 Windows PowerShell 5.1 读取中文时出现乱码。
- 工具：固定版本，提供 `npm run format`、`npm run format:check` 和 CI 检查，附项目级编辑器配置。
- 原有 14 份版本迁移文件按字节保留，由固定校验值守卫；业务依赖版本和既有依赖锁文件未改动。

## Java 测试及打包

以下均执行 Maven `verify`，失败、错误、跳过数均为 0，全部构建成功。

| 模块 | 测试数 |
| --- | ---: |
| `backend` | 147 |
| `services/pricing` | 29 |
| `services/payment` | 53 |
| `deploy/d-services/distributed` | 10 |
| 合计 | 239 |

本机 JDK 21 的 Mockito 动态 agent 挂载曾阻塞。最终验证使用相同依赖版本的 Byte Buddy agent 在 JVM 启动时加载：后端和分布式模块为 1.14.19，计价和资金模块为 1.18.17。通过 Surefire 的 `-DargLine=-javaagent:<本机 agent 路径>` 传入，不修改业务 POM、Mockito 配置或断言，不跳过测试。具体本机路径不属于仓库配置。

资金模块第一次打包因 Maven 下载依赖时 TLS 握手中断失败，原命令重试后 `verify` 完整通过。

## Web 测试及构建

| 范围 | 结果 |
| --- | --- |
| 乘客、司机、管理员端构建 | 通过 |
| 城市计价和资金前端构建 | 通过 |
| 客服静态资源构建 | 通过 |
| 三端 Node 测试 | 9 项通过 |
| 城市计价和资金 Vitest 测试 | 45 项通过 |
| 客服 Node 测试 | 9 项通过 |
| 分隔符检查器测试 | 3 项通过 |
| 团队共享工具测试 | 2 项通过 |
| 既有 Web/Node 测试合计 | 68 项通过 |

本机受限环境不能创建 npm workspace 符号链接。三端验证使用原锁文件的相同依赖版本，将工作区包放入本地 `node_modules` 的对应位置后构建；没有改动业务包清单或锁文件。普通开发环境仍使用项目原有的 `npm ci`。

## 格式化语义检查

| 对象 | 检查方法及结果 |
| --- | --- |
| Java | 对基准的 272 份源文件在临时目录重放获准的花括号和私有常量改名，按模块、包和顶级类型对照规范语法树。275 个顶级声明完全一致；导入单独审查，`LocalJobs` 按类型跨文件匹配 |
| Java 字符串 | 格式化前后检查字符串和字符字面量的实际值，包含文本块；一致 |
| Web | 181 份已修改的既有文件按 JS/TS 语法树、Vue 编译结果、CSS 结构或 HTML DOM 对照；一致 |
| XML、YAML、JSON | 19 份已修改的既有配置按解析结果对照；一致 |
| Python | 37 份既有 Python 源文件的 AST 一致，并通过 Python 3.10 语法解析 |
| PowerShell | 格式工具对照写入前后的语法结构和有效 token；10 份脚本及配置检查通过，并通过 5.1 语法解析；格式工具在 PowerShell 7 实际运行 |
| SQL | 11 份普通 SQL 文件的语句边界、非空白 token、字符串、注释和顺序保持一致；14 份历史迁移字节一致 |

这些对照针对已有代码，不把新增格式工具宣称为已经存在的业务代码对照结果。新增 Java 补花括号工具另有执行级回归用例：验证嵌套 `if/else`、循环、标签、尾随注释、字符串及文本块，格式前后运行输出相同。

## 统一工具终检

- `npm ci` 与 `npm run style:setup` 实际执行成功，重复安装验证成功。
- `npm run format` 和 `npm run format:check` 均执行成功：274 份 Java、272 份 Web/配置、39 份 Python、11 份普通 SQL、10 份 PowerShell 脚本/配置通过；Checkstyle 为 0 条违规。
- `npm run test:style` 为 1 项通过；与上述业务测试合计 308 项通过。
- 对检查前后的 735 份仓库文件进行 SHA-256 对照，检查及第二次完整格式化均未改变任何文件，确认重复运行稳定。
- `git diff --check` 和仓库分隔符检查通过。

新 GitHub 工作流已加入格式检查及转换工具回归测试，本记录描述本地执行结果；远端工作流需提交 PR 后实际运行。

## 复验入口

在仓库根目录，准备好开发环境后执行：

```powershell
npm ci
npm run style:setup
npm run format:check
npm run test:style
git diff --check
```

需要修正排版时执行 `npm run format`，随后再次检查并运行受影响模块的测试。格式工具只安装在仓库 `.style-tools` 和 `node_modules` 中；PowerShell 官方包经固定 SHA-512 校验，重复安装不修改已匹配的模块文件。

Java 业务复验命令为 `mvn -B -f <模块路径>/pom.xml verify`。如环境需要启动 agent，按上文传入与模块依赖匹配的本机路径。

本次没有重新执行真实地图定位、短信、MySQL/Redis 故障演练、压力测试或浏览器端整条行程验收；独立服务的额外 `quality` profile 未执行完整流水线，相关 Java 源码完成编译和语义对照。上述单元测试及结构检查不替代这些环境验收。

具体规范和编辑器设置见 [全仓库代码风格](../development/code-style.md)。
