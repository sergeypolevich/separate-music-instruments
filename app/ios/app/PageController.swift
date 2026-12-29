import MediaPlayer
import Shared
import UIKit
import WebKit

/// The desktop's page (app/web) in a web view whose every request the app answers itself, as Android's MainActivity.
/// WebKit trusts a scheme the app handles like https, so AudioWorklet and the microphone work.
final class PageController: UIViewController, WKURLSchemeHandler, WKScriptMessageHandlerWithReply, WKUIDelegate, WKNavigationDelegate {
    static let scheme = "audiostems"
    static let home = URL(string: "\(scheme)://app/")!

    private(set) var web: WKWebView!
    private let app: IosApp
    private let bodies: URL
    private var stopped = Set<ObjectIdentifier>() // requests the page gave up; main thread
    private let answers = DispatchQueue(label: "answers", qos: .userInitiated, attributes: .concurrent)
    private var themeWatch: NSKeyValueObservation?
    private var lightPage = false

    init(app: IosApp, temp: URL) {
        self.app = app
        bodies = temp.appendingPathComponent("bodies")
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("made in code") }

    /// As Android's page script: text bodies travel in a header, longer ones and files in parts to a file the request
    /// names (WebKit gives a scheme handler no file bodies). The language cookie goes to the app: WebKit keeps none here.
    private static let script = """
    window.audioStemsPlatform = "ios";
    navigator.sendBeacon = undefined; // refuses the app's scheme; the page then uses fetch
    {
      const send = (message) => window.webkit.messageHandlers.app.postMessage(message);
      const base64 = (bytes) => { let s = ""; for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192)); return btoa(s); };
      const plain = window.fetch;
      window.fetch = async (input, init = {}) => {
        const { body, ...rest } = init;
        if (body === undefined || body === null) return plain(input, init);
        if (typeof body === "string" && body.length <= 2000) return plain(input, { ...rest, headers: { ...init.headers, "X-Body": encodeURIComponent(body) } });
        const blob = body instanceof Blob ? body : new Blob([body]), id = crypto.randomUUID();
        await send({ kind: "body", id, part: "" });
        for (let i = 0; i < blob.size; i += 786432) await send({ kind: "body", id, part: base64(new Uint8Array(await blob.slice(i, i + 786432).arrayBuffer())) });
        return plain(input, { ...rest, headers: { ...init.headers, "X-Body-File": id } });
      };
      window.AudioStemsMedia = {
        update: (title, playing, position, duration, rate) => { send({ kind: "media", title, playing, position, duration, rate }); },
        stop: () => { send({ kind: "media" }); },
      };
      Object.defineProperty(document, "cookie", { get: () => "", set: (text) => {
        const found = /^audio-stems-language=([a-z]*)/.exec(text);
        if (found) send({ kind: "language", code: found[1] });
      } });
      for (const level of ["error", "warn"]) { const log = console[level]; console[level] = (...all) => { send({ kind: "log", text: all.map(String).join(" ") }); log(...all); }; }
      window.addEventListener("error", (event) => send({ kind: "log", text: `${event.message} (${event.filename}:${event.lineno})` }));
      window.addEventListener("unhandledrejection", (event) => send({ kind: "log", text: `unhandled: ${event.reason}` }));
    }
    """

    override func loadView() {
        let configuration = WKWebViewConfiguration()
        configuration.setURLSchemeHandler(self, forURLScheme: Self.scheme)
        configuration.allowsInlineMediaPlayback = true
        configuration.mediaTypesRequiringUserActionForPlayback = []
        configuration.userContentController.addUserScript(WKUserScript(source: Self.script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        configuration.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "app")
        web = WKWebView(frame: .zero, configuration: configuration)
        web.uiDelegate = self
        web.navigationDelegate = self
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.translatesAutoresizingMaskIntoConstraints = false
        #if DEBUG
        if #available(iOS 16.4, *) { web.isInspectable = true }
        #endif
        view = UIView()
        view.backgroundColor = UIColor(red: 0x10 / 255, green: 0x16 / 255, blue: 0x14 / 255, alpha: 1) // the page's dark --bg
        web.isOpaque = false // the view's colour shows while the page loads
        web.backgroundColor = .clear
        // Behind the notch and the home indicator: the page's own background (its theme-color), in either theme.
        themeWatch = web.observe(\.themeColor, options: [.initial, .new]) { [weak self] web, _ in
            guard let self, let color = web.themeColor else { return }
            var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
            color.getRed(&red, green: &green, blue: &blue, alpha: nil)
            self.view.backgroundColor = color
            self.lightPage = 0.299 * red + 0.587 * green + 0.114 * blue > 0.5
            self.setNeedsStatusBarAppearanceUpdate()
        }
        view.addSubview(web)
        let safe = view.safeAreaLayoutGuide // clear of the notch and the home indicator
        NSLayoutConstraint.activate([web.topAnchor.constraint(equalTo: safe.topAnchor), web.bottomAnchor.constraint(equalTo: safe.bottomAnchor),
                                     web.leadingAnchor.constraint(equalTo: safe.leadingAnchor), web.trailingAnchor.constraint(equalTo: safe.trailingAnchor)])
    }

    override var preferredStatusBarStyle: UIStatusBarStyle { lightPage ? .darkContent : .lightContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        try? FileManager.default.createDirectory(at: bodies, withIntermediateDirectories: true)
        lockScreenControls()
        web.load(URLRequest(url: Self.home))
    }

    // MARK: Requests

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        let request = task.request
        let url = request.url!
        let parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let query = Dictionary((parts?.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { _, last in last })
        let id = ObjectIdentifier(task)
        stopped.remove(id)
        answers.async { [app] in
            let answer = app.answer(method: request.httpMethod ?? "GET", path: url.path.isEmpty ? "/" : url.path, query: query, headers: request.allHTTPHeaderFields ?? [:])
            defer { app.close(answer: answer) }
            var headers = answer.headers
            headers["Content-Type"] = answer.mime.hasPrefix("text/") || answer.mime.hasSuffix("json") ? "\(answer.mime); charset=utf-8" : answer.mime
            let response = HTTPURLResponse(url: url, statusCode: Int(answer.status), httpVersion: "HTTP/1.1", headerFields: headers)!
            // A task the page gave up must get nothing more (WebKit raises an exception); both happen on the main thread.
            func give(_ work: () -> Void) -> Bool {
                DispatchQueue.main.sync { if self.stopped.contains(id) { return false }; work(); return true }
            }
            guard give({ task.didReceive(response) }) else { return }
            while let data = autoreleasepool(invoking: { app.read(answer: answer, size: 1 << 18) }) {
                guard give({ task.didReceive(data) }) else { return }
            }
            _ = give { task.didFinish() }
        }
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) { stopped.insert(ObjectIdentifier(task)) }

    // MARK: Messages from the page

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage, replyHandler: @escaping (Any?, String?) -> Void) {
        guard let fields = message.body as? [String: Any] else { return replyHandler(nil, "not an object") }
        switch fields["kind"] as? String {
        case "body":
            guard let id = fields["id"] as? String, UUID(uuidString: id) != nil, let part = fields["part"] as? String, let data = Data(base64Encoded: part) else {
                return replyHandler(nil, "a malformed part")
            }
            let file = bodies.appendingPathComponent(id.lowercased())
            do {
                if !FileManager.default.fileExists(atPath: file.path) {
                    try FileManager.default.createDirectory(at: bodies, withIntermediateDirectories: true) // a storage clean-up removes it
                    try Data().write(to: file)
                }
                let handle = try FileHandle(forWritingTo: file)
                defer { try? handle.close() }
                try handle.seekToEnd()
                try handle.write(contentsOf: data)
                replyHandler(nil, nil)
            } catch { replyHandler(nil, error.localizedDescription) }
        case "media":
            media(fields)
            replyHandler(nil, nil)
        case "language":
            let code = fields["code"] as? String
            app.language = code
            UserDefaults.standard.set(code, forKey: "language")
            replyHandler(nil, nil)
        case "log":
            NSLog("page: %@", fields["text"] as? String ?? "")
            replyHandler(nil, nil)
        default: replyHandler(nil, "unknown")
        }
    }

    // MARK: The lock screen and headset buttons

    /// What the page plays (app.js reportMedia), without a title when no song is open.
    private func media(_ fields: [String: Any]) {
        let center = MPNowPlayingInfoCenter.default()
        guard let title = fields["title"] as? String else { return center.nowPlayingInfo = nil }
        let playing = fields["playing"] as? Bool ?? false
        let rate = fields["rate"] as? Double ?? 1
        center.nowPlayingInfo = [MPMediaItemPropertyTitle: title, MPMediaItemPropertyArtist: "Einspila",
            MPMediaItemPropertyPlaybackDuration: fields["duration"] as? Double ?? 0, MPNowPlayingInfoPropertyElapsedPlaybackTime: fields["position"] as? Double ?? 0,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? rate : 0]
        center.playbackState = playing ? .playing : .paused
    }

    private func lockScreenControls() {
        let commands = MPRemoteCommandCenter.shared()
        func add(_ command: MPRemoteCommand, _ action: String, _ seconds: @escaping (MPRemoteCommandEvent) -> Double = { _ in 0 }) {
            command.addTarget { [weak self] event in
                self?.web.evaluateJavaScript("window.audioStemsMediaAction && audioStemsMediaAction('\(action)', \(seconds(event)))")
                return .success
            }
        }
        add(commands.playCommand, "play")
        add(commands.pauseCommand, "pause")
        commands.skipBackwardCommand.preferredIntervals = [10]
        commands.skipForwardCommand.preferredIntervals = [10]
        add(commands.skipBackwardCommand, "seekbackward")
        add(commands.skipForwardCommand, "seekforward")
        add(commands.changePlaybackPositionCommand, "seekto") { ($0 as? MPChangePlaybackPositionCommandEvent)?.positionTime ?? 0 }
        commands.togglePlayPauseCommand.addTarget { [weak self] _ in
            let action = MPNowPlayingInfoCenter.default().playbackState == .playing ? "pause" : "play"
            self?.web.evaluateJavaScript("window.audioStemsMediaAction && audioStemsMediaAction('\(action)', 0)")
            return .success
        }
    }

    // MARK: What a browser would do

    /// Practice records the user: iOS asks once for the app, and the page is the app's own.
    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(type == .microphone && origin.`protocol` == Self.scheme ? .grant : .deny)
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler() })
        present(alert, animated: true)
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        let system = Bundle(for: UIButton.self) // UIKit's own translations
        alert.addAction(UIAlertAction(title: system.localizedString(forKey: "Cancel", value: nil, table: nil), style: .cancel) { _ in completionHandler(false) })
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler(true) })
        present(alert, animated: true)
    }

    /// Links out of the app open in the browser.
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = action.request.url, ["http", "https"].contains(url.scheme) else { return decisionHandler(.allow) }
        UIApplication.shared.open(url)
        decisionHandler(.cancel)
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = action.request.url, ["http", "https"].contains(url.scheme) { UIApplication.shared.open(url) }
        return nil
    }

    /// iOS ended the page's process to get memory back (a separation is heavy): the page again.
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.load(URLRequest(url: Self.home)) }

    // MARK: What the app shows

    func share(_ files: [URL]) {
        let sheet = UIActivityViewController(activityItems: files, applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = view
        sheet.popoverPresentationController?.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.maxY - 80, width: 1, height: 1)
        present(sheet, animated: true)
    }

    /// A short text at the bottom, as Android's toast.
    func toast(_ text: String) {
        let label = UILabel()
        label.text = text
        label.numberOfLines = 0
        label.textAlignment = .center
        label.font = .preferredFont(forTextStyle: .subheadline)
        label.textColor = .systemBackground
        let box = UIView()
        box.backgroundColor = .label.withAlphaComponent(0.9)
        box.layer.cornerRadius = 12
        for item in [label, box] { item.translatesAutoresizingMaskIntoConstraints = false }
        box.addSubview(label)
        view.addSubview(box)
        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: box.topAnchor, constant: 10), label.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -10),
            label.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: 16), label.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -16),
            box.centerXAnchor.constraint(equalTo: view.centerXAnchor), box.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -90),
            box.widthAnchor.constraint(lessThanOrEqualTo: view.widthAnchor, constant: -40)])
        UIAccessibility.post(notification: .announcement, argument: text)
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { box.removeFromSuperview() }
    }
}
