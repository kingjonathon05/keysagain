package app.keysagain.importer.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

class AudioDecodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Decodes any platform-supported audio file (MP3, AAC/M4A, FLAC, Ogg, WAV) to mono float PCM at [targetRate]. */
object AudioDecoder {
    suspend fun decodeMono(
        context: Context,
        uri: Uri,
        targetRate: Int = NoteTranscriber.SAMPLE_RATE,
        maxSeconds: Int = 8 * 60,
        progress: (Float) -> Unit = {},
    ): FloatArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            try { extractor.setDataSource(context, uri, null) } catch (e: Exception) { throw AudioDecodeException("Couldn't open that audio file", e) }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw AudioDecodeException("No audio track in that file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val codec = try { MediaCodec.createDecoderByType(mime) } catch (e: Exception) { throw AudioDecodeException("This phone can't decode $mime audio", e) }
            val out = FloatArrayBuilder(targetRate * 60)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var channels = format.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1
                var rate = format.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 44100
                var encoding = AudioFormat.ENCODING_PCM_16BIT
                var resampler = Resampler(rate, targetRate, out)
                var mono = FloatArray(8192)
                val maxSamples = targetRate.toLong() * maxSeconds
                while (!outputDone) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0 || extractor.sampleTime > maxSeconds * 1_000_000L) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                                if (durationUs > 0) progress((extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            channels = f.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: channels
                            val newRate = f.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: rate
                            encoding = f.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING) ?: AudioFormat.ENCODING_PCM_16BIT
                            if (newRate != rate) { rate = newRate; resampler = Resampler(rate, targetRate, out) }
                        }
                        outIdx >= 0 -> {
                            val buf = codec.getOutputBuffer(outIdx)
                            if (buf != null && info.size > 0) {
                                buf.position(info.offset); buf.limit(info.offset + info.size)
                                val ordered = buf.slice().order(ByteOrder.nativeOrder())
                                val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                                val frames = info.size / bytesPerSample / channels.coerceAtLeast(1)
                                if (mono.size < frames) mono = FloatArray(frames)
                                if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val fb = ordered.asFloatBuffer()
                                    for (i in 0 until frames) { var s = 0f; for (c in 0 until channels) s += fb.get(i * channels + c); mono[i] = s / channels }
                                } else {
                                    val sb = ordered.asShortBuffer()
                                    for (i in 0 until frames) { var s = 0; for (c in 0 until channels) s += sb.get(i * channels + c); mono[i] = s / (32768f * channels) }
                                }
                                resampler.push(mono, frames)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || out.size >= maxSamples) outputDone = true
                        }
                    }
                }
                resampler.flush()
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            progress(1f)
            if (out.size < targetRate) throw AudioDecodeException("That recording is too short (under a second)")
            out.toArray()
        } finally {
            extractor.release()
        }
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null
}
