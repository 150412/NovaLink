import SwiftUI
import AVFoundation
import UIKit

/// Obsidian Kinetic QR Scanner View:
/// Smoked-obsidian floating top/bottom chrome, luminous champagne-gold -> cyan-emerald viewfinder,
/// auto-detected clipboard `moonshine://` 1-tap connect banner + manual paste link dialog.
public struct QrScannerView: View {
    @Environment(\.dismiss) private var dismiss
    let onScanned: (String) -> Void

    @State private var permissionDenied = false
    @State private var torchOn = false
    @State private var clipboardLink: String? = nil
    @State private var showManualPaste = false
    @State private var manualLink = ""

    public init(onScanned: @escaping (String) -> Void) {
        self.onScanned = onScanned
    }

    public var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if permissionDenied {
                VStack(spacing: 12) {
                    Image(systemName: "camera.fill")
                        .font(.largeTitle)
                        .foregroundColor(NovaTheme.champagneGold)
                    Text("需要相机权限以扫描电脑端连接二维码")
                        .foregroundColor(.white)
                        .font(.headline)
                    Text("请前往系统「设置 → NovaLink → 相机」中开启权限。")
                        .foregroundColor(NovaTheme.textSecondary(dark: true))
                        .font(.caption)
                }
                .padding()
            } else {
                CameraQrPreview(torchOn: torchOn, onScanned: onScanned, onDenied: { permissionDenied = true })
                    .ignoresSafeArea()

                // 252x252pt Obsidian Kinetic Luminous Viewfinder
                VStack(spacing: 18) {
                    Spacer()
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .fill(NovaTheme.champagneGold.opacity(0.05))
                        .overlay(
                            RoundedRectangle(cornerRadius: 22, style: .continuous)
                                .stroke(
                                    LinearGradient(
                                        colors: [NovaTheme.champagneGoldBright, NovaTheme.kineticCyan],
                                        startPoint: .topLeading,
                                        endPoint: .bottomTrailing
                                    ),
                                    lineWidth: 2.8
                                )
                        )
                        .shadow(color: NovaTheme.kineticCyan.opacity(0.35), radius: 14)
                        .frame(width: 252, height: 252)

                    Text("将电脑端「NovaLink」二维码放入框内即可自动配对秒连")
                        .font(.caption.weight(.semibold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .liquidGlassCapsule(forceDark: true, tint: Color.black.opacity(0.62))
                        .padding(.horizontal, 24)
                    Spacer()
                }
            }

            // Top Chrome Bar & Bottom Clipboard / Manual Paste Bar
            VStack {
                HStack(spacing: 8) {
                    Button { dismiss() } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "chevron.left")
                            Text("返回")
                        }
                        .font(.subheadline.weight(.bold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                        .padding(.horizontal, 13).padding(.vertical, 7.5)
                        .contentShape(Capsule())
                        .liquidGlassCapsule(interactive: true, forceDark: true, tint: Color.black.opacity(0.56))
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.92))
                    Spacer()
                    Text("扫描电脑端二维码")
                        .font(.headline.weight(.bold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Spacer()
                    Button { torchOn.toggle() } label: {
                        Text(torchOn ? "🔦 关灯" : "🔦 补光")
                            .font(.caption.weight(.bold))
                            .foregroundColor(torchOn ? NovaTheme.onAccentText(dark: true) : .white)
                            .padding(.horizontal, 13)
                            .padding(.vertical, 7.5)
                            .contentShape(Capsule())
                            .background(
                                Group {
                                    if torchOn {
                                        Capsule().fill(NovaTheme.primaryGradient)
                                    } else {
                                        Capsule().fill(Color.clear)
                                            .liquidGlassCapsule(interactive: true, forceDark: true, tint: Color.black.opacity(0.56))
                                    }
                                }
                            )
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.92))
                }
                .padding(.horizontal, 14)
                .padding(.top, 10)
                .padding(.bottom, 10)

                Spacer()

                VStack(spacing: 10) {
                    if let clip = clipboardLink {
                        Button { onScanned(clip) } label: {
                            Text("⚡ 检测到剪贴板连接口令 · 一键连接")
                                .font(.subheadline.weight(.bold))
                                .foregroundColor(NovaTheme.onAccentText(dark: true))
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .fill(NovaTheme.primaryGradient)
                                )
                                .shadow(color: NovaTheme.champagneGold.opacity(0.36), radius: 12, x: 0, y: 4)
                                .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                    }
                    Button {
                        manualLink = UIPasteboard.general.string ?? ""
                        showManualPaste = true
                    } label: {
                        Text("📋 手动粘贴连接口令 / 链接")
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(NovaTheme.champagneGoldBright)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .liquidGlassCard(cornerRadius: 16, interactive: true, forceDark: true)
                    }
                    .buttonStyle(NovaSpringButtonStyle())
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 22)
            }
        }
        .onAppear {
            if let s = UIPasteboard.general.string?.trimmingCharacters(in: .whitespacesAndNewlines),
               (s.lowercased().hasPrefix("moonshine://") || s.lowercased().contains("/connect?")) {
                clipboardLink = s
            }
        }
        .alert("通过连接口令接入", isPresented: $showManualPaste) {
            TextField("粘贴 moonshine://connect?... 链接", text: $manualLink)
            Button("取消", role: .cancel) {}
            Button("立即连接") { onScanned(manualLink) }
        }
    }
}

private struct CameraQrPreview: UIViewControllerRepresentable {
    let torchOn: Bool
    let onScanned: (String) -> Void
    let onDenied: () -> Void

    func makeUIViewController(context: Context) -> QrCameraViewController {
        let vc = QrCameraViewController()
        vc.onScanned = onScanned
        vc.onDenied = onDenied
        return vc
    }

    func updateUIViewController(_ uiViewController: QrCameraViewController, context: Context) {
        uiViewController.setTorch(torchOn)
    }
}

private final class QrCameraViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onScanned: ((String) -> Void)?
    var onDenied: (() -> Void)?

    private let session = AVCaptureSession()
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var didEmit = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            setupSession()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    if granted { self?.setupSession() }
                    else { self?.onDenied?() }
                }
            }
        default:
            DispatchQueue.main.async { [weak self] in self?.onDenied?() }
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        setTorch(false)
        if session.isRunning {
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                self?.session.stopRunning()
            }
        }
    }

    func setTorch(_ on: Bool) {
        guard let dev = AVCaptureDevice.default(for: .video), dev.hasTorch else { return }
        do {
            try dev.lockForConfiguration()
            dev.torchMode = on ? .on : .off
            dev.unlockForConfiguration()
        } catch {}
    }

    private func setupSession() {
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device),
              session.canAddInput(input) else {
            onDenied?()
            return
        }
        session.addInput(input)

        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { return }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
        output.metadataObjectTypes = [.qr]

        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        previewLayer = layer

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.session.startRunning()
        }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard !didEmit,
              let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
              let str = obj.stringValue, !str.isEmpty else { return }
        didEmit = true
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.session.stopRunning()
        }
        onScanned?(str)
    }
}
