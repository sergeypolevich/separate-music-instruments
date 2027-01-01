import AVFoundation
import BackgroundTasks
import Shared
import UIKit

/// The app: one window with the page, and what the shared logic asks of the phone ([Phone] in IosApp.kt).
@main
final class AppDelegate: UIResponder, UIApplicationDelegate, Phone {
    var window: UIWindow?
    private(set) var app: IosApp!
    private(set) var page: PageController!
    private let work = BackgroundWork()

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let files = FileManager.default
        var data = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("AudioStems")
        let temp = files.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("AudioStems")
        for folder in [data, temp, data.appendingPathComponent("models")] { try? files.createDirectory(at: folder, withIntermediateDirectories: true) }
        // the songs and the weights are large and can be made again: not in the iCloud backup
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? data.setResourceValues(values)
        // plays with the silent switch on and the screen locked; the microphone is asked for by Practice alone
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)

        let bundle = Bundle.main.resourceURL!
        // the release number (app/VERSION); CFBundleVersion is only the build number an upload needs
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        app = IosApp(phone: self, runtime: OrtBridge(), web: bundle.appendingPathComponent("web").path, networks: bundle.appendingPathComponent("assets").path,
                     data: data.path, temp: temp.path, exports: files.urls(for: .documentDirectory, in: .userDomainMask)[0].path,
                     languages: Locale.preferredLanguages.joined(separator: ","), memory: Int64(ProcessInfo.processInfo.physicalMemory), version: version)
        app.language = UserDefaults.standard.string(forKey: "language")
        work.register()
        page = PageController(app: app, temp: temp)
        window = UIWindow(frame: UIScreen.main.bounds)
        window!.rootViewController = page
        window!.makeKeyAndVisible()
        app.started(device: Self.device, system: UIDevice.current.systemVersion)
        return true
    }

    /// The model's code, such as iPhone15,2.
    private static var device: String {
        var system = utsname()
        uname(&system)
        return withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }

    /// A file another app sent or opened here («Open in», the share sheet): iOS has put a copy in our Inbox.
    func application(_ application: UIApplication, open url: URL, options: [UIApplication.OpenURLOptionsKey: Any] = [:]) -> Bool {
        guard url.isFileURL else { return false }
        DispatchQueue.global(qos: .userInitiated).async {
            // a file opened in place stays where it is: the app takes a copy
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            let copy = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            guard (try? FileManager.default.copyItem(at: url, to: copy)) != nil else { return }
            if url.path.contains("/Inbox/") { try? FileManager.default.removeItem(at: url) }
            self.app.opened(path: copy.path, name: url.lastPathComponent)
            DispatchQueue.main.async { self.page.web.reload() }
        }
        return true
    }

    // MARK: Phone

    func decode(input: String, output: String) -> Int32 {
        do { return Int32(try Audio.decode(URL(fileURLWithPath: input), to: URL(fileURLWithPath: output))) } catch {
            NSLog("decode failed: %@", "\(error)")
            return 0
        }
    }

    func encodeFlac(wav: String, flac: String, rate: Int32) -> Bool {
        do { try Audio.encodeFlac(URL(fileURLWithPath: wav), to: URL(fileURLWithPath: flac), rate: Int(rate)); return true } catch {
            NSLog("FLAC failed: %@", "\(error)")
            return false
        }
    }

    func share(paths: [String]) { DispatchQueue.main.async { self.page.share(paths.map { URL(fileURLWithPath: $0) }) } }

    func message(text: String) { DispatchQueue.main.async { self.page.toast(text) } }

    func hot() -> Bool { ProcessInfo.processInfo.thermalState.rawValue >= ProcessInfo.ThermalState.critical.rawValue }

    func peakMemoryMb() -> Int64 {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        let status = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return status == KERN_SUCCESS ? info.ledger_phys_footprint_peak / 1_048_576 : 0
    }

    func working(text: String?, share: Double) { DispatchQueue.main.async { self.work.update(text, share) } }
}

/// Keeps the queue going when the user leaves the app: on iOS 26 a task the system shows with its progress (and a
/// button to stop it); before that iOS gives about half a minute, then the work waits until the app is opened again.
final class BackgroundWork {
    private static let name = "com.einspila.app.separation"
    private var working = false
    private var short = UIBackgroundTaskIdentifier.invalid
    private var long: AnyObject? // BGContinuedProcessingTask
    private var line = ""

    func register() {
        guard #available(iOS 26.0, *) else { return }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.name, using: .main) { [weak self] task in
            guard let self, self.working, let task = task as? BGContinuedProcessingTask else { return task.setTaskCompleted(success: true) }
            task.progress.totalUnitCount = 1000
            // stopped by the user or by iOS: the app is suspended soon and goes on when opened again
            task.expirationHandler = { DispatchQueue.main.async { self.long = nil; task.setTaskCompleted(success: false) } }
            self.long = task
        }
    }

    /// The current line and share; nil once the queue is empty. On the main thread.
    func update(_ text: String?, _ share: Double) {
        guard let text else { return finish() }
        if !working { working = true; begin(text) }
        line = text
        // the screen stays on while the app is open, as the song would stop with it before iOS 26
        UIApplication.shared.isIdleTimerDisabled = long == nil
        if #available(iOS 26.0, *), let task = long as? BGContinuedProcessingTask {
            task.progress.completedUnitCount = Int64(share * 1000)
            task.updateTitle("Einspila", subtitle: text)
        }
    }

    private func begin(_ text: String) {
        if #available(iOS 26.0, *) {
            let request = BGContinuedProcessingTaskRequest(identifier: Self.name, title: "Einspila", subtitle: text)
            request.strategy = .queue
            do { try BGTaskScheduler.shared.submit(request); return } catch { NSLog("background task: %@", "\(error)") }
        }
        short = UIApplication.shared.beginBackgroundTask(withName: "separation") { [weak self] in self?.endShort() }
    }

    private func endShort() {
        if short != .invalid { UIApplication.shared.endBackgroundTask(short) }
        short = .invalid
    }

    private func finish() {
        working = false
        UIApplication.shared.isIdleTimerDisabled = false
        endShort()
        if #available(iOS 26.0, *), let task = long as? BGContinuedProcessingTask { task.progress.completedUnitCount = 1000; task.setTaskCompleted(success: true) }
        long = nil
    }
}
