# 月光闪连 MoonShineLink PRO v3.0.0

将 **Sunshine（被控端串流核心）**、**Moonlight（主控端硬解核心）**、**多模式内网穿透引擎（内置官方 FRP v0.72.0 / 原生公网 IPv6 直连 / 路由器 UPnP IGD / 自定义 DDNS）** 与 **Virtual Display Driver（2K 120Hz 虚拟显示器）** 深度融合的一体化远程控制软件，提供单文件 Windows 端与轻量化 Android 端。

---

## 核心特性（PRO v3.0.0）

- **四合一「🚇 内网穿透中心」**
  - **内置官方 FRP `v0.72.0`**：支持自建 VPS 一键脚本部署（`QUIC` / `KCP` / `TCP`，自动映射全部 9 条 Sunshine TCP+UDP 端口及端口偏移）及第三方隧道（SakuraFrp / OpenFrp / ChmlFrp）原始 `.toml` / `.ini` 配置粘贴。
  - **原生公网 IPv6 零中继满速直连**：自动启用 Sunshine `address_family = both`、自动识别本机公网 IPv6 并写入配对二维码，Android 端全链路支持 `[IPv6]` URL 格式化与 RTSP 目标重写。
  - **路由器 UPnP IGD 自动映射 & 自定义 DDNS**：自动探测公网 IPv4 / CGNAT 并下发端口映射。
  - **三路由智能直连**：Android 端按 `局域网直连 → FRP/UPnP/DDNS 穿透 → 原生公网 IPv6` 顺序自动选路。
- **2K 120Hz 虚拟显示器 & 全屏防断控优化**
  - 单虚拟屏去重管理、自动分辨率/刷新率匹配、全屏游戏触控与鼠标直点稳定化、触控方式跨次退出自动记忆。
- **自定义虚拟按键 & 虚拟手柄**
  - 6 套预设布局（办公/MOBA/FPS/RPG/手柄/自定义），支持多点触控隔离、边按边滑瞄准、角标拖拽调大小、网格吸附、宏组合键与震动反馈。
- **Android 8–16 全面适配 & 旗舰品牌视觉**
  - `minSdk=26` / `targetSdk=35`、`16KB` 页对齐、`v2/v3` 签名、DPI 防缩字保护、Edge-to-Edge 与预测性返回手势支持；全平台统一玻璃态新月闪电图标。

---

## 目录结构

- `Program.cs` / `MoonShineLink.csproj`：Windows 单文件宿主入口与项目配置
- `Config/`：应用配置与持久化
- `Services/`：Sunshine 托管、`IntranetTunnelService`（FRP/IPv6/UPnP）、配对协调器、双向文件传输、虚拟显示器与二维码编码器
- `UI/`：WPF 主界面（`MainWindow.xaml` / `MainWindow.xaml.cs`）、虚拟按键悬浮盘与托盘管理
- `Assets/`：Windows 多分辨率图标与品牌 Logo（`app.ico` / `app_logo.png`）
- `android/`：Android 原生 Java 客户端源码、自适应图标资源、`libmoonlight-core.so` 与独立打包脚本（`build-apk.ps1`）
- `scripts/`：依赖拉取（`fetch-deps.ps1`）、双端构建（`build-all.ps1`）与端到端验证（`verify-e2e.ps1`）

---

## 本地构建

```powershell
# 1. 下载官方预编译运行时依赖（Sunshine / Moonlight / VDD / FRP 等，缓存到 .cache/）
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\fetch-deps.ps1

# 2. 编译签名 Android APK 并发布单文件 Windows MoonShineLink.exe 到 dist/
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build-all.ps1
```
