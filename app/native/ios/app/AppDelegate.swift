import AVFoundation
import EinspilaKit
import UIKit

/// The native app: the Compose screen of ../app over the projects in the app's Documents folder.
@main
class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        try? AVAudioSession.sharedInstance().setCategory(.playback) // the core's miniaudio is built without AVFoundation
        let home = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].path
        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = MainKt.MainViewController(home: home)
        window?.makeKeyAndVisible()
        return true
    }
}
