import EinspilaKit
import XCTest
@testable import EinspilaNative

/// The native app in a simulator: its screen comes up and stays, the audio core reads a file through cinterop.
/// SCREENSHOTS (TEST_RUNNER_SCREENSHOTS for xcodebuild) is where the pictures go.
@MainActor
final class AppTests: XCTestCase {
    private func picture(_ name: String) {
        guard let window = (UIApplication.shared.delegate as? AppDelegate)?.window else { return }
        let png = UIGraphicsImageRenderer(bounds: window.bounds).pngData { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        if let folder = ProcessInfo.processInfo.environment["SCREENSHOTS"] { try? png.write(to: URL(fileURLWithPath: folder).appendingPathComponent("\(name).png")) }
    }

    private func footprintMb() -> Double {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        _ = withUnsafeMutablePointer(to: &info) { $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) } }
        return Double(info.phys_footprint) / 1_048_576
    }

    func testTheScreenComesUp() async throws {
        try await Task.sleep(nanoseconds: 3_000_000_000)
        let root = (UIApplication.shared.delegate as? AppDelegate)?.window?.rootViewController
        XCTAssertNotNil(root?.view)
        picture("start")
        print("native app footprint: \(footprintMb()) MB")
    }

    func testTheAudioCoreReadsAFile() throws {
        // one second of a 440 Hz tone at half scale, 16-bit mono WAV
        let rate = 44100
        var data = Data()
        func put<T>(_ value: T) { withUnsafeBytes(of: value) { data.append(contentsOf: $0) } }
        data.append(contentsOf: Array("RIFF".utf8)); put(UInt32(36 + rate * 2)); data.append(contentsOf: Array("WAVEfmt ".utf8))
        put(UInt32(16)); put(UInt16(1)); put(UInt16(1)); put(UInt32(rate)); put(UInt32(rate * 2)); put(UInt16(2)); put(UInt16(16))
        data.append(contentsOf: Array("data".utf8)); put(UInt32(rate * 2))
        for i in 0..<rate { put(Int16(16383 * sin(2 * Double.pi * 440 * Double(i) / Double(rate)))) }
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("tone.wav")
        try data.write(to: file)
        let peaks = try XCTUnwrap(NativeAudio.shared.peaks(path: file.path, points: 8))
        XCTAssertEqual(peaks.size, 8)
        XCTAssertEqual(Double(peaks.get(index: 3)), 0.5, accuracy: 0.02)
    }
}
