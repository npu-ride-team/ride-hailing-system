# 行间前端

在 `frontend` 执行 `npm ci`，再按需启动下表中的应用。三端开发代理默认指向本机 8080，覆盖地址用 `VITE_API_GATEWAY`。各端继续按业务分工共同维护。

| 入口 | 命令或地址 | 已有页面 |
| --- | --- | --- |
| [乘客](./passenger/README.md) | `npm run dev:passenger` | 路线规划、地址搜索、选点 |
| [司机](./driver/README.md) | `npm run dev:driver` | 登录、出车、接单、行程、工作城市、实时链路 |
| [管理](./admin/README.md) | `npm run dev:admin` | 登录、派单监控 |
| [城市与资金](./d/README.md) | 在 `frontend/d` 独立安装依赖并启动 | 乘客试算、账单和支付设置，司机钱包，城市计价、资金审核及报表 |
| [后端联调页](../backend/src/main/resources/static) | `http://localhost:8080/`、`/pricing.html` 和 `/finance.html` | 注册登录、司机审核、订单、计价、模拟支付与钱包 |

## 新页面沿用的样式

- 在 Vue 应用中复用 [theme.css](./d/src/brand/theme.css) 的颜色、数字字体和 `.xj-brand` 字标。朱砂红 `#C94C36` 用于主按钮和当前选项，暖白 `#F6F5F1` 用作背景，墨色 `#202B35` 用于正文。业务状态同时给出文字。
- 三端的尺寸和间距在 [tokens.css](./packages/tokens/src/tokens.css)。公共图标使用 [LineIcon.vue](./d/src/brand/LineIcon.vue)，移动组件包也导出 `RhIcon`。管理导航使用 [admin.css](./d/src/brand/admin.css)。
- 原型插画在 [brand](./d/src/brand)。8080 页面由 Spring Boot 单独打包，更新城市插画时也要同步 [static/xian.webp](../backend/src/main/resources/static/xian.webp)。插画用于品牌展示或地图不可用提示，实际路线取自地图接口。

## 组合与验证

- A 的订单、B 的账号和资格、C 的地图与调度、D 的城市计价和资金沿用各自的后端接口。三端通过 `VITE_D_PORTAL=true` 和 `D_GATEWAY_URL` 启用可选资金入口。乘客可传递 `routeId`。共享登录默认关闭，详情见[身份和页面](./d/README.md#身份和页面)。
- 在 `frontend` 执行 `npm run build` 构建三端。在 `frontend/d` 分别执行 `npm ci`、`npm test`、`npm run build`，再按[浏览器验收](./d/README.md#浏览器验收)运行本地计价与支付流程。
- 本次本地验证使用独立 H2 数据库、模拟支付渠道以及路线与派单样例。检查桌面和窄屏下的菜单、金额、表单、报价过期与账户切换。正式地图密钥、共享身份和跨成员环境仍需联调。
