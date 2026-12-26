# 全仓库代码风格

本项目 Java 以阿里巴巴《Java 开发手册》及官方 P3C 格式配置为依据。前端、Python、PowerShell 和 SQL 使用各自的格式工具，统一提交入口。本次配置服务于现有系统，业务依赖版本、HTTP 路径、返回字段、数据库结构和界面文案不因排版而改动。

## 第一次准备

环境要求：JDK 21、Maven 3.9、Node.js 24、Python 3.12，以及 PowerShell 7。Windows 可从已经配置好的项目开发终端进入仓库。工具依赖全部固定版本；不要用全局安装的其他版本代替。工具优先寻找 PowerShell 7；没有时尝试系统自带的 5.1，但其模块加载仍受本机执行策略约束。

在仓库根目录执行一次：

```powershell
npm ci
npm run style:setup
```

第二条命令将 Python 和 PowerShell 格式工具安装到本仓库的 `.style-tools`，不会升级业务项目依赖。该目录和 `node_modules` 都不提交到 Git。Java 工具首次运行时由 Maven 下载。网络失败应先解决连接问题，再重试同一条命令。

PowerShell 工具从官方 Gallery 下载固定版本包，校验固定 SHA-512 后安装到项目目录，不需要修改全局执行策略或用户模块目录。

## 每次修改后的两个命令

```powershell
npm run format
npm run format:check
```

- `format` 整理格式；Java 会先用语法树补全分支花括号，再排版，最后检查命名等规则。
- `format:check` 只检查、不改源文件。任何一项失败都会以非零退出码终止，GitHub 的代码风格工作流执行同一条命令。
- 完成后用 `git diff` 看实际改动，再运行所修改模块的测试。格式检查不能代替功能测试。

修改 Java 格式转换工具时还需执行 `npm run test:style`，验证嵌套分支、循环、注释和字符串等边界情况。GitHub 工作流也会执行这项测试。

只处理某一种语言时，可用：

```powershell
node tools/style/java-format.mjs --write
npm run format:web
python tools/style/scripts-format.py --write
```

把 `--write` 换成 `--check` 可仅检查；Web 的检查命令是 `npm run check:web`。格式范围为项目维护的源文件和配置，不扫描依赖、构建产物、运行数据、凭证和历史测试证据。

## 统一规则

| 范围 | 规则 | 执行方式 |
| --- | --- | --- |
| Java | 4 空格，120 列排版目标，运算符及逗号空格，展开方法体和多条语句，统一导入顺序，控制分支使用花括号 | P3C 派生 Eclipse 配置、Spotless、语法树工具 |
| Java 命名 | 类型用 UpperCamelCase，变量和方法用 lowerCamelCase，常量用 UPPER_SNAKE_CASE；统一修饰符顺序及数组类型写法 | Checkstyle；具体启用项见 `config/style/java-checkstyle.xml` |
| Vue、JS、TS | 2 空格、单引号、分号、120 列排版目标；Vue 中逻辑、模板和样式一起格式化 | Prettier |
| CSS、HTML | 2 空格，保持 CSS 规则顺序和 HTML 空白语义 | Prettier |
| JSON、YAML、XML | 2 空格、LF；XML 不重排属性；依赖锁文件交给包管理器维护 | Prettier |
| Python | 4 空格、双引号、120 列排版目标 | Ruff formatter |
| PowerShell | 4 空格、统一花括号和空格、UTF-8 BOM、CRLF，兼容 Windows PowerShell 5.1 读取中文 | PSScriptAnalyzer formatter |
| SQL | 2 空格、展开列与条件、保留语句顺序和字符串 | SQL Formatter，sqlparse 校验非空白 token |
| 通用 | UTF-8、结尾换行、清除无意义尾随空格 | `.editorconfig` 及各格式工具 |

这里的列宽是自动排版目标。不可安全拆分的长字符串、URL 和既有 SQL 文本不会为了凑列宽改变内容。新增代码应主动拆分过长的方法和表达式，避免继续积累这种情况。

Java 业务模块仍保留各自的 JDK 编译目标；用 JDK 21 运行格式工具不代表把独立服务的编译目标升级为 21。阿里手册没有 Vue 或 Python 格式标准，这两类配置是团队补充规范。

## 为什么保留历史迁移文件

`services/pricing` 和 `services/payment` 会对已执行的版本迁移计算内容校验值。修改空格也可能导致旧数据库启动失败，因此已有的 14 份 `V*.sql` 文件作为历史记录冻结，文件保留原字节，校验值保存在 `config/style/sql.json` 中。

格式命令会验证这些文件没有变化；不要通过更新清单来掩盖对历史迁移的修改。新增表或字段应新增迁移文件。新迁移在第一次发布前参与 SQL 格式检查，发布后按迁移管理流程固定内容。普通建表和初始化脚本仍参与本次格式化。

## 自动检查的边界

检查覆盖现有生产代码、测试、质量测试及实验代码，不通过整目录豁免消除 Java 违规。公共类名、序列化字段、JSON 键、数据库列名和已有接口契约应通过独立变更评审修改，不为统一命名批量重命名。

CMD、Dockerfile、properties、nginx、Alloy 和模板配置保留其原生排版，修改时人工检查，不属于上述自动格式工具的覆盖范围。Markdown 文档不进行批量重排。

在现有模块目录内新增源码会自动纳入检查，无需先暂存。新增 Java 模块时，需要同步 `tools/style/java/JavaStyle.java` 的 `SOURCE_ROOTS`、`java-style-pom.xml` 的 Checkstyle `sourceDirectories`，并确认 Spotless `includes` 覆盖该目录；`services` 的一级模块已被 Spotless 通配规则覆盖。模块的业务测试也要加入对应 CI。

阿里手册中的职责划分、异常语义、事务边界、并发设计、索引设计及安全要求仍需要人工评审。工具通过仅表示已启用的规则通过，不是全手册合规认证。尤其不要为满足规范生成无信息量的注释，或在样式 PR 中顺手改业务逻辑。

新增代码使用英文标识符和简洁英文注释；面向用户的中文文案按项目现有机制管理，遵守根目录 `AGENTS.md` 的分隔符规则。

## 编辑器

- VS Code：仓库提供扩展推荐和格式配置。安装所需扩展后，Java 使用相同的 Eclipse profile，Web 使用仓库 Prettier 配置。
- IntelliJ IDEA：启用 EditorConfig；Java 可通过 Eclipse Code Formatter 插件导入 `config/style/java-eclipse.xml`，选择 `Alibaba-Ride-Java21`。CLI 检查始终是最终依据。
- Python、PowerShell 和 SQL 在编辑器中不自动格式化，统一使用仓库命令，确保工具版本、脚本编码和迁移保护一致。

## 官方依据

- [Alibaba Java Coding Guidelines](https://alibaba.github.io/Alibaba-Java-Coding-Guidelines/)
- [Alibaba P3C 官方格式配置](https://github.com/alibaba/p3c/blob/master/p3c-formatter/eclipse-codestyle.xml)
- [Spotless Maven](https://github.com/diffplug/spotless/tree/main/plugin-maven)
- [Prettier 配置](https://prettier.io/docs/configuration)
- [Ruff formatter](https://docs.astral.sh/ruff/formatter/)
- [SQL Formatter](https://github.com/sql-formatter-org/sql-formatter)

首次统一的验证结果见 [代码风格验证记录](../testing/code-style-verification.md)。
