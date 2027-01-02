import MediaPlayer
import AVFoundation
import XCTest
@testable import AudioStems

/// The whole app in a simulator, through its page: a file opened, separated by the real htdemucs (its weights are
/// downloaded), played, analysed, exported. SCREENSHOTS (TEST_RUNNER_SCREENSHOTS for xcodebuild) is where the pictures go.
@MainActor
final class AppTests: XCTestCase {
    private var delegate: AppDelegate { UIApplication.shared.delegate as! AppDelegate }

    @discardableResult
    private func js(_ body: String, _ arguments: [String: Any] = [:]) async throws -> Any? {
        try await delegate.page.web.callAsyncJavaScript(body, arguments: arguments, in: nil, contentWorld: .page)
    }

    /// Asks the page until it answers true.
    private func wait(_ seconds: Double, _ what: String, _ body: String, file: StaticString = #filePath, line: UInt = #line) async throws {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end {
            if (try? await js(body)) as? Bool == true { return }
            try await Task.sleep(nanoseconds: 500_000_000)
        }
        await picture("failed")
        let page = try? await js("return document.body.innerText.slice(0, 1500)")
        XCTFail("\(what): not within \(seconds) s. The page: \(page ?? "")\nThe log: \(log().suffix(6000))", file: file, line: line)
        throw CancellationError()
    }

    private func log() -> String {
        let data = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("AudioStems/logs/app.jsonl")
        return (try? String(contentsOf: data, encoding: .utf8)) ?? ""
    }

    private func picture(_ name: String) async {
        guard let image = try? await delegate.page.web.takeSnapshot(configuration: nil), let png = image.pngData() else { return }
        if let folder = ProcessInfo.processInfo.environment["SCREENSHOTS"] { try? png.write(to: URL(fileURLWithPath: folder).appendingPathComponent("\(name).png")) }
    }

    override func setUp() { continueAfterFailure = false }

    func testAFileBecomesPlayingStems() async throws {
        try await wait(60, "the page", "return document.readyState === 'complete' && !!document.querySelector('#search-trigger')")
        let trusted = try await js("return { secure: isSecureContext, worklet: 'audioWorklet' in AudioContext.prototype, microphone: !!navigator.mediaDevices, agent: navigator.userAgent, platform: audioStemsPlatform }") as? [String: Any]
        print("the page's context: \(trusted ?? [:])")
        XCTAssertEqual(trusted?["secure"] as? Bool, true)
        XCTAssertEqual(trusted?["worklet"] as? Bool, true)
        XCTAssertEqual(trusted?["microphone"] as? Bool, true)
        await picture("start")
        try await js("document.querySelector('#confirm-cancel').click()") // «Tell the author it works?»

        // 12 s of a chord with a click every half second, as a WAV through the page's own file field
        try await js("""
        const rate = 44100, frames = rate * 12, view = new DataView(new ArrayBuffer(44 + frames * 4));
        const text = (at, s) => { for (let i = 0; i < s.length; i++) view.setUint8(at + i, s.charCodeAt(i)); };
        text(0, "RIFF"); view.setUint32(4, 36 + frames * 4, true); text(8, "WAVEfmt "); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 2, true);
        view.setUint32(24, rate, true); view.setUint32(28, rate * 4, true); view.setUint16(32, 4, true); view.setUint16(34, 16, true); text(36, "data"); view.setUint32(40, frames * 4, true);
        for (let i = 0; i < frames; i++) {
          const t = i / rate, since = (i % (rate / 2)) / rate;
          const v = 0.1 * (Math.sin(2 * Math.PI * 220 * t) + Math.sin(2 * Math.PI * 277.18 * t) + Math.sin(2 * Math.PI * 329.63 * t)) + 0.5 * Math.exp(-since * 60) * Math.sin(2 * Math.PI * 1000 * t);
          view.setInt16(44 + i * 4, v * 32767, true); view.setInt16(46 + i * 4, v * 32767, true);
        }
        const files = new DataTransfer(); files.items.add(new File([view.buffer], "Тест — song.wav", { type: "audio/wav" }));
        const field = document.querySelector("#file-input"); field.files = files.files; field.dispatchEvent(new Event("change"));
        """)
        try await wait(30, "the project", "return (await (await fetch('/api/v1/projects')).json()).length === 1")
        try await wait(1200, "the separation", "return ['completed', 'failed'].includes((await (await fetch('/api/v1/projects')).json())[0].job_status)")
        let project = try await js("const [p] = await (await fetch('/api/v1/projects')).json(); return await (await fetch(`/api/v1/projects/${p.project_id}`)).json()") as! [String: Any]
        print("the log:\n\(log())")
        XCTAssertEqual((project["job"] as? [String: Any])?["status"] as? String, "completed")
        XCTAssertEqual(project["title"] as? String, "Тест — song")
        let stems = (project["assets"] as! [[String: Any]]).filter { $0["asset_type"] as? String == "stem" }
        XCTAssertEqual(stems.map { $0["stem_name"] as! String }, ["vocals", "drums", "bass", "other"])
        XCTAssertEqual(Set(stems.map { $0["media_format"] as! String }), ["flac"])

        // the page shows the mixer and plays the decoded stems
        try await wait(60, "the player", "return !!document.querySelector('[data-action=toggle]')")
        try await wait(60, "the decoded stems", "return !!document.querySelector('[data-engine=stretch]')")
        await picture("project")
        let before = try await js("return document.querySelector('#detail-time').textContent") as? String
        try await js("document.querySelector('[data-action=toggle]').click()")
        try await Task.sleep(nanoseconds: 4_000_000_000)
        let after = try await js("return document.querySelector('#detail-time').textContent") as? String
        print("the time: \(before ?? "") → \(after ?? "")")
        XCTAssertNotEqual(before, after)
        XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyTitle] as? String, "Тест — song")
        await picture("playing")
        try await js("document.querySelector('[data-action=toggle]').click()")

        // chords and beats in the background, as the plugins ask for them
        for kind in ["chords", "beats"] {
            try await js("const [p] = await (await fetch('/api/v1/projects')).json(); await fetch(`/api/v1/projects/${p.project_id}/${kind}`, { method: 'POST' })", ["kind": kind])
            try await wait(180, kind, "const [p] = await (await fetch('/api/v1/projects')).json(); const a = await (await fetch(`/api/v1/projects/${p.project_id}/\(kind)`)).json(); window.found = a; return a.status === 'done' || a.status === 'failed'")
            let found = try await js("return { status: found.status, text: JSON.stringify(found.result).slice(0, 400) }") as? [String: Any]
            print("\(kind): \(found ?? [:])")
            XCTAssertEqual(found?["status"] as? String, "done")
        }

        // the mix as heard, in the folder the Files app shows
        let exported = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Тест — song — mix.flac")
        try? FileManager.default.removeItem(at: exported)
        try await wait(30, "the export button", "return !document.querySelector('#save-mix').hidden")
        try await js("document.querySelector('#save-mix').click()")
        for _ in 0..<120 where !FileManager.default.fileExists(atPath: exported.path) { try await Task.sleep(nanoseconds: 500_000_000) }
        await picture("exported")
        let file = try AVAudioFile(forReading: exported)
        XCTAssertEqual(Double(file.length) / file.fileFormat.sampleRate, 12, accuracy: 0.2)

        // the language chosen in Settings survives a reload
        try await js("document.cookie = 'audio-stems-language=ru; path=/'; location.reload()")
        try await wait(30, "the page in Russian", "return document.documentElement.lang === 'ru' && document.readyState === 'complete'")
        try await Task.sleep(nanoseconds: 3_000_000_000)
        await picture("russian")
        try await js("document.cookie = 'audio-stems-language=en; path=/'")
    }

    /// The page's resources for tools/measure (MEASURE=1 only): the six-stem project of tools/measure/page.py put in
    /// the app's folder, then the same steps; each phase prints «MEASURE <name> <start> <end>» for ios_sampler.py.
    func testMeasurePlayback() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["MEASURE"] == "1", "only for tools/measure")
        try await wait(60, "the page", "return document.readyState === 'complete' && !!document.querySelector('#search-trigger')")
        try? await js("document.querySelector('#confirm-cancel').click()") // «Tell the author it works?»
        let id = UUID().uuidString.lowercased(), rate = 44100, frames = 240 * rate
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("AudioStems/projects/\(id)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var assets: [[String: Any]] = []
        for (n, name) in ["vocals", "drums", "bass", "guitar", "piano", "other"].enumerated() {
            let asset = UUID().uuidString.lowercased()
            var samples = [Int16](repeating: 0, count: frames * 2), peaks = [Double](repeating: 0, count: 8192), seed = UInt64(n + 1)
            for i in 0..<frames {
                let t = Double(i) / Double(rate), beat = (t * 2).truncatingRemainder(dividingBy: 1)
                seed = seed &* 6364136223846793005 &+ 1442695040888963407
                let noise = Double(Int64(bitPattern: seed) >> 11) / Double(1 << 52)
                let v = 0.3 * sin(2 * .pi * 110 * Double(n + 1) * t) * (0.6 + 0.4 * sin(t * Double(n + 1))) + 0.2 * noise * exp(-beat * Double(8 + n * 4))
                let clipped = max(-1, min(1, v))
                samples[2 * i] = Int16(clipped * 32767); samples[2 * i + 1] = samples[2 * i]
                peaks[i * 8192 / frames] = max(peaks[i * 8192 / frames], abs(clipped))
            }
            let wav = FileManager.default.temporaryDirectory.appendingPathComponent("\(asset).wav"), flac = dir.appendingPathComponent("\(asset).flac")
            var data = Data(count: 44)
            samples.withUnsafeBytes { data.append(contentsOf: $0) }
            try data.write(to: wav)
            try Audio.encodeFlac(wav, to: flac, rate: rate)
            try FileManager.default.removeItem(at: wav)
            for points in [1024, 8192] {
                let levels = stride(from: 0, to: 8192, by: 8192 / points).map { peaks[$0..<($0 + 8192 / points)].max()! }
                let waveform: [String: Any] = ["asset_id": asset, "sample_rate": rate, "channels": 2, "frame_count": frames,
                                               "duration_seconds": Double(frames) / Double(rate), "start_seconds": 0.0, "levels": levels]
                try JSONSerialization.data(withJSONObject: waveform).write(to: dir.appendingPathComponent("\(asset).\(points).json"))
            }
            let size = (try FileManager.default.attributesOfItem(atPath: flac.path)[.size] as! NSNumber).intValue
            assets.append(["asset_id": asset, "asset_type": "stem", "stem_name": name, "media_format": "flac", "byte_size": size, "available": true])
        }
        let first = assets[0]["asset_id"] as! String
        try FileManager.default.copyItem(at: dir.appendingPathComponent("\(first).flac"), to: dir.appendingPathComponent("source.flac"))
        assets.insert(["asset_id": UUID().uuidString.lowercased(), "asset_type": "source_audio", "stem_name": NSNull(), "media_format": "flac",
                       "byte_size": assets[0]["byte_size"]!, "available": true], at: 0)
        let input = "0000000000000000.flac/Measure song.flac"
        let project: [String: Any] = [
            "project_id": id, "batch_id": UUID().uuidString.lowercased(), "input_type": "local_file", "input_value": input, "source_id": NSNull(),
            "title": "Measure song", "name": NSNull(), "created_at": "2027-01-01T00:00:00Z", "start_seconds": 0.0, "shared_bytes": 0, "progress": 1.0,
            "source": "source.flac", "disk_bytes": assets.map { $0["byte_size"] as! Int }.reduce(0, +), "assets": assets,
            "job": ["job_id": UUID().uuidString.lowercased(), "status": "completed", "current_stage": "separation", "retry_count": 0,
                    "error_summary": NSNull(), "input_value": input, "separation_options": ["model_name": "bs_roformer_sw", "device": "cpu"]]]
        try JSONSerialization.data(withJSONObject: project).write(to: dir.appendingPathComponent("project.json"))

        func mark(_ name: String, _ start: Date, _ end: Date = Date()) { print("MEASURE \(name) \(start.timeIntervalSince1970) \(end.timeIntervalSince1970)") }
        func phase(_ name: String, _ seconds: UInt64) async throws {
            let start = Date()
            try await Task.sleep(nanoseconds: seconds * 1_000_000_000)
            mark(name, start)
        }
        try await Task.sleep(nanoseconds: 10_000_000_000)  // the stems' buffers written above are given back
        let opened = Date()
        try await js("location.reload()")
        try await wait(60, "the project tab", "return !!document.querySelector('.project-tab')")
        try await js("if (!document.querySelector('[data-action=toggle]')) document.querySelector('.project-tab').click()")
        try await wait(300, "the decoded stems", "return !!document.querySelector('[data-action=toggle]') && !!document.querySelector('[data-engine=stretch]')")
        mark("open_ready", opened)
        try await phase("opened_idle", 15)
        let before = try await js("return document.querySelector('#detail-time').textContent") as? String
        try await js("document.querySelector('[data-action=toggle]').click()")
        try await phase("play_100", 60)
        let after = try await js("return document.querySelector('#detail-time').textContent") as? String
        XCTAssertNotEqual(before, after)
        let changed = Date()
        try await js("const s = document.querySelector('[data-control=speed]'); s.value = '75'; s.dispatchEvent(new Event('input', { bubbles: true }))")
        try await wait(60, "75 %", "return document.querySelector('.footer-speed').dataset.engine === 'stretch'")
        mark("speed_ready", changed)
        try await phase("play_75", 60)
        try await js("document.querySelector('[data-action=toggle]').click()")
        try await phase("paused", 30)
        await picture("measured")
    }

    /// The system's codecs: a FLAC of a 16-bit WAV holds its samples, and decodes to them.
    func testFlacKeepsTheSamples() throws {
        let folder = FileManager.default.temporaryDirectory
        let wav = folder.appendingPathComponent("a.wav"), flac = folder.appendingPathComponent("a.flac"), back = folder.appendingPathComponent("b.wav")
        let frames = 100_000
        var samples = [Int16](repeating: 0, count: frames * 2)
        for i in 0..<samples.count { samples[i] = Int16(truncatingIfNeeded: i &* 7919) / 2 }
        var data = Data(count: 44)
        samples.withUnsafeBytes { data.append(contentsOf: $0) }
        try data.write(to: wav)
        try Audio.encodeFlac(wav, to: flac, rate: 44100)
        XCTAssertEqual(try Audio.decode(flac, to: back), 44100)
        let decoded = try Data(contentsOf: back).dropFirst(44)
        XCTAssertEqual(decoded.count, frames * 8)
        let floats = decoded.withUnsafeBytes { Array($0.bindMemory(to: Float.self)) }
        XCTAssertEqual(floats.map { Int16(($0 * 32768).rounded()) }, samples)
    }
}
