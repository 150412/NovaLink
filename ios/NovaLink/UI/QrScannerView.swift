import SwiftUI
import AVFoundation
import UIKit

/// 1:1 SwiftUI + UIKit port of Android QrScanActivity.java:
/// Top bar with Back + Torch toggle ("🔦 补光"/"🔦 关灯"), 248x248pt teal viewfinder,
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
                    Image(systemName: "camera.fill").font(.largeTitle).foregroundColor(.gray)
                    Text("需要相机权限以扫描电脑端连接二维码").foregroundColor(.white).font(.headline)
                    Text("请前往系统「设置 → NovaLink → 相机」中开启权限。").foregroundColor(.gray).font(.caption)
                }
                .padding()
            } else {
                CameraQrPreview(torchOn: torchOn, onScanned: onScanned, onDenied: { permissionDenied = true })
                    .ignoresSafeArea()

                // 248x248pt Teal Viewfinder
                VStack(spacing: 16) {
                    Spacer()
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .fill(Color(red: 0.078, green: 0.722, blue: 0.651).opacity(0.06))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .stroke(Color(red: 0.176, green: 0.831, blue: 0.749), lineWidth: 3)
                        )
                        .frame(width: 248, height: 248)

                    Text("将电脑端「NovaLink」二维码放入框内即可自动配对秒连")
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 28)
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
                        .foregroundColor(.white)
                        .padding(.horizontal, 12).padding(.vertical, 7)
                        .contentShape(Capsule())
                        .liquidGlassCapsule(interactive: true, forceDark: true, tint: Color.black.opacity(0.42))
                    }
                    .buttonStyle(.plain)
                    Spacer()
                    Text("扫描电脑端二维码")
                        .font(.headline)
                        .foregroundColor(.white)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Spacer()
                    Button { torchOn.toggle() } label: {
                        Text(torchOn ? "🔦 关灯" : "🔦 补光")
                            .font(.caption.weight(.bold))
                            .foregroundColor(.white)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .contentShape(Capsule())
                            .liquidGlassCapsule(interactive: true, forceDark: true, tint: torchOn ? NovaTheme.amber.opacity(0.50) : Color.black.opacity(0.42))
                    }
                    .buttonStyle(.plain)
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
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .liquidGlassCard(cornerRadius: 16, interactive: true, forceDark: true, tint: Color(red: 0.051, green: 0.580, blue: 0.533).opacity(0.65))
                        }
                        .buttonStyle(.plain)
                    }
                    Button {
                        manualLink = UIPasteboard.general.string ?? ""
                        showManualPaste = true
                    } label: {
                        Text("📋 手动粘贴连接口令 / 链接")
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(.white)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .liquidGlassCard(cornerRadius: 16, interactive: true, forceDark: true, tint: Color.black.opacity(0.48))
                    }
                    .buttonStyle(.plain)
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
        try? dev.lockForConfiguration()
        dev.torchMode = on ? .on : .off
        dev.unlockForConfiguration()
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
        session.stopRunning()
        onScanned?(str)
    }
}
