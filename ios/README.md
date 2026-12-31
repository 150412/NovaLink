# NovaLink iOS 原生客户端（v2.1.259a）

专为 iPhone / iPad（iOS 16+，支持 120Hz ProMotion）打造的 **NovaLink UltraLink v7 原生 Swift / SwiftUI 远程控制电脑客户端**，与 Windows 电脑端 NovaLink v2.1.259a 字节级协议互通，**零第三方库依赖**。

---

## 核心功能

- **2K 120Hz 硬件解码串流**：基于 Apple `VideoToolbox` + `AVSampleBufferDisplayLayer` 零拷贝硬件渲染，支持 HEVC (H.265) / H.264、0-RTT XOR-FEC 丢包恢复与 1-RTT 选择性 NACK 重传。
- **零 VPN 跨网直连（UltraLink v7）**：自动竞速 **局域网 UDP 47996 → 公网 IPv6 直通 → 国内 STUN IPv4 双向打洞（含对称 NAT 端口预测）→ 可选自定义 UDP 中继**，采用 `CryptoKit` AES-256-GCM 加密信令。
- **双模式触控与自定义虚拟按键**：支持 **精密触控板模式**（单指移动/轻点左键、双指轻点右键、双指滚轮）与 **直接触控点击模式**；内置 **自定义虚拟按键工作室**（WASD 模拟摇杆、FPS/RPG/办公预设、自由拖拽摆位、增删改键与透明度调节），以及中文输入法与常用 Windows 快捷键（Win / Alt+Tab / Esc / Ctrl+Alt+Del）。
- **实时屏幕墙**：多台在线电脑实时预览，支持标清/高清/超清画质与帧率切换。
- **双向文件传输**：浏览下载电脑共享文件到 iPhone「文件」App，或选择本机文件上传至电脑。
- **设备全能管理**：扫码秒连（`moonshine://connect`）、远程锁屏/休眠/重启/关机、Wake-on-LAN 远程开机、电脑端「快速启动」应用同步与远程 PowerShell 终端。

---

## 方式一：无需 Mac，用 GitHub Actions 免费 2 分钟云编译 `.ipa`（推荐）

本文件夹已内置完整的 `.github/workflows/build-ios-ipa.yml` 自动打包流水线：

1. 登录 [GitHub](https://github.com)，新建一个仓库（公开或私有均可，例如 `NovaLink-iOS`）。
2. 将桌面 **`NovaLink-iOS`** 文件夹内的全部内容（注意包含隐藏目录 `.github/workflows/build-ios-ipa.yml`、`project.yml` 和 `NovaLink/`）上传推送到该仓库的 `main` 分支：
   ```powershell
   cd "$env:USERPROFILE\Desktop\NovaLink-iOS"
   git init -b main
   git add .
   git commit -m "NovaLink iOS v2.1.259a"
   git remote add origin https://github.com/<你的用户名>/NovaLink-iOS.git
   git push -u origin main
   ```
3. 打开 GitHub 仓库顶部的 **Actions** 页面，等待 **Build NovaLink iOS IPA (v2.1.259a)** 运行完成（约 1~2 分钟）。
4. 在底部 **Artifacts** 区域下载 **`NovaLink-iOS-v2.1.259a-IPA`** 解压即可得到 **`NovaLink-iOS-v2.1.259a.ipa`**。
5. 安装到 iPhone / iPad：
   - **巨魔商店（TrollStore）**：直接导入 `.ipa` 永久安装。
   - **自签安装（免费 Apple ID）**：使用 **爱思助手 / Sideloadly / AltStore / SideStore** 导入 `.ipa` 安装，安装后在手机「设置 → 通用 → VPN 与设备管理」信任开发者证书即可使用。

---

## 方式二：在 macOS + Xcode 本地直接编译安装到真机

1. 将整个 `NovaLink-iOS` 文件夹拷贝到 Mac。
2. 在终端执行：
   ```bash
   brew install xcodegen
   cd NovaLink-iOS
   xcodegen generate
   open NovaLink.xcodeproj
   ```
3. 在 Xcode 左侧选择 `NovaLink` Target → **Signing & Capabilities** 选择你的 Apple ID 个人团队，连接 iPhone / iPad 点击 **Run (⌘R)** 即可直接真机运行。
