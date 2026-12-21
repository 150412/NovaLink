# NovaLink

**Ultra-low-latency 2K 120Hz zero-VPN remote desktop & cloud gaming suite for Windows and Android.**

---

## Highlights

- **UltraLink v7 Zero-VPN Direct Engine**: Dual-stack native IPv6 + IPv4 STUN/ICE UDP hole punching with automatic proxy/TUN bypass (`IP_UNICAST_IF` / `IPV6_UNICAST_IF`) and 0-RTT XOR-FEC packet loss recovery.
- **Zero-Connect WAN Online Presence**: Encrypted MQTT Retained Presence + Last Will Testament (LWT) + lightweight `ping/pong` dual-probe — open NovaLink anywhere on 5G/Wi-Fi to immediately see whether your PC is online or waiting on the Windows Lock Screen, without starting a video stream.
- **Hardware 2K 120Hz Streaming & 48kHz Audio**: Native D3D11 + MediaFoundation hardware H.264/HEVC encoding (NVENC / AMF / QuickSync), automatic Virtual Display lifecycle, hardware `WDA_EXCLUDEFROMCAPTURE` Privacy Curtain, and WASAPI low-latency audio.
- **Pre-Login Remote Unlock**: High-priority `LocalSystem` Windows Service (`NovaLinkService`) starts silently before Windows sign-in and supports remote `Ctrl+Alt+Del` unlock.
- **Flagship Mobile Controls**:
  - Windows Precision Trackpad engine (1/2/3/4-finger gestures, pinch-to-zoom, inertial scroll, double-tap & long-press drag).
  - Native Windows Multi-Touch (`InjectTouchInput`) with automatic 3D camera + WASD multi-touch studio, 0% transparent virtual keys, wheel/list folders, and visual macro builder.
  - Cross-device batch file transfer, bidirectional clipboard sync, remote terminal, and Wake-on-LAN.
- **Obsidian Titanium & Liquid Glass UI + Multi-Language**: Live switching across **Follow System**, **English**, **简体中文**, **繁體中文**, and **日本語** on both Windows and Android.

---

## Building from Source

### Prerequisites
- **Windows Host**: .NET 8 SDK (`net8.0-windows`) + Inno Setup 6
- **Android Client**: JDK 17 + Android SDK Platform 35 & Build Tools 35.0.0

### Build Signed Android APK
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\android\build-apk.ps1
```
Output: `dist\MoonShineLink-Android.apk` (also embedded into the Windows host for QR download).

### Build Windows Installer (Inno Setup 6)
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\installer\build-installer.ps1
```
Output: `dist\NovaLink-<version>-Setup.exe`

---

## License

MIT / Personal & Open-Source Use.
