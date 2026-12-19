# 小饿外卖 Android WebView 双端壳子（零侵入 H5）

本目录与 `waimai-web/` 完全解耦，不修改任何 H5 业务逻辑与打包属性。通过 Gradle `productFlavors` 一套壳子编译出两个独立安装包：

| Flavor | 应用名称 | 包名 (`applicationId`) | 默认加载地址 |
|---|---|---|---|
| `user` | **小饿外卖** | `com.waimai.shell.user` | `http://localhost:5173` |
| `rider` | **小饿骑手** | `com.waimai.shell.rider` | `http://localhost:5174` |

## 为什么这套方案最适合答辩多端演示？

- **零侵入 H5**：电脑/手机浏览器照常访问 `5173/5174`，改完前端代码**无需重新打包 APK**，刷新即可看到最新界面。
- **完整原生体验**：
  - 自动适配 Android 状态栏安全区，并被动监听 H5 根节点 `data-theme`，切换 Liquid Glass 浅色/暗色主题时连系统状态栏一起变色；
  - 自动授权 HTML5 GPS 定位（可直接配合 MuMu 虚拟定位演示骑手实时移动轨迹）；
  - 完整支持评价晒图/头像上传（`<input type="file">`）、`tel:` 拨号、WebSocket 实时单态、AI 客服 SSE 流式输出；
  - **免重打切换地址**：在安卓桌面**长按应用图标 → 配置服务器地址**，或连接失败页点击按钮，即可随时切换 `localhost` / `10.0.2.2` / 公网 HTTPS 地址。

## 两台 MuMu 模拟器 + 电脑浏览器四端演示流程

### 1. 启动宿主机后端与四端前端
按平时方式启动 Spring Boot 后端（`8081`）以及前端（`cd waimai-web && npm run dev`），确保：
- 用户端：`http://localhost:5173`
- 骑手端：`http://localhost:5174`
- 商家端：`http://localhost:5175`（电脑浏览器打开）
- 管理端：`http://localhost:5176`（电脑浏览器打开）

### 2. 打开两台 MuMu 模拟器并一键装包 + 端口转发
在 MuMu 多开器里打开 2 台模拟器，等进入安卓桌面后，在项目根目录执行：

```powershell
# 首次使用：自动识别两台 MuMu、建立 localhost 端口转发、安装并直接拉起两个 APK
.\android-shell\connect-mumu.ps1 -Install -Launch
```

以后每次重启 MuMu 模拟器，只需重新打通一次端口转发即可（不用重复装包）：

```powershell
.\android-shell\connect-mumu.ps1 -Launch
```

> **提示**：使用 `adb reverse` 让模拟器访问 `http://localhost:5173` / `5174`（而不是 `10.0.2.2`），可以让 WebView 将其识别为安全上下文，从而正常启用 GPS 模拟定位。

### 3. 手动重编 APK（仅当修改了壳子源码时需要）

```powershell
.\android-shell\build-apk.ps1
```

产物位于 `android-shell/dist-apk/waimai-user.apk` 与 `android-shell/dist-apk/waimai-rider.apk`（也可直接拖进 MuMu 窗口安装）。
