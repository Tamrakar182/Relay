import RelayApp
import SwiftUI

@main
struct Main: App {
    var body: some Scene {
        WindowGroup {
            Screen().ignoresSafeArea().onOpenURL { IosAppKt.opened(url: $0) }
        }
    }
}

struct Screen: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        IosAppKt.MainViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
