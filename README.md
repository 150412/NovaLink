<div align="center">

<img src="Assets/app_logo.png" width="96" height="96" alt="NovaLink Logo" />

# NovaLink

**Ultra-low-latency 2K 120Hz zero-VPN remote desktop & cloud gaming suite for Windows, Android, and iOS.**

超低延迟 2K 120Hz 零 VPN 跨平台远程桌面与云游戏串流套件，支持 Windows / Android / iOS 三端互通。

[![Latest Release](https://img.shields.io/github/v/release/150412/NovaLink?display_name=tag&color=007AFF)](https://github.com/150412/NovaLink/releases/latest)
[![Platforms](https://img.shields.io/badge/Platforms-Windows%20%7C%20Android%20%7C%20iOS-34C759)](https://github.com/150412/NovaLink/releases/latest)
[![License](https://img.shields.io/badge/License-MIT-blue)](#license)

**English** · [简体中文](README_zh.md)

</div>

---

## 中文简介

**NovaLink** 是一套面向 **Windows、Android 与 iOS** 的超低延迟远程桌面与云游戏串流方案：

- **零 VPN 直连与强制加密**：内置 UltraLink v7.2 协议（原生 IPv6 + IPv4 STUN/ICE 打洞 + 强制 ECDH P-256 / AES-256-GCM 端到端加密），支持 Wi-Fi/5G 无缝切换与 0-RTT 丢包恢复。
- **2K 120Hz 硬件串流与 60Hz 屏幕墙**：支持 NVENC / AMF / QuickSync 硬件编码、48kHz 低延迟音频、自动虚拟显示器、隐私幕布、系统锁屏前远程解锁以及局域网/跨网 60Hz 多屏实时预览墙。
- **旗舰级移动端操控**：提供 Windows 精密触控板手势、原生多点触控、自定义虚拟按键与宏工作室、扫码直连、跨设备文件传输及双向剪贴板同步。

👉 查看完整中文说明、安装教程与端口配置：**[README_zh.md](README_zh.md)** | 前往 **[Releases](https://github.com/150412/NovaLink/releases/latest)** 下载三端安装包。

---

## Highlights

- **UltraLink v7.2 Zero-VPN Direct Engine & Mandatory E2E Encryption**: Dual-stack native IPv6 + IPv4 STUN/ICE UDP hole punching with mandatory ECDH P-256 + HKDF-SHA256 (`M7SE` AES-256-GCM) encryption across media, control, preview, and Screen Wall channels, automatic proxy/TUN bypass (`IP_UNICAST_IF` / `IPV6_UNICAST_IF`), seamless mid-stream Wi-Fi/5G handover, and 0-RTT XOR-FEC packet loss recovery.
- **60Hz Live Screen Wall (LAN & WAN)**: Hardware DXGI Desktop Duplication multi-monitor preview wall up to 60Hz with selectable resolution/FPS and 3-tier P2P UDP WAN fallback across Windows, Android, and iOS.
- **Zero-Connect WAN Online Presence**: Encrypted MQTT Retained Presence + Last Will Testament (LWT) + lightweight `ping/pong` dual-probe — open NovaLink anywhere on 5G/Wi-Fi to immediately see whether your PC is online or waiting on the Windows Lock Screen, without starting a video stream.
- **Hardware 2K 120Hz Streaming & 48kHz Audio**: Native D3D11 + MediaFoundation hardware H.264/HEVC encoding (NVENC / AMF / QuickSync), automatic Virtual Display lifecycle, High-DPI `WDA_EXCLUDEFROMCAPTURE` Privacy Curtain, and WASAPI low-latency audio.
- **Pre-Login Remote Unlock**: High-priority `LocalSystem` Windows Service (`NovaLinkService`) starts silently before Windows sign-in and supports remote `Ctrl+Alt+Del` unlock.
- **Flagship Mobile Controls (Android & iOS)**:
  - Windows Precision Trackpad engine (1/2/3/4-finger gestures, pinch-to-zoom, inertial scroll, double-tap & long-press drag).
  - Native Windows Multi-Touch (`InjectTouchInput`) with automatic 3D camera + WASD multi-touch studio, transparent virtual keys, wheel/list folders, and visual macro builder.
  - Cross-device batch file transfer, bidirectional clipboard sync, and remote terminal.
- **Unified Apple HIG UI & Multi-Language**: Cohesive tri-platform design and layered app icons across Windows, Android, and iOS with live switching across **Follow System**, **English**, **简体中文**, **繁體中文**, and **日本語**.

---

## Building from Source

### Prerequisites
- **Windows Host**: .NET 8 SDK (`net8.0-windows`) + Inno Setup 6
- **Android Client**: JDK 17 + Android SDK Platform 35 & Build Tools 35.0.0
- **iOS Client**: Xcode 16+ & XcodeGen (or GitHub Actions workflow `.github/workflows/ios-build.yml`)

### Build Signed Android APK
Windows:
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\android\build-apk.ps1
```
Linux / macOS:
```bash
./android/build-apk.sh
```
Output: `dist/MoonShineLink-Android.apk` & `dist/NovaLink-<version>.apk` (also staged into `payload/MoonShineLink-Android.apk` for embedding into the Windows host).

### Build Windows Installer (Inno Setup 6)
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\installer\build-installer.ps1
```
Output: `dist\NovaLink-<version>-Setup.exe`

### Build iOS ARM64 IPA
Push changes under `ios/` or trigger **NovaLink iOS IPA Build (ARM64)** in GitHub Actions, or run `xcodegen generate --spec ios/project.yml` followed by `xcodebuild` on macOS.

### Automated Tri-Platform Build & GitHub Release (GitHub Actions)
Workflow: `.github/workflows/release-all.yml` (**NovaLink Build & Release (Windows / Android / iOS)**)

- **Tag Release (Automatic)**: Push any `v*` tag (for example `git tag v2.2481.0101 && git push origin v2.2481.0101`) to build all three platforms (`NovaLink-<ver>-Setup.exe` with embedded APK + Virtual Display Driver, `NovaLink-<ver>.apk`, `NovaLink-iOS-v<ver>.ipa`), upload Actions Artifacts + `SHA256SUMS.txt`, and automatically create or update the corresponding GitHub Release.
- **Manual Run (`workflow_dispatch`)**: Run from the **Actions** tab with optional inputs to override `version`, select `platforms`, or toggle `publish_release` (defaults to Artifacts-only without modifying Releases).
- **Optional Android Release Signing Secrets**: Configure repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` to sign CI APKs with a persistent release keystore (falls back to an auto-generated debug keystore if unset).

---

## License

MIT / Personal & Open-Source Use.
