// Audio Stems.app's executable. The app carries the release's files in Resources/Audio Stems; they are copied to
// ~/Library/Application Support/Audio Stems when that copy is missing or older than the app, then Start MacOS.command
// runs there in Terminal (the first start installs Python and the libraries and shows its progress). The signed
// bundle never changes, so its signature stays valid; the in-app updater updates the copy.
// `--prepare-only` copies and prints the folder without opening Terminal (the release workflow's check).
import Foundation

func fail(_ message: String) -> Never {
    FileHandle.standardError.write(Data("Audio Stems: \(message)\n".utf8))
    exit(1)
}

// "31" or "18.1" as comparable numbers; a missing or unreadable VERSION counts as 0.
func version(of folder: URL) -> [Int] {
    let text = (try? String(contentsOf: folder.appendingPathComponent("app/VERSION"), encoding: .utf8)) ?? "0"
    return text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ".").map { Int($0) ?? 0 }
}

func older(_ a: [Int], than b: [Int]) -> Bool {
    for index in 0..<max(a.count, b.count) {
        let x = index < a.count ? a[index] : 0, y = index < b.count ? b[index] : 0
        if x != y { return x < y }
    }
    return false
}

func run(_ tool: String, _ arguments: [String]) {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: tool)
    process.arguments = arguments
    do { try process.run() } catch { fail("could not start \(tool): \(error)") }
    process.waitUntilExit()
    if process.terminationStatus != 0 { fail("\(tool) ended with \(process.terminationStatus)") }
}

guard let resources = Bundle.main.resourceURL else { fail("the app has no Resources folder") }
let bundled = resources.appendingPathComponent("Audio Stems")
let base = ProcessInfo.processInfo.environment["AUDIO_STEMS_APP_SUPPORT"].map { URL(fileURLWithPath: $0) }
    ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
let installed = base.appendingPathComponent("Audio Stems")
let launcher = installed.appendingPathComponent("Start MacOS.command")

if !FileManager.default.fileExists(atPath: launcher.path) || older(version(of: installed), than: version(of: bundled)) {
    // ditto merges into the folder (the Python environment in app/.venv stays) and, with --noqtn, drops the
    // download's quarantine flag from the copies, which were checked with the app.
    run("/usr/bin/ditto", ["--noqtn", bundled.path, installed.path])
}
if CommandLine.arguments.contains("--prepare-only") {
    print(installed.path)
    exit(0)
}
run("/usr/bin/open", ["-a", "Terminal", launcher.path])
