package audiostems.app

import android.media.MediaCodec
import android.media.MediaFormat
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * A 16-bit stereo WAV as written by WavWriter (44-byte header) into FLAC, with Android's own encoder (libFLAC,
 * level 5 as soundfile's default). The encoder's output, header first, is the file; it cannot seek back, so the
 * total sample count in STREAMINFO is filled in here (the page needs it for the duration).
 */
fun encodeFlac(wav: File, flac: File, rate: Int = 44100) {
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, rate, 2).apply {
        setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 16)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC)
    val frames = (wav.length() - 44) / 4
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        DataInputStream(wav.inputStream().buffered(1 shl 20)).use { input ->
            flac.outputStream().buffered(1 shl 20).use { output ->
                input.readFully(ByteArray(44)) // DataInputStream: skipNBytes and readNBytes need Android 13
                val info = MediaCodec.BufferInfo()
                var fed = 0L
                var inputDone = false
                // Every free input buffer filled and every ready output taken without waiting; it waits only when
                // neither can move (waiting 10 ms at each step cost a third of the time)
                while (true) {
                    var moved = false
                    while (!inputDone) {
                        val index = codec.dequeueInputBuffer(0)
                        if (index < 0) break
                        val buffer = codec.getInputBuffer(index)!!
                        val bytes = ByteArray(minOf(buffer.remaining().toLong() / 4, frames - fed).toInt() * 4)
                        input.readFully(bytes)
                        buffer.put(bytes)
                        val time = fed * 1_000_000 / rate
                        fed += bytes.size / 4
                        inputDone = fed == frames
                        codec.queueInputBuffer(index, 0, bytes.size, time, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        moved = true
                    }
                    val index = codec.dequeueOutputBuffer(info, if (moved) 0 else 2_000)
                    if (index < 0) continue
                    val buffer = codec.getOutputBuffer(index)!!
                    val bytes = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(bytes)
                    output.write(bytes)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
    } finally {
        codec.release()
    }
    RandomAccessFile(flac, "rw").use { file ->
        val head = ByteArray(26).also { file.readFully(it) }
        check(String(head, 0, 4) == "fLaC" && head[4].toInt() and 0x7f == 0) { "the encoder wrote no STREAMINFO" }
        // STREAMINFO from byte 8: total samples are its 36 bits from bit 108, i.e. the low half of byte 21 and bytes 22-25
        head[21] = ((head[21].toInt() and 0xf0) or ((frames ushr 32).toInt() and 0x0f)).toByte()
        for (i in 0 until 4) head[22 + i] = (frames ushr (24 - 8 * i)).toByte()
        file.seek(0)
        file.write(head)
    }
}
