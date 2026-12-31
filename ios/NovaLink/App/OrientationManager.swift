import SwiftUI
import UIKit

/// Manages programmatic orientation locking (forcing Landscape Fullscreen in StreamSessionView,
/// toggling Portrait/Landscape live, and restoring Portrait on the main workbench).
@MainActor
public final class OrientationManager: ObservableObject {
    public static let shared = OrientationManager()

    @Published public private(set) var allowedMask: UIInterfaceOrientationMask = .portrait
    @Published public private(set) var isLandscapeLocked: Bool = false

    private init() {}

    public func lockLandscape() {
        allowedMask = .landscape
        isLandscapeLocked = true
        applyMask(.landscape)
    }

    public func lockPortrait() {
        allowedMask = .portrait
        isLandscapeLocked = false
        applyMask(.portrait)
    }

    public func toggleStreamOrientation() {
        if isLandscapeLocked {
            lockPortrait()
        } else {
            lockLandscape()
        }
    }

    private func applyMask(_ mask: UIInterfaceOrientationMask) {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        for scene in scenes {
            for win in scene.windows {
                win.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
                win.rootViewController?.presentedViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
            let prefs = UIWindowScene.GeometryPreferences.iOS(interfaceOrientations: mask)
            scene.requestGeometryUpdate(prefs) { _ in }
        }
    }
}

public final class NovaAppDelegate: NSObject, UIApplicationDelegate {
    public func application(
        _ application: UIApplication,
        supportedInterfaceOrientationsFor window: UIWindow?
    ) -> UIInterfaceOrientationMask {
        OrientationManager.shared.allowedMask
    }
}

/// Transparent UIViewControllerRepresentable placed inside StreamSessionView so iOS
/// auto-hides the Home Indicator, hides the status bar, and defers all screen-edge system gestures.
public struct StreamSystemChromeController: UIViewControllerRepresentable {
    public init() {}

    public func makeUIViewController(context: Context) -> ChromeVC {
        ChromeVC()
    }

    public func updateUIViewController(_ uiViewController: ChromeVC, context: Context) {
        uiViewController.setNeedsUpdateOfHomeIndicatorAutoHidden()
        uiViewController.setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
        uiViewController.setNeedsStatusBarAppearanceUpdate()
    }

    public final class ChromeVC: UIViewController {
        public override var prefersStatusBarHidden: Bool { true }
        public override var prefersHomeIndicatorAutoHidden: Bool { true }
        public override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge { .all }

        public override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            setNeedsUpdateOfHomeIndicatorAutoHidden()
            setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
            setNeedsStatusBarAppearanceUpdate()
        }
    }
}
