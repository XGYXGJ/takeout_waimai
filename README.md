<div align="center">

<img src="waimai-web/apps/user-h5/public/favicon.svg" alt="小饿外卖 Logo" width="88" height="88" />

# 小饿外卖 · XiaoE Delivery

**全链路四端协同 · 多路召回推荐 · AI Function Calling 智能外卖点餐平台**

<p>
  <a href="https://github.com/XGYXGJ/takeout_waimai/stargazers"><img src="https://img.shields.io/github/stars/XGYXGJ/takeout_waimai?style=flat-square&logo=github&color=ff5722" alt="GitHub Stars" /></a>
  <a href="https://github.com/XGYXGJ/takeout_waimai/network/members"><img src="https://img.shields.io/github/forks/XGYXGJ/takeout_waimai?style=flat-square&logo=github&color=2563eb" alt="GitHub Forks" /></a>
  <a href="https://github.com/XGYXGJ/takeout_waimai/commits/master"><img src="https://img.shields.io/github/last-commit/XGYXGJ/takeout_waimai?style=flat-square&logo=git&color=16a34a" alt="Last Commit" /></a>
  <a href="https://github.com/XGYXGJ/takeout_waimai/releases/latest"><img src="https://img.shields.io/github/v/release/XGYXGJ/takeout_waimai?style=flat-square&logo=android&label=Android%20APK&color=34c759" alt="Android APK Release" /></a>
  <img src="https://img.shields.io/badge/Java-17%2F21-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 17/21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-3.2.5-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.2.5" />
  <img src="https://img.shields.io/badge/Vue-3.4-4FC08D?style=flat-square&logo=vuedotjs&logoColor=white" alt="Vue 3.4" />
  <img src="https://img.shields.io/badge/TypeScript-5.x-3178C6?style=flat-square&logo=typescript&logoColor=white" alt="TypeScript" />
</p>

<p>
  <img src="https://img.shields.io/badge/MySQL-8.0-4479A1?style=flat-square&logo=mysql&logoColor=white" alt="MySQL 8.0" />
  <img src="https://img.shields.io/badge/Redis-7-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis 7" />
  <img src="https://img.shields.io/badge/RabbitMQ-3.12-FF6600?style=flat-square&logo=rabbitmq&logoColor=white" alt="RabbitMQ 3.12" />
  <img src="https://img.shields.io/badge/AMap-JS%20API%202.0-0091FF?style=flat-square&logo=googlemaps&logoColor=white" alt="AMap 2.0" />
  <img src="https://img.shields.io/badge/Storage-Aliyun%20OSS%20%2B%20Local-FF6A00?style=flat-square&logo=alibabacloud&logoColor=white" alt="OSS Hybrid Storage" />
</p>

<p>
  <a href="#-四端应用全景">四端全景</a> ·
  <a href="#-核心亮点">核心亮点</a> ·
  <a href="#-系统架构与状态机">系统架构</a> ·
  <a href="#-实测性能与实验数据">实测数据</a> ·
  <a href="#-快速开始">快速开始 & APK</a> ·
  <a href="#-文档导航">文档中心</a>
</p>

</div>

---

> **小饿外卖** 是一套基于 **Spring Boot 3 + Vue 3 Monorepo** 构建的全栈即时配送外卖平台。项目打通了 **用户端 H5、骑手端 H5、商户端 Web、管理端 Web** 四端实时协同，并深度整合 **高并发库存防超卖、多路召回个性化推荐、CPC 竞价与全链路流量归因、高德分段骑行路径规划、三方实时 IM、可插拔 OSS 混合存储** 以及 **纯 Java 原生多模型 AI 引擎（12 个 Function Calling 业务工具 + 三级降级熔断）**。

---

## 📱 四端应用全景

四端统一升级为 **Apple Liquid Glass（晴空晶透 · 浅/暗双模体系）** 设计语言，支持按钮水波扩散换肤、水滴流态导航与宽屏自动转左侧玻璃侧栏；共享 `@waimai/shared` 请求封装、JWT 双令牌静默续期与 WebSocket 实时通道，其中 **用户端与骑手端同步提供零侵入 Android APK 壳子**（[前往 Releases 下载](https://github.com/XGYXGJ/takeout_waimai/releases/latest)）：

| <img src="waimai-web/apps/user-h5/public/favicon.svg" width="36" /><br/>用户端 H5 | <img src="waimai-web/apps/rider-h5/public/favicon.svg" width="36" /><br/>骑手端 H5 | <img src="waimai-web/apps/merchant-web/public/favicon.svg" width="36" /><br/>商户端 Web | <img src="waimai-web/apps/admin-web/public/favicon.svg" width="36" /><br/>管理端 Web |
| :---: | :---: | :---: | :---: |
| **小饿外卖** (`:5173`) | **小饿骑手** (`:5174`) | **小饿商户** (`:5175`) | **小饿智控** (`:5176`) |
| Vant 4 · 暖橙主题 | Vant 4 · 极速绿/蓝主题 | Element Plus · macOS 风格 | Element Plus · 系统蓝控制台 |
| 定位选址 · 附近筛选 · 商品富详情<br/>多规格选配 · 店铺满减 · 领券大厅<br/>多店独立购物车 · 扫码收银台<br/>骑手实时追踪 · **AI 流式客服** · 公告箱 | 首页定位确认与地图选点<br/>隐私脱敏抢单大厅 & 可展开备注<br/>**骑手钱包（扫码提现/充值/账单）**<br/>高德分段骑行路线 · **必读公告弹窗** | 实时来单语音/弹窗与接单出餐<br/>**统一经营钱包（扫码充提/售后补差）**<br/>店铺满减 · 平台统一定价 CPC 竞价<br/>流量归因 · 销量预测 · **必读公告弹窗** | 经营看板 & 暗色全屏指挥大屏<br/>商家/骑手详情审核 · **公告管理** · 审计日志<br/>AI 模型池拖拽排序 & 探活熔断<br/>**系统参数搜索筛选** · 分账结算 & OSS 管理 |
| 演示号 `13800000001` / `123456` | 演示号 `13800000003` / `123456` | 演示号 `13800000002` / `123456` | 演示号 `admin` / `admin123` |

### 🖼️ 四端界面实景（Apple Music 风格液态玻璃 · 浅/暗双模）

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/user-h5-light.png" alt="用户端 H5 浅色模式" width="240" /><br/>
      <sub><b>用户端 H5 · 浅色模式</b>（顶/底液态玻璃胶囊 & 本周星选）</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/user-h5-dark.png" alt="用户端 H5 暗色模式" width="240" /><br/>
      <sub><b>用户端 H5 · 暗色模式</b>（曜石通透玻璃 & 水波换肤）</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/rider-h5-light.png" alt="骑手端 H5 抢单大厅" width="240" /><br/>
      <sub><b>骑手端 H5 · 脱敏抢单大厅</b>（15km 同城过滤 & 全程里程）</sub>
    </td>
  </tr>
</table>

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/screenshots/merchant-web-light.png" alt="商户端 Web 订单中心" /><br/>
      <sub><b>商户端 Web · 订单中心</b>（macOS 悬浮液态玻璃侧栏 & 公告箱）</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/screenshots/admin-web-light.png" alt="管理端 Web 数据看板" /><br/>
      <sub><b>管理端 Web · 数据概览</b>（经营趋势 & 平台/商家/骑手三方收益）</sub>
    </td>
  </tr>
  <tr>
    <td align="center" colspan="2">
      <img src="docs/screenshots/admin-bigscreen.png" alt="管理端实时运营指挥大屏" /><br/>
      <sub><b>管理端 Web · 实时运营指挥大屏</b>（全屏暗色监控 · 多路推荐召回占比 & 转化漏斗）</sub>
    </td>
  </tr>
</table>

---

## ✨ 核心亮点

### 🛒 1. 高可靠交易与多店独立购物车
- **多店独立购物车与多规格 SKU**：基于 Redis Hash 按 `merchantId` 隔离存储与分组，支持跨店自由加购、按店分组结算与单店清空；支持菜品可选多规格组（份量 / 辣度 / 加料）按规格独立成行并由服务端防篡改核算加价。
- **动态计价、店铺满减与超距拦截**：按「商家 → 收货地址」真实距离计算配送费（起步费 + 超距计价 + 15 元默认封顶），支持店铺多档满减自动匹配最高档并与优惠券协同抵扣，超配送范围地址自动禁选并引导切换最近可用地址。
- **高并发防超卖、事务同步边界与三层幂等**：下单通过 **Redis + Lua** 原子扣库存；基于 Spring `TransactionSynchronizationManager` 将「发 RabbitMQ 延迟消息 + 清购物车」严格收口到 `afterCommit`，并将「仅回补 Redis 缓存库存 + 释放幂等锁」收口到 `afterCompletion(status != STATUS_COMMITTED)`，杜绝事务回滚发出脏消息或重复回补库存；`client_token` 结合 Redis 占位锁 + 前置反查 + MySQL 唯一索引杜绝重复下单。
- **商家与骑手统一钱包闭环**：单钱包合一承载订单送达自动结算入账、搜索推广点击扣费与售后退款扣款，全面复用用户端扫码收银台（`/pay/cashier/{tradeNo}`）实现扫码充值、扫码提现（`balance → frozen_balance` 原子冻结防双花，取消/超时自动解冻）、售后余额不足扫码补差额自动完成退款及欠款扫码还款。
- **双超时自动闭环**：
  - **15 分钟未支付自动取消**：RabbitMQ 延迟死信队列 + 每分钟定时扫描双保险；
  - **30 分钟待接单自动取消退款**：每分钟定时扫描 `PAID` 超时订单，原子流转至 `REFUNDED` 原路全额退款、回补库存与优惠券，并同步在 **AI 客服 + IM 消息中心** 发送提醒点亮红点。

### 🛵 2. 骑手端全流程履约与高德分段路径规划
- **首页定位确认**：骑手端首页内置类似用户端的定位胶囊与独立 `/location` 选点页，一键刷新 GPS / 逆地理编码并同步服务端按距离推荐附近商家。
- **抢单隐私保护、15 km 同城过滤与全程里程**：抢单大厅接口层脱敏隐藏客户姓名、手机号与具体地址，仅展示取餐商家地址、里程与可点击展开的美观备注条；骑手已定位时自动按 **15 km 接单半径** 过滤跨城/超距单，并在大厅、进行中与历史订单统一展示 **全程配送里程（骑手→商家 + 商家→顾客）**；接单后解锁三方完整信息与一键拨号。
- **高德分段骑行路线**：配送地图同屏标注 **骑手本人（蓝）/ 取餐商家（橙）/ 收餐顾客（绿）** 三方气泡，自动调用高德 v4 骑行接口绘制 `AMap.Polyline` 分段路线（待取餐画「骑手→商家」实线 +「商家→顾客」虚线；取餐后切换「骑手→顾客」主路线），实时显示里程与预计骑行分钟数（无 Key 自动降级直线预估）。
- **低延迟 WebSocket 推送**：骑手位置上报到用户端 WebSocket 推送平均延迟 **57.8 ms**，轨迹冷热分层（Redis ZSet 实时缓存 + MySQL 归档）。

### 🎯 3. 四路召回推荐、同城星选竞价与流量归因
- **多路召回 + 融合精排**：并行融合 `HOT`、`RECENT`（7 天最近常点）、`UserCF`、`Tag + Geo` 四路召回，结合质量分、实时 CTR 与竞价权重精排，单店限流防刷屏；新用户通过口味问卷冷启动将标签命中率由 25% 提升至 **100%**。
- **双模式竞价与同城「本周星选」**：支持搜索关键词 CPC 竞价（`eCPM = 出价 × 质量分`）与按城市维度的「本周星选」周榜大厅（本周 Top3 展示 3 道商户自选招牌菜、下周盲拍仅见排名、独立炫酷星选页 `/star-hall` 与每周首次进入公告弹窗）。
- **全链路店铺流量归因**：`shop_traffic_event` 追踪店外曝光 → 进店渠道（首页/星选 `STAR_HALL`/搜索/广告/推荐/AI）→ 加购 → 下单转化，商户端与管理端直观查看进店购买率、星选渠道转化漏斗与竞价 ROI。

### 🤖 4. 纯 Java 原生 AI 引擎、混合 SSE 流式与 12 个业务工具
- **混合 SSE 流式打字机 + Function Calling 闭环**：独立模块 `waimai-ai-tool` 内置 12 个业务工具（查单、列表、取消、申请退款、催单、追骑手、查支付/重试支付、搜商家、查菜单、查改地址）；新增 `POST /api/ai/chat/stream`（独立 `aiStreamExecutor` 异步线程池 + `SseEmitter`，前端 `fetch + ReadableStream` 携带 Bearer Token 并支持 401 自动续期，Nginx & Vite 显式关闭代理缓冲），实时推送阶段状态与动态交互卡片、逐 token 打字机渲染，并严格保证「首 token 前故障切备用模型、首 token 后断流不写脏库、实时所见与刷新后历史记录 100% 一致」。
- **模型池动态治理与三级降级**：支持在管理端动态配置 DeepSeek / OpenAI 兼容端点 / 本地 Ollama、拖拽调整优先级与一键探活；单节点故障自动触发 **60s 冷却熔断** 无缝切备用模型，全池不可用时毫秒级回退兜底话术，保证点餐主链路零阻塞。
- **智能经营辅助**：集成 **Holt 阻尼双指数平滑** 销量预测（ECharts 可视化，MAE 较旧基线降低 **68.1%**）与评价异步情感分析。

### 💬 5. 三方实时 IM、安全闭环、可插拔存储与极速演示体验
- **用户-商家-骑手三方频道**：支持文本、图片、订单卡片与售后工单流转，支付后至送达后 15 天内可随时沟通，历史记录永久保存。
- **账号安全闭环 & 原子限流**：内置若依风格图形验证码（管理端实时开关 + `math`/`char` 双模式）、**`RateLimitUtil` 单条原子 Lua 脚本限流**（含 `TTL == -1` 自动自愈，杜绝无过期封禁）、连续 5 次密码错误锁定 10 分钟、主动登出 Token 黑名单、修改密码全端历史凭证吊销；集成 **Swagger / OpenAPI 3**（`/swagger-ui.html`）与 GitHub Actions 自动化 CI。
- **四端平台公告系统**：管理端按角色定向发布/置顶/下线公告并统计已读与不再显示人数；商家端与骑手端登录自动弹出必读公告（长文需下滑读完、短文需读满倒计时后才解锁「不再显示」），三端均配「公告箱」（用户端位于消息中心与 AI 客服页右上角）。
- **可插拔对象存储**：通过 `ObjectStorageProvider` 抽象默认支持阿里云 OSS 优先 + 本地 `uploads/` 双写兜底，配套前端全局图片裂图兜底与管理端一键同步。
- **Apple Liquid Glass 物理光学折射引擎与双端零侵入 Android APK**：四端统一接入自研 Snell 光学折射引擎（`liquidGlass.ts`，Canvas 动态生成凸面斜角法线位移图与 45° 菲涅尔镜面高光边 + SVG `<feDisplacementMap>` 硬件加速边缘折射与微量 RGB 色散，非 Chromium 自动无损降级），配合浅/暗双模水波扩散换肤、水滴流态导航与宽屏自适应；独立 `android-shell/` 工程通过 Gradle 双 Flavor 一键打包 **小饿外卖（用户端）** 与 **小饿骑手（骑手端）** 两个 ~38 KB 极轻 APK，完整保留 H5 属性（免重打切换服务器地址、自动同步状态栏深浅主题、支持 GPS 定位与文件上传），配套 `start-mumu-demo.bat` 实现 **两台 MuMu 竖屏模拟器 + 电脑网页版四端同屏演示**。
- **一键式开发与零成本公网 HTTPS 演示**：启动 `WaimaiApplication` 自动前置拉起 Docker `redis` / `rabbitmq`、校验增量表结构并启动四端 Vite Dev Server；配套 `start-demo-tunnel.ps1` 一键聚合四端并签发免费公网 HTTPS 演示地址（支持手机扫码支付与真实 GPS 定位）。

---

## 📐 系统架构与状态机

### 系统分层架构

```mermaid
flowchart TB
    subgraph Clients["前端展示层 · Vue 3 + TypeScript Monorepo (npm workspaces)"]
        direction LR
        U["用户端 H5 :5173<br/>Vant 4 · 点餐/多店购物车/AI客服/追踪"]
        R["骑手端 H5 :5174<br/>Vant 4 · 定位/脱敏抢单/分段路径/三方IM"]
        M["商户端 Web :5175<br/>Element Plus · 接单/商品富详情/竞价/流量"]
        A["管理端 Web :5176<br/>Element Plus · 大屏/审核/结算/AI模型池/OSS"]
    end

    subgraph Server["后端服务层 · Spring Boot 3.2.5 (Java 17/21)"]
        direction TB
        GW["接入与实时通信层<br/>REST API · WebSocket 推送 · JWT 双令牌 · @RequireRole · IP 限流"]
        subgraph Domain["核心领域模块"]
            direction LR
            BIZ["交易与履约域<br/>多店购物车 · 订单状态机<br/>模拟支付 · 计价分账 · 三方IM"]
            REC["推荐与营销域<br/>四路召回 · 融合精排<br/>CPC 竞价 · 星选大厅 · 流量归因"]
            AI["原生 Java AI 引擎<br/>waimai-ai-tool (12 工具)<br/>模型池三级降级 · 情感分析 · Holt 预测"]
        end
        GW --> BIZ & REC & AI
    end

    subgraph Infra["数据与外部服务层"]
        direction LR
        MYSQL[("MySQL 8.0<br/>业务数据 & 分账快照")]
        REDIS[("Redis 7<br/>Lua库存 · 购物车 · CF/画像 · 轨迹")]
        MQ[("RabbitMQ 3.12<br/>15min 未支付死信队列")]
        EXT["外部开放能力<br/>高德地图 2.0 · 阿里云 OSS · LLM API / Ollama"]
    end

    Clients -->|HTTP / WebSocket| GW
    BIZ --> MYSQL & REDIS & MQ
    REC --> MYSQL & REDIS
    AI --> MYSQL & REDIS
    BIZ & AI -.-> EXT
```

### 订单全生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT: 幂等下单 (Lua扣库存)
    PENDING_PAYMENT --> PAID: 支付网关回调成功
    PENDING_PAYMENT --> CANCELLED: 用户取消 / 超时自动取消(动态配置)
    PAID --> ACCEPTED: 商家接单 (可同步被骑手抢单绑定)
    PAID --> REFUNDED: 用户取消 / 商家拒单 / 超时未接单自动退款+客服提醒
    ACCEPTED --> WAITING_PICKUP: 商家点击备餐完成(通知已抢单骑手)
    ACCEPTED --> DELIVERING: 骑手到店取餐(商家忘点出餐时自动兜底)
    WAITING_PICKUP --> DELIVERING: 骑手确认取餐
    DELIVERING --> DELIVERED: 骑手确认送达(同步结算商家/骑手钱包)
    DELIVERED --> [*]: 评价 & 15天售后沟通窗口
    CANCELLED --> [*]
    REFUNDED --> [*]
```

---

## 📊 实测性能与实验数据

完整测试环境、压测脚本与故障注入快照见 [系统测试与推荐对比实验报告](docs/11-系统测试与推荐对比实验报告.md)：

| 测试维度 | 预期目标 | 实测结果 | 结论 |
| :--- | :--- | :--- | :---: |
| **首页 / 商家列表查询** | ≤ 300 ms | 首页平均 **196.07 ms**（P50 131.85 ms）；列表平均 **175.09 ms** | ✅ 达标 |
| **个性化推荐（缓存命中）** | ≤ 300 ms | 平均 **89.84 ms**（P50 77.58 ms，P99 257.68 ms） | ✅ 达标 |
| **完整下单链路（Lua+落库+MQ）** | ≤ 500 ms | 平均 **326.98 ms**（P50 242.32 ms） | ✅ 达标 |
| **骑手定位 → 用户端 WS 延迟** | ≤ 2000 ms | 平均 **57.82 ms**（P50 54.14 ms，最大 127.88 ms） | ✅ 远超目标 |
| **并发抢购防超卖 & 幂等防重** | 0 超卖 / 0 重单 | 7 账号并发抢 3 份库存严格成交 3 单、余量 0；10 线程同 `clientToken` 严格落 1 单 | ✅ 达标 |
| **多路召回 vs HOT 基线（Top-10）** | 优于单一基线 | Recall@10 **51.62%**（↑16.2pp）、HitRate@10 **100%**、新用户冷启动命中率 **100%** | ✅ 显著领先 |
| **Holt 阻尼双指数销量预测** | 误差可控 | 168 样本滚动回测 MAE 由 **8.40 → 2.68**（↓68.1%），MAPE **13.98%** | ✅ 显著优化 |
| **AI 三级降级与混合 SSE 流式** | 核心业务 0 阻塞 / 流式一致 | 主模型 401 秒切备用（60s 冷却降耗 206 ms）；全池故障 301 ms 内走降级打字机兜底；断流 0 脏落库 | ✅ 达标 |
| **全量自动化单元测试** | 核心链路 100% 回归 | `waimai-ai-tool` **28 项** + `waimai-server` **139 项** = **167 项全绿**（含 SSE 异步线程身份清理、补差回调二次当前读防双扣、钱包锁序统一、星选当周结算、事务提交后推 WS、跨自然日自动补清零与并发安全） | ✅ 达标 |

---

## ⚡ 快速开始

### 环境要求

- **JDK 17+**（推荐 JDK 17 / 21）与 **Maven 3.9+**
- **Node.js 18+**（支持 npm workspaces）
- **MySQL 8.0**（本地默认连接 `localhost:3306/waimai`）
- **Docker Desktop**（用于运行 Redis 7 与 RabbitMQ 3.12）

### 1. 克隆项目与准备配置

```bash
git clone https://github.com/XGYXGJ/takeout_waimai.git
cd takeout_waimai
cp .env.example .env
```

编辑 `.env` 填入本机 MySQL 密码及可选的高德地图 / 大模型 / 阿里云 OSS 密钥（`.env` 已被 `.gitignore` 忽略，后端启动时自动加载）。

<details>
<summary>📋 点击查看完整 <code>.env</code> 环境变量说明</summary>

```dotenv
# 数据库（本地开发 MySQL / docker-compose 必填）
MYSQL_USERNAME=root
MYSQL_PASSWORD=your_mysql_password

# 中间件鉴权（docker-compose 强制必填，请替换为强随机密码）
REDIS_PASSWORD=your_redis_strong_password
RABBITMQ_USERNAME=waimai_mq
RABBITMQ_PASSWORD=your_rabbitmq_strong_password

# 高德地图开放平台（https://open.amap.com 个人开发者免费额度即可）
AMAP_JS_KEY=your_amap_js_key
AMAP_SECURITY_CODE=your_amap_security_code
AMAP_WEB_KEY=your_amap_web_service_key

# 大模型 API（可选：也可在管理端「AI 模型」页面动态配置与拖拽排序）
DEEPSEEK_API_KEY=
DEEPSEEK_BASE_URL=https://api.deepseek.com

# 平台鉴权与 AI 工具内部调用密钥（生产环境请务必替换为随机强密钥）
WAIMAI_JWT_SECRET=please-change-this-to-a-long-random-secret-key-32-chars-min
AI_TOOL_INTERNAL_KEY=please-change-this-internal-key
# WebSocket / REST 允许的跨域 Origin 列表（逗号分隔；生产经 Nginx 同源代理可留空，不回退为 *）
WAIMAI_WS_ALLOWED_ORIGINS=
WAIMAI_CORS_ALLOWED_ORIGINS=

# 对象存储（默认阿里云 OSS 优先 + 本地 uploads 双写兜底）
STORAGE_PROVIDER=aliyun-oss
STORAGE_PREFER_ONLINE=true
OSS_ENABLED=true
OSS_ENDPOINT=oss-cn-beijing.aliyuncs.com
OSS_BUCKET=your_bucket_name
OSS_DOMAIN=https://your_bucket_name.oss-cn-beijing.aliyuncs.com
OSS_PREFIX=waimai/
OSS_ACCESS_KEY_ID=your_oss_access_key_id
OSS_ACCESS_KEY_SECRET=your_oss_access_key_secret
```

</details>

### 2. 初始化数据库

项目已整合全量幂等建表脚本 `sql/init_full.sql`（包含全部 44 张最新表结构与索引，且已挂载进 `docker-compose.yml`）：

```bash
mysql -u root -p < sql/init_full.sql
```

后端启动时 `SchemaInitializer` 仍会自动做增量表/列校验，`DataInitializer` 会在空库首次启动时自动生成演示账号与默认参数。

### 3. 一键启动开发环境（推荐）

```bash
# 1. 安装前端 Monorepo 依赖（首次运行）
cd waimai-web && npm install && cd ..

# 2. 启动 Spring Boot 后端（或在 IDE 直接运行 WaimaiApplication）
mvn -pl waimai-server spring-boot:run
```

> [!TIP]
> **开箱即用的自动化生命周期**：运行 `WaimaiApplication` 后，后端会自动前置拉起 Docker 中的 `redis` 与 `rabbitmq`、校验增量表结构并自动启动四端 Vite Dev Server（`5173 ~ 5176`），关闭后端时同步回收容器与前端进程。可通过 `application.yml` 中的 `waimai.deps.auto-start` 与 `waimai.frontend.auto-start` 按需关闭。

<details>
<summary>🌐 零成本一键公网 HTTPS 演示隧道（免服务器 / 手机扫码 & GPS 定位）</summary>

只需本机启动后端 `WaimaiApplication`（监听 `8081`），在仓库根目录运行一条 PowerShell 命令即可把四端与 Swagger 聚合为一个**免费公网 HTTPS 网址**（手机可直接打开体验真实高德 GPS 定位、WebSocket 推送与扫码支付）：

```powershell
# 默认自动模式：优先 Cloudflare Tunnel，若共享代理出口遇 429 自动秒切 localhost.run SSH HTTPS 隧道
.\start-demo-tunnel.ps1

# 直接走内置 OpenSSH 通道（2 秒出链接，免装额外客户端）
.\start-demo-tunnel.ps1 -Provider ssh

# 修改过前端代码时顺带重新按子路径打包
.\start-demo-tunnel.ps1 -Rebuild
```

启动后终端会打印同一个公网 HTTPS 域名下的全部 5 个入口（`/`、`/rider/`、`/merchant/`、`/admin/`、`/swagger-ui/index.html`），按 `Ctrl+C` 结束演示并自动释放本地聚合网关端口。

</details>

<details>
<summary>📱 Android 双端 APK 安装包与 MuMu 双模拟器四端演示（零侵入 H5）</summary>

用户端与骑手端提供零侵入原生 Android WebView 壳子（位于 `android-shell/`，不改动 `waimai-web` 任何 H5 代码，改完前端页面无需重打 APK）：

- **直接下载安装包**：前往 [GitHub Releases](https://github.com/XGYXGJ/takeout_waimai/releases/latest) 下载 `waimai-user.apk`（**小饿外卖**）与 `waimai-rider.apk`（**小饿骑手**），要求 Android 8.0+。
- **两台专用 MuMu 模拟器 + 电脑网页版一键联动**（按名称严格绑定 `小饿外卖-用户端` / `小饿骑手-骑手端` 两台专用竖屏机，绝不占用或干扰 0 号个人模拟器）：
  ```powershell
  # 方式 1：直接双击项目根目录的 start-mumu-demo.bat（或在 OpenIDEA 顶部运行下拉选择「启动 MuMu 四端演示」）
  # 方式 2：命令行一键拉起后端、四端前端、双 MuMu 专用竖屏机、模拟 GPS、adb reverse 端口转发及商家/管理网页版
  .\start-mumu-demo.ps1 -Install -OpenWeb
  ```
- **免重打切换服务器地址**：在安卓桌面 **长按 App 图标 → 配置服务器地址**（或在断连引导页点击切换），可随时在 `localhost`（`adb reverse`）、局域网 IP 或 Cloudflare 公网 HTTPS 地址间切换；搭配公网 HTTPS 域名时，真机 4G/5G 任意网络均可直接体验完整 GPS 定位与推送。
- **本地重编 APK 与生成周边演示数据**：
  ```powershell
  .\android-shell\build-apk.ps1       # 重新编译双 Flavor APK 输出至 android-shell/dist-apk/
  python tools/seed_local_demo.py     # 幂等生成周边 18 家商户、108 道菜品、120 笔全状态订单及星选数据
  ```

</details>

<details>
<summary>🐳 单独调试某一端 / 生产模式 Docker Compose 一键部署</summary>

**单独启动前端某一端：**

```bash
cd waimai-web
npm run dev:user      # 用户端 H5     http://localhost:5173
npm run dev:rider     # 骑手端 H5     http://localhost:5174
npm run dev:merchant  # 商户端 Web    http://localhost:5175
npm run dev:admin     # 管理端 Web    http://localhost:5176
```

**生产模式 Docker 一键部署：**

```bash
# 1. 按 Nginx 子路径（/、/rider/、/merchant/、/admin/）一键构建四端前端静态资源
cd waimai-web && npm install && npm run build:nginx && cd ..

# 2. 启动全套容器（生产配置自动监听 8080 并关闭本地 dev 自动拉起钩子）
docker compose up -d --build
# 访问入口：http://localhost (用户端) | /rider/ | /merchant/ | /admin/ | /swagger-ui/index.html
```

</details>

---

## 📂 目录结构与技术栈

<details>
<summary>🌳 点击展开完整项目目录树</summary>

```text
waimai/
├─ .github/workflows/ci.yml          # GitHub Actions CI（后端单测 + 前端模板校验 + 四端双模式构建）
├─ pom.xml                           # Maven 多模块父工程（waimai-ai-tool + waimai-server）
├─ waimai-ai-tool/                   # AI 业务工具框架（12 工具 + 动态卡片 DTO + 权限与审计）
├─ waimai-server/                    # Spring Boot 3 后端（业务域 / 推荐营销 / 原生 Java AI 引擎 / WS）
│  └─ src/main/java/com/waimai/
│     ├─ ai/                         # 原生 Java AI 引擎、模型池熔断、Prompt、UserCF/ItemCF 批处理
│     ├─ client/                     # 高德地图 Web 客户端（地理编码/骑行规划）、模拟支付客户端
│     ├─ config/                     # 启动前置依赖/前端生命周期管理、OpenApiConfig、SchemaInitializer
│     ├─ controller/ & service/      # 订单、多店多规格购物车、满减、骑手、商户、竞价、流量、IM、安全鉴权
│     ├─ job/                        # 定时任务（15min 未支付取消、30min 未接单退款、库存对账、骑手广播）
│     └─ storage/                    # 可插拔对象存储（ObjectStorageProvider / AliyunOss / HybridStorage）
├─ waimai-web/                       # Vue 3 + TypeScript 前端 Monorepo (npm workspaces)
│  ├─ packages/shared/               # 四端共享：Axios 拦截、JWT 续期/注销、CSV 导出、WS、高德与品牌 SVG
│  └─ apps/
│     ├─ user-h5/                    # 用户端 H5 (:5173)
│     ├─ rider-h5/                   # 骑手端 H5 (:5174)
│     ├─ merchant-web/               # 商户端 Web (:5175)
│     └─ admin-web/                  # 管理端 Web (:5176，含全屏指挥大屏与审计日志)
├─ android-shell/                    # 零侵入原生 Android WebView 双 Flavor 壳子（小饿外卖 + 小饿骑手 APK）
│  ├─ app/                           # MainActivity（状态栏主题联动/GPS/文件上传/快捷配置地址）与双端矢量图标
│  ├─ build-apk.ps1                  # 一键编译双端 APK 输出至 dist-apk/
│  └─ connect-mumu.ps1               # 自动识别多开 MuMu、adb reverse 转发、预授定位权限与装包拉起
├─ sql/                              # 全量一键建表 init_full.sql、历史增量脚本与演示数据
├─ tools/                            # 四端聚合网关、压测/回测脚本、OSS 同步与周边全景模拟数据 seed_local_demo.py
├─ docs/                             # 完整设计文档、用例清单、AI 工具手册与性能实测报告
├─ start-backend.ps1                 # Windows 自动识别 JDK/Maven 一键启动后端
├─ start-mumu-demo.bat / .ps1        # 双击一键启动后端 + 四端前端 + 双 MuMu 竖屏模拟器 + 电脑网页端演示
├─ start-demo-tunnel.ps1             # 一键开启零成本公网 HTTPS 四端演示隧道（Cloudflare + SSH 双通道容灾）
├─ docker-compose.yml                # 容器编排（MySQL 自动初始化 / Redis / RabbitMQ / Server / Nginx）
└─ nginx.conf                        # 生产环境四端静态路由、Swagger 与反向代理配置
```

</details>

### 常用测试与构建命令

```bash
# 运行后端全量单元测试（waimai-ai-tool 28 项 + waimai-server 139 项，共 167 项）
mvn test -pl waimai-server -am

# 前端模板静态引用校验 + 四端生产构建
cd waimai-web
npm run check:refs      # 扫描全部 .vue 模板未定义变量引用
npm run build           # 根路径构建（适合独立域名部署）
npm run build:nginx     # 子路径构建（/、/rider/、/merchant/、/admin/，适配 Docker Nginx 与演示隧道）
```

> 本地开发启动后端后，可直接访问在线接口文档：`http://localhost:8081/swagger-ui.html`。

---

## 📚 文档导航

| 编号 | 文档 | 核心内容 |
| :---: | :--- | :--- |
| 01 | [完整设计文档](docs/01-完整设计文档.md) | 数据库 DDL、接口契约、多路召回推荐、竞价算法与 Prompt 设计 |
| 02 | [模拟支付模块设计](docs/02-模拟支付模块设计.md) | 网关回调驱动支付架构与幂等扫码收银台设计 |
| 03 | [全链路测试用例](docs/03-全链路测试用例.md) | 四端核心业务用例清单与测试分层体系 |
| 04 | [开题对照检查报告](docs/04-开题对照检查报告_2026-11-30.md) | 工程实现与需求/开题指标逐条核对记录 |
| 06 | [前端设计](docs/06-前端设计.md) | Vue 3 Monorepo 工程化规范与共享包设计 |
| 08~10 | [AI 工具系统索引](docs/AI工具系统索引.md) | `waimai-ai-tool` 架构设计、技术实现与快速扩展指南 |
| 11 | [系统测试与推荐对比实验报告](docs/11-系统测试与推荐对比实验报告.md) | 接口压测、WS 延迟、防超卖、多路召回、Holt 预测与 AI 三级降级实测 |

---

## 🗺️ 迭代进度与规划

- [x] 四端 Apple 设计语言重构与「小饿外卖」品牌 SVG 体系
- [x] 多店独立购物车、配送费封顶、超距选址拦截与领券/富详情闭环
- [x] 15 分钟未支付自动取消 + 30 分钟待接单自动退款与客服双通道提醒
- [x] 骑手端首页定位确认、脱敏抢单大厅、三方信息卡与高德分段骑行路径规划
- [x] 纯 Java 原生 AI 引擎（12 工具 + 动态卡片 + 二次确认 + 三级降级熔断）
- [x] 可替换式阿里云 OSS + 本地双写混合存储
- [x] 引入菜品多规格 SKU（份量 / 辣度 / 加料服务端加价）与店铺多档满减活动
- [x] 账号安全闭环（SVG 算术验证码、5 次失败锁定、改密吊销历史 Token、主动登出黑名单）
- [x] Swagger / OpenAPI 3 在线文档（`/swagger-ui.html`）、管理端审计操作日志、CSV 报表导出与全屏指挥大屏
- [x] 接入 GitHub Actions 自动化 CI（Maven 单测 + 前端模板静态校验 + 四端根路径与 Nginx 子路径构建）
- [x] 零成本一键公网 HTTPS 四端演示隧道（`.\start-demo-tunnel.ps1 ` + 聚合网关 + 扫码收银台公网自适应）
- [x] 商家与骑手统一钱包闭环（单钱包合一 + 复用扫码收银台充值/提现冻结防双花/售后余额不足扫码补缴）
- [x] 四端平台公告系统（管理端定向发布统计 + 商家/骑手登录必读校验弹窗 + 全端公告箱）
- [x] 事务同步边界与高并发加固（`afterCommit` 发 MQ/清购物车、`afterCompletion` 防重复仅补 Redis、`RateLimitUtil` 单条原子 Lua）
- [x] AI 智能客服混合 SSE 流式打字机（独立异步线程池 + 多模型池首 token 降级 + `fetch + ReadableStream` 401 续期 + Nginx/Vite 防缓冲）
- [x] Apple Liquid Glass（Snell 物理光学折射 + 45° 菲涅尔镜面边 · 浅/暗双模）UI 升级（按钮水波扩散换肤 + 水滴流态导航 + 宽屏侧栏与抽屉自适应）
- [x] 同城「本周星选」周榜与下周盲拍（独立 `/star-hall` 展示页、商户自选 3 道招牌菜、首登公告弹窗与 `STAR_HALL` 转化统计）
- [x] 零侵入 Android 双端 WebView APK 壳子（`android-shell/` 双 Flavor、`start-mumu-demo.bat` 双 MuMu 模拟器 + 电脑网页版四端一键演示）
