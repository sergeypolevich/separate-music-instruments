import AVFoundation

/// Decoding and FLAC with the system's codecs, as Android's Decoder.kt and Flac.kt.
enum Audio {
    struct Failed: Error { let reason: String }

    /// The first audio track of a file (audio, or video whose sound is taken) as a stereo float WAV at its own rate,
    /// which it returns. Channels as Demucs's loader takes them: mono to both sides, of more than two the first two.
    static func decode(_ input: URL, to output: URL) throws -> Int {
        let asset = AVURLAsset(url: input, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        guard let track = asset.tracks(withMediaType: .audio).first else { throw Failed(reason: "no audio track") }
        let reader = try AVAssetReader(asset: asset)
        let samples = AVAssetReaderTrackOutput(track: track, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true,
            AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false])
        samples.alwaysCopiesSampleData = false
        reader.add(samples)
        guard reader.startReading() else { throw reader.error ?? Failed(reason: "reading did not start") }

        FileManager.default.createFile(atPath: output.path, contents: Data(count: 44))
        let file = try FileHandle(forWritingTo: output)
        defer { try? file.close() }
        try file.seekToEnd()
        var rate = 0
        var frames = 0
        var pending = Data(capacity: 1 << 21)
        while let buffer = samples.copyNextSampleBuffer() {
            try autoreleasepool {
                guard let description = CMSampleBufferGetFormatDescription(buffer),
                      let format = CMAudioFormatDescriptionGetStreamBasicDescription(description)?.pointee,
                      let block = CMSampleBufferGetDataBuffer(buffer) else { return }
                if rate == 0 { rate = Int(format.mSampleRate) }
                guard Int(format.mSampleRate) == rate else { throw Failed(reason: "the sample rate changes within the track") }
                let channels = Int(format.mChannelsPerFrame)
                let count = CMBlockBufferGetDataLength(block) / 4 / channels
                var values = [Float](repeating: 0, count: count * channels)
                let status = values.withUnsafeMutableBytes { CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: count * channels * 4, destination: $0.baseAddress!) }
                guard status == noErr else { throw Failed(reason: "samples could not be read: \(status)") }
                if channels == 2 {
                    values.withUnsafeBytes { pending.append(contentsOf: $0) }
                } else {
                    var stereo = [Float](repeating: 0, count: count * 2)
                    for i in 0..<count {
                        stereo[2 * i] = values[i * channels]
                        stereo[2 * i + 1] = values[i * channels + (channels > 1 ? 1 : 0)]
                    }
                    stereo.withUnsafeBytes { pending.append(contentsOf: $0) }
                }
                frames += count
                if pending.count > 1 << 20 { try file.write(contentsOf: pending); pending.removeAll(keepingCapacity: true) }
            }
        }
        guard reader.status == .completed else { throw reader.error ?? Failed(reason: "reading stopped") }
        guard frames > 0 else { throw Failed(reason: "no audio decoded") }
        try file.write(contentsOf: pending)
        try file.seek(toOffset: 0)
        try file.write(contentsOf: header(rate: rate, frames: frames))
        return rate
    }

    private static func header(rate: Int, frames: Int) -> Data {
        var data = Data()
        func add<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        let size = UInt32(truncatingIfNeeded: frames * 8)
        data.append(contentsOf: "RIFF".utf8); add(size &+ 36); data.append(contentsOf: "WAVEfmt ".utf8)
        add(UInt32(16)); add(UInt16(3)); add(UInt16(2)); add(UInt32(rate)); add(UInt32(rate * 8)); add(UInt16(8)); add(UInt16(32))
        data.append(contentsOf: "data".utf8); add(size)
        return data
    }

    /// A 16-bit stereo WAV with the 44-byte header the app writes, as 16-bit FLAC.
    static func encodeFlac(_ input: URL, to output: URL, rate: Int) throws {
        func check(_ status: OSStatus, _ step: String) throws {
            if status != noErr { throw Failed(reason: "\(step): \(status)") }
        }
        var pcm = AudioStreamBasicDescription(mSampleRate: Double(rate), mFormatID: kAudioFormatLinearPCM,
            mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked, mBytesPerPacket: 4, mFramesPerPacket: 1,
            mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
        var flac = AudioStreamBasicDescription(mSampleRate: Double(rate), mFormatID: kAudioFormatFLAC,
            mFormatFlags: kAppleLosslessFormatFlag_16BitSourceData, mBytesPerPacket: 0, mFramesPerPacket: 0, mBytesPerFrame: 0,
            mChannelsPerFrame: 2, mBitsPerChannel: 0, mReserved: 0)
        let source = try FileHandle(forReadingFrom: input)
        defer { try? source.close() }
        try source.seek(toOffset: 44)
        var opened: ExtAudioFileRef?
        try check(ExtAudioFileCreateWithURL(output as CFURL, kAudioFileFLACType, &flac, nil, AudioFileFlags.eraseFile.rawValue, &opened), "create")
        let file = opened!
        do {
            try check(ExtAudioFileSetProperty(file, kExtAudioFileProperty_ClientDataFormat, UInt32(MemoryLayout.size(ofValue: pcm)), &pcm), "format")
            while true {
                let more = try autoreleasepool { () -> Bool in
                    guard var bytes = try source.read(upToCount: 1 << 18), bytes.count >= 4 else { return false }
                    let frames = UInt32(bytes.count / 4)
                    try bytes.withUnsafeMutableBytes { raw in
                        var buffers = AudioBufferList(mNumberBuffers: 1, mBuffers: AudioBuffer(mNumberChannels: 2, mDataByteSize: frames * 4, mData: raw.baseAddress))
                        try check(ExtAudioFileWrite(file, frames, &buffers), "write")
                    }
                    return true
                }
                if !more { break }
            }
        } catch {
            ExtAudioFileDispose(file)
            throw error
        }
        try check(ExtAudioFileDispose(file), "close")
    }
}
