package app.keysagain.midi.mic

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Spotify Basic Pitch (ICASSP 2022 "nmp" model, Apache 2.0) on LiteRT. Input: 2 s of mono audio at 22050 Hz
 * (43844 samples); outputs per ~11.6 ms frame: onset and note posteriors for the 88 piano keys (and a pitch
 * contour, unused here). Buffers are allocated once; [run] is allocation free.
 */
class BasicPitchModel private constructor(private val interpreter: Interpreter, private val signature: String) : Closeable {
    val frames: Int
    private val input: ByteBuffer
    private val noteBuf: ByteBuffer
    private val onsetBuf: ByteBuffer
    private val contourBuf: ByteBuffer
    private val inputs: Map<String, Any>
    private val outputs: Map<String, Any>
    /** frames x 88, row major. */
    val note: FloatArray
    val onset: FloatArray

    init {
        val inputName = interpreter.getSignatureInputs(signature).first()
        val inTensor = interpreter.getInputTensorFromSignature(inputName, signature)
        require(inTensor.numElements() == AUDIO_SAMPLES) { "Unexpected Basic Pitch input ${inTensor.shape().contentToString()}" }
        val noteTensor = interpreter.getOutputTensorFromSignature("note", signature)
        val onsetTensor = interpreter.getOutputTensorFromSignature("onset", signature)
        val contourTensor = interpreter.getOutputTensorFromSignature("contour", signature)
        val shape = noteTensor.shape()
        frames = shape[shape.size - 2]
        require(shape.last() == KEYS) { "Unexpected Basic Pitch output ${shape.contentToString()}" }
        input = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
        noteBuf = ByteBuffer.allocateDirect(noteTensor.numBytes()).order(ByteOrder.nativeOrder())
        onsetBuf = ByteBuffer.allocateDirect(onsetTensor.numBytes()).order(ByteOrder.nativeOrder())
        contourBuf = ByteBuffer.allocateDirect(contourTensor.numBytes()).order(ByteOrder.nativeOrder())
        inputs = hashMapOf(inputName to input)
        outputs = hashMapOf("note" to noteBuf, "onset" to onsetBuf, "contour" to contourBuf)
        note = FloatArray(frames * KEYS)
        onset = FloatArray(frames * KEYS)
    }

    /** Runs the model on [audio] (exactly [AUDIO_SAMPLES] samples, oldest first) and fills [note]/[onset]. */
    fun run(audio: FloatArray) {
        input.rewind()
        input.asFloatBuffer().put(audio, 0, AUDIO_SAMPLES)
        noteBuf.rewind(); onsetBuf.rewind(); contourBuf.rewind()
        interpreter.runSignature(inputs, outputs, signature)
        noteBuf.rewind(); onsetBuf.rewind()
        noteBuf.asFloatBuffer().get(note)
        onsetBuf.asFloatBuffer().get(onset)
    }

    override fun close() = interpreter.close()

    companion object {
        const val SAMPLE_RATE = 22050
        const val FFT_HOP = 256
        const val AUDIO_SAMPLES = SAMPLE_RATE * 2 - FFT_HOP  // 43844
        const val KEYS = 88
        const val ASSET = "models/basic_pitch_nmp.tflite"
        private const val TAG = "BasicPitch"

        /** Loads the bundled model, or returns null (the mic then uses YIN). */
        fun load(context: Context, threads: Int = 2): BasicPitchModel? = try {
            val model = mapAsset(context, ASSET)
            val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
            val keys = interpreter.signatureKeys
            val sig = keys.firstOrNull { it == "serving_default" } ?: keys.firstOrNull()
                ?: error("Basic Pitch model has no signature")
            BasicPitchModel(interpreter, sig)
        } catch (t: Throwable) {
            Log.w(TAG, "Basic Pitch unavailable, falling back to YIN: ${t.message}")
            null
        }

        /** Memory-maps the model when it is stored uncompressed, else copies it into a direct buffer. */
        private fun mapAsset(context: Context, name: String): ByteBuffer = try {
            context.assets.openFd(name).use { fd ->
                FileInputStream(fd.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }
        } catch (e: java.io.IOException) {
            val bytes = context.assets.open(name).use { it.readBytes() }
            ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
        }
    }
}
