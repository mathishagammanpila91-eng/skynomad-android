package com.skydive.assistant.voice

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.ByteArrayOutputStream

/** 16 kHz mono speech to AAC with ADTS headers: about a tenth the size of WAV. */
object AacEncoder {
    fun encode(samples: FloatArray, rate: Int): ByteArray {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var read = 0
            var fed = false
            val end = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < end) {
                if (!fed) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val buffer = codec.getInputBuffer(i)!!.apply { clear() }.order(java.nio.ByteOrder.nativeOrder())
                        val n = minOf(samples.size - read, buffer.remaining() / 2)
                        for (k in 0 until n) buffer.putShort((samples[read + k] * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                        val at = read * 1_000_000L / rate
                        read += n
                        fed = read >= samples.size
                        codec.queueInputBuffer(i, 0, n * 2, at, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val buffer = codec.getOutputBuffer(o)!!
                        buffer.position(info.offset)
                        val frame = ByteArray(info.size).also { buffer.get(it) }
                        out.write(header(frame.size, rate))
                        out.write(frame)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return out.toByteArray()
                }
            }
            error("The encoder didn't finish")
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    /** The seven bytes that let each AAC frame stand on its own. */
    fun header(size: Int, rate: Int): ByteArray {
        val length = size + 7
        val index = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000).indexOf(rate)
        return byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            (0x40 or (index shl 2)).toByte(),
            (0x40 or (length shr 11)).toByte(),
            (length shr 3).toByte(),
            (((length and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte()
        )
    }
}
