# A 订单基础联调

适用于统一单体后端和三端 Vue 页面。请在 `ride-hailing-system` 目录运行。只需一台机器启动后端，其他人的页面连接同一个后端才能共享订单。

## 启动

需要 JDK 21、Maven、Node.js 和 npm。本机已有打包结果时可以跳过第一行。后端使用 H2 文件库，管理员密码仅在首次创建账号时生效。下方命令只监听本机。

```powershell
mvn -f backend/pom.xml package
$env:RIDE_ADMIN_PASSWORD = Read-Host '设置初始管理员密码，至少 12 位' -MaskInput
$env:RH_DEMO_ENABLED = 'true'
.\start-local.ps1
```

前端首次运行执行 `npm --prefix frontend ci`。在另外三个终端分别运行下面三条命令。Vite 端口如被占用，以终端输出为准。

| 角色 | 命令 | 默认页面 |
| --- | --- | --- |
| 乘客 | `npm --prefix frontend run dev -w @rh/passenger-web -- --host 127.0.0.1` | http://127.0.0.1:5173 |
| 司机 | `npm --prefix frontend run dev -w @rh/driver-web -- --host 127.0.0.1` | http://127.0.0.1:5174 |
| 管理员 | `npm --prefix frontend run dev -w @rh/admin-web -- --host 127.0.0.1` | http://127.0.0.1:9528 |

跨设备时由组长运行这版后端。经组内确认后，可在受信任的 Tailscale 网络中使用已有的 `-Lan` 启动选项，限制 8080 只允许队友访问。前端各终端启动前设置 `$env:VITE_API_GATEWAY = 'http://组长的Tailscale地址:8080'`，把占位文字替换为当天确认的地址。先访问后端 `/api/health` 检查连通。不要把演示审核或开发服务器开放到公网。8080 根路径保留旧联调页，请用上表三端验收。

## 两单走查

1. 司机端用独立账号注册，选「运营城市」→ 西安 → 保存，返回工作台出车。演示模式可自动审核新司机。桌面没有定位时会模拟西安中心位置，首次等 15 秒让位置上报。真实定位模式要在上车点附近，派单半径默认 3 公里。
2. 乘客端注册另一账号，选择「西安演示路线」→「预估车费」→「确认叫车」。演示路线固定 1.5 公里、6 分钟，初始经济型报价 10 元。只有路线数据是示例，订单、报价、派单和账单都由后端生成。若无人在线，保留原单，司机上线后点「重新派单」。司机拒单或 30 秒内未响应时自动扩大搜索范围，默认依次为 3、5、8 公里，最多三轮。自动重派排除已拒单或超时的司机。
3. 司机收到推送后在 30 秒内接单，再依次点「出发接乘客」「到达上车点」「接到乘客」「到达目的地」。新订单要求到达时与目标相距不超过 500 米且定位在 5 分钟内。模拟移动约 80 秒到终点，过早点击会收到提示，稍等再试。
4. 到达终点时调用 D 结算并自动发起收款，司机恢复可接单。乘客可从「行程进度与车辆位置」查看司机位置，结束后可在历史详情回看已上报的轨迹。乘客页每 4 秒补查一次，可手动刷新。选择支付宝或微信模拟支付，进入「我的行程」核对支付完成、金额、凭证及事件时间线。余额支付需有余额。司机「行程」不展示乘客支付凭证。刷新工作台核对今日接单数和收入，接单后取消的订单单列取消数。
5. 再下一单。在上车前由乘客、已接单司机或管理员任选一方取消。管理员用 `admin` 和初始密码登录，在「订单管理」按订单号查询，进入详情选择「异常取消并记录原因」。检查两端显示已取消、未收费、司机能接下一单。司机在出发后和管理员取消时必须写原因。上车后禁止直接取消。已支付订单的退款沿用 D 接口，订单仍为 8，详情显示退款事实。

## 接口与验证

请求使用登录返回的 Bearer 令牌。统一订单接口要求有效会话。列表按登录身份限制范围，双端近 12 个月、每页最多 100 条。历史页和详情中的时间按本机中国时区展示。

| 接口 | 验证要点 |
| --- | --- |
| GET /api/order/demo-route | 演示模式专用。关闭 `RH_DEMO_ENABLED` 后隐藏并拒绝演示路线 |
| POST /api/order/quote | 传 routeId、cityCode、carType，使用 C 缓存的路线，调用 D 报价，返回 quoteId、amountFen、expiresAt |
| POST /api/order/add | 请求头 Idempotency-Key，正文含 quoteId、routeId、carType、originAddress、destAddress。重试复用同一键和内容。先提交订单再独立派单，响应包含 dispatchStatus |
| POST /api/order/{id}/dispatch | 无候选或自动重派结束后在原单重试。PUSHED 等待接单，REASSIGNING 等待自动重派，FAILED 可手动重试 |
| GET /api/order/current、/api/order/current-order-detail | 乘客恢复最新未结束订单，司机仅恢复占用运力的行程，空闲返回 null |
| GET /api/order/{id}、/api/order/{id}/detail、/api/order/{id}/actions | 依次返回摘要、带事件和费用的详情、可执行动作。仅有效受派司机能读取待接摘要 |
| PUT /api/order | 传 orderId、action、expectedVersion，确认受派司机、归属、顺序、位置和版本 |
| POST /api/order/{id}/cancel | 传 expectedVersion、reason。操作成功后关闭派单并记录操作者、原状态和原因 |
| GET /api/order/get-all-orders、/dev-api/order/list | 可传 page、size、statusGroup、orderNo、startDate、endDate。管理端另支持 passenger、driver 账号筛选 |
| GET /dev-api/order/detail、PUT /dev-api/order/status | 按 orderId 查询。异常处理只接受 targetStatus 为 9、有效 expectedVersion 及非空 reason |
| POST /api/point/upload、GET /api/point/track/{id} | 带订单号的定位只能写入司机本人当前行程。序号冲突时从 lastSeq + 1 补报。乘客仅能查看本人行程 |
| GET /api/bill/statistics | 司机工作台读取今日接单数、其中已取消数和收入（分） |
| POST /api/finance/orders/{id}/payments | 复用 D 模拟支付。只有 D 的成功事实触发订单支付完成，退款按退款编号去重 |

```powershell
mvn -f backend/pom.xml "-Dtest=BookingFlowTest" test
npm --prefix frontend run build
```

`BookingFlowTest` 用独立内存库覆盖原单重派、拒单换司机、跨标签页定位序号恢复、轨迹归属、司机收入与取消计数、并发建单、报价归属、越权与版本冲突、到达位置、释放运力、取消、支付、退款和分页权限。该测试不要求真实地图密钥。

## 本轮边界

- 基于当前账号表，管理端按账号查询，双端用编号标识对方。真实姓名、手机和车辆资料待 B 提供。
- 仅联调经济型。真实地点搜索和规划依赖高德服务端 `AMAP_WEB_KEY`，地图渲染另需前端密钥。没有密钥时请主动选演示路线。真实路线两端暂按已知城市中心 50 公里范围校验，可配置 `rh.order.city-radius-meters`，尚未接行政区边界。
- 按下单绑定路线的里程、时长及报价规则结算，未按实时轨迹计价。资金使用统一单体模拟渠道。独立资金服务、真实支付渠道、跨设备联调和生产部署不在这轮本地验收内。
- 乘客端以轮询补查状态，司机端接收 SSE。派单采用建单提交后单独调用 C 并由发件箱推送，拒单与超时由 C 自动重派。旧版无报价演示订单保留模拟付款入口，不写入钱包。当前原型只支持有规则的异常取消，禁止管理员强改成已支付。
