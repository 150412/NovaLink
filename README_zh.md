<div align="center">

<img src="Assets/app_logo.png" width="96" height="96" alt="NovaLink Logo" />

# NovaLink

**超低延迟 2K 120Hz 零 VPN 跨平台远程桌面与云游戏串流套件（Windows / Android / iOS）**

[![Latest Release](https://img.shields.io/github/v/release/150412/NovaLink?display_name=tag&color=007AFF)](https://github.com/150412/NovaLink/releases/latest)
[![Platforms](https://img.shields.io/badge/Platforms-Windows%20%7C%20Android%20%7C%20iOS-34C759)](#平台支持与快速安装)
[![License](https://img.shields.io/badge/License-MIT-blue)](#开源许可)

[English](README.md) · **简体中文**

</div>

---

## 核心亮点

- **UltraLink v7.2 零 VPN 直连引擎与强制端到端加密**：支持原生双栈 IPv6 与 IPv4 STUN/ICE UDP 打洞，视频、音频、输入控制、RPC、预览及屏幕墙全通道强制启用 ECDH P-256 + HKDF-SHA256 + AES-256-GCM（`M7SE`）端到端加密；自动绕过代理/TUN 虚拟网卡（`IP_UNICAST_IF` / `IPV6_UNICAST_IF`），支持串流过程中 Wi-Fi / 5G 无缝切换与 0-RTT XOR-FEC 丢包恢复。
- **60Hz 实时屏幕墙（局域网 & 跨网）**：基于硬件 DXGI Desktop Duplication 的多显示器实时预览墙，局域网与广域网均支持最高 60Hz，可自由调节画质与帧率，三端支持三层 P2P UDP 跨网回退。
- **零连接广域网在线状态感知**：基于加密 MQTT Retained Presence + 遗嘱消息（LWT）+ 轻量 `ping/pong` 双重探测——在 5G 或外网 Wi-Fi 下打开 App 即可直接查看电脑是否在线或处于 Windows 锁屏界面，无需拉起视频流。
- **硬件 2K 120Hz 串流与 48kHz 低延迟音频**：Windows 端采用原生 D3D11 + MediaFoundation 硬件 H.264 / HEVC 编码（支持 NVENC / AMF / QuickSync），支持自动虚拟显示器（VDD）生命周期管理、高 DPI `WDA_EXCLUDEFROMCAPTURE` 隐私幕布与 WASAPI 48kHz 低延迟音频；Android 与 iOS 分别基于 `MediaCodec` 和 `VideoToolbox` 实现硬件零拷贝解码。
- **预登录远程解锁**：高权限 `LocalSystem` Windows 守护服务（`NovaLinkService`）在 Windows 登录前即可静默就绪，支持在系统锁屏界面远程连接并发送 `Ctrl+Alt+Del` 解锁进入桌面。
- **旗舰级移动端操控（Android & iOS）**：
  - **Windows 精密触控板引擎**：支持单指/双指/三指/四指手势、双指捏合缩放、惯性滚动、双击与长按拖拽。
  - **原生多点触控与虚拟按键工作室**：支持 Windows 原生多点触控（`InjectTouchInput`）、3D 视角与 WASD 组合多点触控、半透明虚拟按键、轮盘/列表折叠菜单以及可视化宏编排。
  - **全能远程工具**：支持扫码秒连（`moonshine://connect`）、跨设备批量文件传输、双向剪贴板同步、应用快速启动与远程终端。
- **三端统一 Apple HIG 界面与多语言**：Windows、Android、iOS 统一视觉风格与分层图标，支持 **跟随系统**、**English**、**简体中文**、**繁體中文**、**日本語** 实时切换。

---

## 平台支持与快速安装

前往 [GitHub Releases](https://github.com/150412/NovaLink/releases/latest) 下载最新版本的三端安装包：

| 平台 | 安装包文件 | 系统要求 | 安装说明 |
| :--- | :--- | :--- | :--- |
| **Windows（主机 / 查看器）** | `NovaLink-<版本>-Setup.exe` | Windows 10 / 11 (x64) | 运行安装包，建议勾选防火墙放行规则；已内置虚拟显示器驱动与 Android 安装包（支持桌面扫码下载） |
| **Android 客户端** | `NovaLink-<版本>.apk` | Android 8.0+（API 26+） | 直接下载安装，或在电脑端 NovaLink 界面扫码一键下载并配对 |
| **iOS 客户端** | `NovaLink-iOS-v<版本>.ipa` | iOS 16+（iPhone / iPad，支持 120Hz ProMotion） | 可通过 **TrollStore（巨魔商店）** 永久安装，或使用 **Sideloadly / AltStore / SideStore / 爱思助手** 自签安装 |

> **升级提示**：UltraLink v7.2 已全面启用强制端到端加密（`M7SE` AES-256-GCM），升级时请保持 Windows、Android、iOS 三端版本一致。

---

## 网络端口说明

Windows 安装程序可自动添加以下防火墙放行规则（手动配置防火墙或路由器时可参考）：

| 协议 | 端口 | 用途 |
| :--- | :--- | :--- |
| **UDP** | `47992` | 局域网设备自动发现 |
| **UDP** | `47996` | UltraLink v7.2 视频 / 音频 / 键鼠 / 屏幕墙直连通道 |
| **UDP** | `47997` | 可选自定义 UDP 中继通道 |
| **TCP** | `47991`、`47995` | 配对协调、文件传输与控制通道 |

---

## 从源码构建

### 环境依赖
- **Windows 端**：.NET 8 SDK（`net8.0-windows`）+ Inno Setup 6
- **Android 端**：JDK 17 + Android SDK Platform 35 & Build Tools 35.0.0
- **iOS 端**：Xcode 16+ & XcodeGen（或直接使用仓库内的 GitHub Actions 云打包）

### 编译签名 Android APK
Windows：
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\android\build-apk.ps1
```
Linux / macOS：
```bash
./android/build-apk.sh
```
产物路径：`dist/MoonShineLink-Android.apk` 与 `dist/NovaLink-<version>.apk`（同时会写入 `payload/MoonShineLink-Android.apk`，供 Windows 安装包内嵌）。

### 编译 Windows 安装包（Inno Setup 6）
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\installer\build-installer.ps1
```
产物路径：`dist\NovaLink-<version>-Setup.exe`

### 编译 iOS ARM64 IPA
推送 `ios/` 目录变更或手动运行 GitHub Actions 中的 **NovaLink iOS IPA Build (ARM64)**，或在 macOS 本地执行 `xcodegen generate --spec ios/project.yml` 后使用 `xcodebuild` 编译打包。

### GitHub Actions 三端统一构建与自动发版
工作流文件：`.github/workflows/release-all.yml`（**NovaLink Build & Release (Windows / Android / iOS)**）

- **打标签自动发版**：推送任意 `v*` 标签（例如 `git tag v2.2481.0101 && git push origin v2.2481.0101`），会自动构建三端产物（Windows 安装包自动内嵌本次编出的 APK 与虚拟显示器驱动）、上传 Actions Artifacts 与 `SHA256SUMS.txt`，并自动创建或更新对应的 GitHub Release。
- **手动触发（`workflow_dispatch`）**：在仓库 **Actions** 页面手动运行，支持自定义 `version`、选择构建平台 `platforms`、切换 `macos_runner`，以及勾选是否 `publish_release`（默认仅上传 Artifact，不改动现有 Release）。
- **可选 Android 正式签名 Secrets**：在仓库 `Settings → Secrets and variables → Actions` 配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 后，CI 会自动使用固定正式密钥签名，便于手机无痛覆盖升级（未配置时默认使用自动生成的 `debug.keystore`）。

---

## 开源许可

MIT / 个人及开源学习使用。
