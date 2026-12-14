package audiostems.app

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import audiostems.engine.WavWriter
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/**
 * The first audio track of [input] decoded by Android's codecs into a stereo float WAV at the track's own rate, which
 * it returns. Channels as Demucs's loader takes them: mono to both sides, of more than two the first two.
 */
fun decode(input: File, output: File): Int {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    var writer: WavWriter? = null
    try {
        extractor.setDataSource(input.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("no audio track")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        var out = codec.outputFormat
        var rate = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var left = FloatArray(0)
        var right = FloatArray(0)
        var samples = FloatArray(0)
        var shorts = ShortArray(0)
        while (true) {
            while (!inputDone) { // all the input the codec takes now, without waiting
                val index = codec.dequeueInputBuffer(0)
                if (index < 0) break
                run {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) out = codec.outputFormat
            if (index < 0) continue
            val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset).limit(info.offset + info.size)
            val channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val encoding = if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) out.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            val float = when (encoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> true
                AudioFormat.ENCODING_PCM_16BIT -> false
                else -> throw IOException("unsupported PCM encoding $encoding")
            }
            val total = info.size / if (float) 4 else 2
            if (samples.size < total) { samples = FloatArray(total); shorts = ShortArray(total) }
            if (float) buffer.asFloatBuffer().get(samples, 0, total)
            else { buffer.asShortBuffer().get(shorts, 0, total); for (i in 0 until total) samples[i] = shorts[i] / 32768f }
            val count = total / channels
            if (count > 0) {
                val sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (writer == null) { rate = sampleRate; writer = WavWriter(output, rate) }
                if (sampleRate != rate) throw IOException("the sample rate changes within the track")
                if (left.size < count) { left = FloatArray(count); right = FloatArray(count) }
                for (i in 0 until count) {
                    left[i] = samples[i * channels]
                    right[i] = samples[i * channels + if (channels > 1) 1 else 0]
                }
                writer.write(left, right, count)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (writer == null) throw IOException("no audio decoded")
        return rate
    } finally {
        writer?.close()
        codec?.run { runCatching { stop() }; release() }
        extractor.release()
    }
}
