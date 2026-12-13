# D 端城市计价与资金工作台

在本目录执行 `npm ci`、`npm test`、`npm run build`，部署目录为 `dist/`。使用 Node 22.12+ 或 24。独立网关可在同源根目录提供页面，三端宿主使用同源 `/d-console/` 同一套静态文件。开发时 `D_GATEWAY_URL` 指向 D 的本地代理，再运行 `npm run dev`。

## 身份和页面

工作台用 Bearer 调用同源 `GET /api/session`，响应含 `id` 和 `role`，进入乘客、司机或管理员页面。已有网关令牌可在登录页输入。令牌只保存在当前标签页的 sessionStorage；退出会清除 D 登录态。三个宿主使用 Vite 启动时，在终端设置 `VITE_D_PORTAL=true` 和 `D_GATEWAY_URL`，即启用工作台入口和同源开发代理。默认由用户输入 D 演示令牌。只有在受信任的 D 网关已接入同一个 B 身份服务时，设置 `VITE_D_SHARE_LOGIN=true`，已登录的司机、管理员才会在同标签页向同源工作台传递令牌。乘客宿主目前没有登录令牌。生产网关须提供相同的同源路由。

页面从 `/pricing/api/pricing` 获取城市、规则、路线报价和实际账单，从 `/payment/api/finance` 读写资金数据。页面金额输入用元，传输用整数分。查询参数 `orderId` 可预填订单，`routeId` 可预填乘客路线；身份与资源访问始终由服务端决定。

## 订单页嵌入

A 的 Vue 订单页可导入 `src/components/PaymentPanel.vue` 或 `src/components/RefundPanel.vue`，传入 `order-id` 及 `client`。从 `src/api.js` 导出的 `createClient(token, role + ':' + userId)` 使用同源代理，并为同一业务操作保存请求键。监听 `submitted` 获取服务端业务对象，再刷新订单事实。用户看到的结果来自支付或退款状态。重复点击和同标签页刷新会继续使用同一业务请求键。开始另一笔操作会生成新键。

退款申请进入处理中，管理员核对后登记成功或失败。演示充值、绑定收款标识、提现、退款和财务审核使用当前环境的二次验证密码。演示环境使用模拟资金。

## 浏览器验收

先构建两个 Java 服务以及当前目录的 Vue 页面。在本目录单独运行以下命令，脚本会启动两个服务、独立的 H2 数据库、A/B/C 本地替身和新的无头浏览器，并在结束时关闭它们。

```sh
python tests/browser_lab.py ../../tmp/d-ui-captures
```

默认使用已安装的 Microsoft Edge，也可设置 `D_BROWSER_EXE` 指向本机 Chromium 可执行文件。`--pricing-jar` 和 `--payment-jar` 可分别指定已构建的测试制品。浏览器脚本和 `npm test` 的组件及请求测试分别运行。

验收脚本在「车费试算」获取 15 元报价，验证待支付订单阻止停城，再按实际行程结算 20 元。在「行程账单」付款后，脚本中断响应，检查页面能否自动补查并且只发出一次支付请求。随后确认 3 元退款，检查司机净收入、余额、提现进度和对账结果。脚本同时检查桌面和窄屏显示，并在截图中遮盖密码。

下方动图保留早期版本的测试记录。当前界面请以浏览器脚本生成的截图为准。

![模拟支付响应丢失、重试与退款的浏览器验收](./evidence/payment-recovery.webp)
