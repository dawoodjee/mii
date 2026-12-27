import MiiUI
import SwiftUI

@main
struct MiiApp: SwiftUI.App {
    var body: some Scene {
        WindowGroup {
            Screens().ignoresSafeArea().preferredColorScheme(.light)
        }
    }
}

/// The screens are in Kotlin, the same as on Android: see ../ui.
struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { IosKt.MiiViewController(seal: seal) }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
