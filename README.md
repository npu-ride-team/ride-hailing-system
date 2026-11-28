# 网约车系统

西北工业大学《互联网系统综合项目实践》四人团队项目。

- 组织：<https://github.com/npu-ride-team>
- 仓库：<https://github.com/npu-ride-team/ride-hailing-system>
- 当前状态：目录与协作规范已初始化，尚未生成业务代码、可运行服务或自动部署。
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

## 本地原始资料

当前电脑上的教师课件、案例目录和压缩包保持原位，通过 `.gitignore` 排除，不在本次提交中公开。团队需要共享时使用课程允许的渠道。
