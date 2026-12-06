package app.keysagain.importer.audio

import android.content.Context
import android.util.Log
import app.keysagain.importer.audio.BasicPitchNotes.ANNOT_N_FRAMES
import app.keysagain.importer.audio.BasicPitchNotes.AUDIO_N_SAMPLES
import app.keysagain.importer.audio.BasicPitchNotes.KEPT_PER_WINDOW
import app.keysagain.importer.audio.BasicPitchNotes.N_OVERLAPPING_FRAMES
import app.keysagain.importer.audio.BasicPitchNotes.N_PITCHES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.coroutines.coroutineContext

/**
 * Spotify Basic Pitch (Apache 2.0) on LiteRT. The model (`nmp.tflite`, ~200 KB) is looked up in
 * `filesDir/models/basic_pitch/nmp.tflite`, then the assets in [ASSET_PATHS]: the copy :core:midi bundles for
 * mic chord detection (`models/basic_pitch_nmp.tflite`, the one shipped in the APK), then the optional
 * `basic_pitch/nmp.tflite` from `feature/importer/scripts/fetch_basic_pitch.sh`. When none is present,
 * [isAvailable] is false and callers fall back to [MelodyPitchTracker].
 */
class BasicPitchTranscriber(private val context: Context) : NoteTranscriber {
    override val name = "Basic Pitch"
    override val polyphonic = true

    override val isAvailable: Boolean get() = locateModel() != null

    private fun locateModel(): ModelSource? {
        val file = File(context.filesDir, "models/basic_pitch/$MODEL_FILE")
        if (file.isFile && file.length() > 0) return ModelSource.FromFile(file)
        for (path in ASSET_PATHS) {
            // A compressed asset can't be opened as a file descriptor but still works through a stream copy.
            val found = runCatching { context.assets.openFd(path).use { true } }.getOrElse {
                runCatching { context.assets.open(path).use { true } }.getOrDefault(false)
            }
            if (found) return ModelSource.FromAsset(path)
        }
        return null
    }

    private sealed interface ModelSource {
        data class FromFile(val file: File) : ModelSource
        data class FromAsset(val path: String) : ModelSource
    }

    private fun loadModel(): ByteBuffer {
        return when (val src = locateModel() ?: error("Basic Pitch model not installed")) {
            is ModelSource.FromFile -> FileInputStream(src.file).channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }
            is ModelSource.FromAsset -> try {
                context.assets.openFd(src.path).use { fd ->
                    FileInputStream(fd.fileDescriptor).channel.use { ch ->
                        ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) as MappedByteBuffer
                    }
                }
            } catch (_: Exception) {
                val bytes = context.assets.open(src.path).use { it.readBytes() }
                ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            }
        }
    }

    override suspend fun transcribe(audio: FloatArray, progress: (Float) -> Unit): List<TranscribedNote> = withContext(Dispatchers.Default) {
        val options = Interpreter.Options().setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        Interpreter(loadModel(), options).use { interpreter ->
            val io = ModelIo.resolve(interpreter)
            val windows = BasicPitchNotes.windowCount(audio.size)
            val totalFrames = BasicPitchNotes.outputFrames(audio.size)
            val notes = FloatArray(totalFrames * N_PITCHES)
            val onsets = FloatArray(totalFrames * N_PITCHES)
            val window = FloatArray(AUDIO_N_SAMPLES)
            val input = ByteBuffer.allocateDirect(AUDIO_N_SAMPLES * 4).order(ByteOrder.nativeOrder())
            val noteOut = ByteBuffer.allocateDirect(io.noteElements * 4).order(ByteOrder.nativeOrder())
            val onsetOut = ByteBuffer.allocateDirect(io.onsetElements * 4).order(ByteOrder.nativeOrder())
            val contourOut = io.contourElements.takeIf { it > 0 }?.let { ByteBuffer.allocateDirect(it * 4).order(ByteOrder.nativeOrder()) }
            val noteWin = FloatArray(io.noteElements)
            val onsetWin = FloatArray(io.onsetElements)
            val trim = N_OVERLAPPING_FRAMES / 2
            for (w in 0 until windows) {
                coroutineContext.ensureActive()
                BasicPitchNotes.fillWindow(audio, w, window)
                input.clear(); input.asFloatBuffer().put(window); input.rewind()
                noteOut.clear(); onsetOut.clear(); contourOut?.clear()
                io.run(interpreter, input, noteOut, onsetOut, contourOut)
                noteOut.rewind(); noteOut.asFloatBuffer().get(noteWin)
                onsetOut.rewind(); onsetOut.asFloatBuffer().get(onsetWin)
                val framesInWindow = io.noteElements / N_PITCHES
                for (f in trim until minOf(framesInWindow, ANNOT_N_FRAMES) - trim) {
                    val dst = w * KEPT_PER_WINDOW + (f - trim)
                    if (dst >= totalFrames) break
                    System.arraycopy(noteWin, f * N_PITCHES, notes, dst * N_PITCHES, N_PITCHES)
                    System.arraycopy(onsetWin, f * N_PITCHES, onsets, dst * N_PITCHES, N_PITCHES)
                }
                progress((w + 1f) / windows * 0.9f)
            }
            val result = BasicPitchNotes.toNotes(notes, onsets, totalFrames)
            progress(1f)
            result
        }
    }

    /** Works out which output is which: by signature names when the model has them, else by shape/order. */
    private class ModelIo(
        private val signature: String?,
        private val inputName: String?,
        private val noteName: String?,
        private val onsetName: String?,
        private val contourName: String?,
        private val noteIndex: Int,
        private val onsetIndex: Int,
        private val contourIndex: Int,
        val noteElements: Int,
        val onsetElements: Int,
        val contourElements: Int,
    ) {
        fun run(interpreter: Interpreter, input: ByteBuffer, note: ByteBuffer, onset: ByteBuffer, contour: ByteBuffer?) {
            if (signature != null && inputName != null && noteName != null && onsetName != null) {
                val outs = HashMap<String, Any>(4)
                outs[noteName] = note; outs[onsetName] = onset
                if (contourName != null && contour != null) outs[contourName] = contour
                interpreter.runSignature(mapOf(inputName to input), outs, signature)
            } else {
                val outs = HashMap<Int, Any>(4)
                outs[noteIndex] = note; outs[onsetIndex] = onset
                if (contourIndex >= 0 && contour != null) outs[contourIndex] = contour
                interpreter.runForMultipleInputsOutputs(arrayOf(input), outs)
            }
        }

        companion object {
            fun resolve(interpreter: Interpreter): ModelIo {
                val keys = runCatching { interpreter.signatureKeys }.getOrDefault(emptyArray())
                if (keys.isNotEmpty()) {
                    val key = keys[0]
                    val ins = interpreter.getSignatureInputs(key)
                    val outs = interpreter.getSignatureOutputs(key)
                    val note = outs.firstOrNull { it.contains("note", true) }
                    val onset = outs.firstOrNull { it.contains("onset", true) }
                    val contour = outs.firstOrNull { it.contains("contour", true) }
                    if (ins.isNotEmpty() && note != null && onset != null) {
                        fun elems(n: String) = interpreter.getOutputTensorFromSignature(n, key).numElements()
                        return ModelIo(key, ins[0], note, onset, contour, -1, -1, -1, elems(note), elems(onset), contour?.let { elems(it) } ?: 0)
                    }
                }
                // No usable signature: the 264-bin output is the contour, the two 88-bin outputs are note then onset
                // (alphabetical, which is how the Keras output dict is flattened).
                val count = interpreter.outputTensorCount
                val shapes = (0 until count).map { interpreter.getOutputTensor(it) }
                val contourIdx = shapes.indexOfFirst { it.shape().lastOrNull() == 264 }
                val pitchIdx = shapes.indices.filter { shapes[it].shape().lastOrNull() == N_PITCHES }
                require(pitchIdx.size >= 2) { "Unexpected Basic Pitch model outputs: ${shapes.map { it.shape().contentToString() }}" }
                Log.w(TAG, "Basic Pitch model has no signature; assuming output order note=${pitchIdx[0]}, onset=${pitchIdx[1]}")
                return ModelIo(
                    null, null, null, null, null, pitchIdx[0], pitchIdx[1], contourIdx,
                    shapes[pitchIdx[0]].numElements(), shapes[pitchIdx[1]].numElements(),
                    if (contourIdx >= 0) shapes[contourIdx].numElements() else 0,
                )
            }
        }
    }

    companion object {
        const val MODEL_FILE = "nmp.tflite"
        /** Bundled by :core:midi (same official ICASSP 2022 model), then the optional importer copy. */
        val ASSET_PATHS = listOf("models/basic_pitch_nmp.tflite", "basic_pitch/$MODEL_FILE")
        private const val TAG = "BasicPitch"
    }
}
