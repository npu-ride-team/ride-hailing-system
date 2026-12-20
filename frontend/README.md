# 行间前端

## 使用一体化页面

在仓库根目录运行 `.\start-unified.ps1`，通过 [统一入口](http://127.0.0.1:8083/) 登录。打开 [页面状态](http://127.0.0.1:8083/api/ui/manifest) 确认 `integrated` 为 `true`。同一标签页共用登录会话，按身份显示导航。

| 角色 | 页面和操作 |
| --- | --- |
| 乘客 | 地图叫车、我的订单、我的钱包、个人中心。高德路线规划成功后可报价和叫车，接单后可看司机上报的轨迹。 |
| 司机 | 司机工作台、行程记录、我的钱包、个人中心。使用设备定位接收附近派单，按实际位置推进接驾、行程和收款。 |
| 管理员 | 司机审核、派单监控、订单管理、城市计价、资金管理、个人中心。 |

前端高德底图需要 `VITE_AMAP_JS_KEY` 和 `VITE_AMAP_SECURITY_CODE`，后端地址搜索和驾车路线需要 `AMAP_WEB_KEY`。底图加载失败时仅根据选点、规划结果或司机上报记录绘制示意图。未取得有效路线时不可报价下单。设备定位使用 HTTPS 或 localhost，乘客也可以从搜索结果选择上车点。支付和提现采用教学渠道。

## 独立开发

在 `frontend` 执行 `npm ci`。开发代理默认指向本机 8080，可通过 `VITE_API_GATEWAY` 覆盖。各应用继续按业务分工共同维护。

| 应用 | 命令 |
| --- | --- |
| [乘客](./passenger/README.md) | `npm run dev:passenger` |
| [司机](./driver/README.md) | `npm run dev:driver` |
| [管理](./admin/README.md) | `npm run dev:admin` |
| [城市与资金](./d/README.md) | 在 `frontend/d` 独立安装依赖及构建 |

当 `integrated` 为 `false` 时，后端静态页面仅提供历史订单查询、钱包、个人资料、管理员审核和计价等功能。完整叫车与司机流程请使用一体化入口。

## 新页面沿用的样式

- 在 Vue 应用中复用 [theme.css](./d/src/brand/theme.css) 的颜色、数字字体和 `.xj-brand` 字标。朱砂红 `#C94C36` 用于主按钮和当前选项，暖白 `#F6F5F1` 用作背景，墨色 `#202B35` 用于正文。业务状态同时给出文字。
- 三端的尺寸和间距在 [tokens.css](./packages/tokens/src/tokens.css)。公共图标使用 [LineIcon.vue](./d/src/brand/LineIcon.vue)，移动组件包也导出 `RhIcon`。管理导航使用 [admin.css](./d/src/brand/admin.css)。
- 原型插画在 [brand](./d/src/brand)。8080 页面由 Spring Boot 单独打包，更新城市插画时也要同步 [static/xian.webp](../backend/src/main/resources/static/xian.webp)。插画用于品牌展示或地图不可用提示，实际路线取自地图接口。

## 构建与验证

在 `frontend` 执行 `npm run build` 构建三端。在 `frontend/d` 分别执行 `npm ci`、`npm test`、`npm run build` 检查资金模块。

从仓库根目录运行浏览器回归。脚本使用隔离的内存库，调用真实高德服务，消耗地图调用额度。只有隔离自动化测试可由测试程序控制浏览器定位。人工联调使用设备定位。

```powershell
.\start-unified.ps1 -BuildOnly
node.exe frontend/d/tests/browser-accounts.mjs backend/target/ride-combined-local.jar tmp/revision-screens --require-unified --amap
```

更多说明见[一体化联调指南](../docs/testing/一体化联调.md)。
