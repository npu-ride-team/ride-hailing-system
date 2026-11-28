# 网约车系统

西北工业大学《互联网系统综合项目实践》四人团队项目。

- 组织：<https://github.com/npu-ride-team>
- 仓库：<https://github.com/npu-ride-team/ride-hailing-system>
- 当前状态：已提供可本地运行的 Spring Boot 后端和三角色联调页面；尚未配置自动部署。
- 明早联调入口：[四人联调操作](docs/明早联调操作.md)
- 当前接口：[本地接口](docs/api/本地接口.md)
- 实现范围：[本地联调设计](docs/design/本地联调设计.md)
- 新成员入口：[成员协作手册](docs/成员协作手册.md)
- 可转发的 Word 版本：[成员协作手册.docx](docs/成员协作手册.docx)
- 任务分工：[团队任务](docs/团队任务.md)
- 云服务器入口：[华为云使用指南](deploy/README.md)
- 许可证：沿用远程仓库已有的 MIT LICENSE。引入第三方代码前需核对其许可。

## 项目目录

```text
frontend/passenger/   乘客端
frontend/driver/      司机端
frontend/admin/       管理端
backend/              后端项目与公共服务
database/             建表和版本化变更脚本
docs/requirements/    需求与订单流程
docs/design/          架构和数据库设计
docs/api/             接口约定
docs/verification/    联调和验收记录
deploy/               服务器环境和部署说明
.github/              Pull Request 模板
```

## 开始协作

已有当前工作目录的同学继续在该目录工作；其他成员克隆一次：

```powershell
git clone https://github.com/npu-ride-team/ride-hailing-system.git
cd ride-hailing-system
git switch -c feat/你的任务名
```

采用 `main + 短期功能分支 + Pull Request`。每个任务独立开分支，由另一位成员检查后合并，不增加长期 `develop` 分支。具体同步、提交、冲突处理和合并方法见成员协作手册。

## 第一阶段目标

先打通乘客下单、司机接单、开始行程、结束行程、模拟支付、管理端查看订单的流程。技术版本、真实成员姓名、接口和订单状态表由团队确认后更新文档。

## 本地启动

需要 Java 17 和 Maven 3.6.3+，首次构建需要网络。从仓库根目录执行：

```powershell
$env:RIDE_ADMIN_PASSWORD = Read-Host '设置初始管理员密码 至少12位'
.\start-local.ps1 -Build
```

打开 http://localhost:8080 。向可信局域网或Tailscale提供服务时使用 `.\start-local.ps1 -Lan`，再配置防火墙仅允许队友连接8080。默认H2文件数据库免安装MySQL，数据存于backend/data；这是第一阶段替代模式，尚未满足最终MySQL和微服务架构要求。

## 本地原始资料

教师课件、案例目录和压缩包位于本项目文件夹的上一层，保持原位，不属于项目仓库。团队需要共享时使用课程允许的渠道。
