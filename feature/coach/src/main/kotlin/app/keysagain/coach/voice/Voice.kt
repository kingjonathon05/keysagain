package app.keysagain.coach.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Per-device voice toggles for the coach chat (a convenience, so plain SharedPreferences). */
@Singleton
class VoicePrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("coach_voice", Context.MODE_PRIVATE)
    private val _micEnabled = MutableStateFlow(prefs.getBoolean(KEY_MIC, false))
    private val _speakEnabled = MutableStateFlow(prefs.getBoolean(KEY_SPEAK, false))
    val micEnabled: StateFlow<Boolean> = _micEnabled.asStateFlow()
    val speakEnabled: StateFlow<Boolean> = _speakEnabled.asStateFlow()

    fun setMic(on: Boolean) { _micEnabled.value = on; prefs.edit().putBoolean(KEY_MIC, on).apply() }
    fun setSpeak(on: Boolean) { _speakEnabled.value = on; prefs.edit().putBoolean(KEY_SPEAK, on).apply() }

    private companion object { const val KEY_MIC = "mic"; const val KEY_SPEAK = "speak" }
}

sealed interface ListenState {
    data object Idle : ListenState
    data class Listening(val partial: String = "") : ListenState
    data class Failed(val message: String) : ListenState
}

/**
 * Wraps Android's [SpeechRecognizer] for one-shot dictation. Must be created and used on the main thread;
 * release with [destroy]. Prefers on-device recognition when available (works offline on the S26 Ultra).
 */
class SpeechInput(private val context: Context) {
    val available: Boolean = SpeechRecognizer.isRecognitionAvailable(context)
    private val _state = MutableStateFlow<ListenState>(ListenState.Idle)
    val state: StateFlow<ListenState> = _state.asStateFlow()
    private var recognizer: SpeechRecognizer? = null

    fun start(onFinal: (String) -> Unit) {
        if (!available) { _state.value = ListenState.Failed("Speech recognition isn't available on this device"); return }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { _state.value = ListenState.Listening() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                _state.value = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) ListenState.Idle
                else ListenState.Failed(errorText(error))
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                _state.value = ListenState.Idle
                if (text.isNotEmpty()) onFinal(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotEmpty()) _state.value = ListenState.Listening(text)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        _state.value = ListenState.Listening()
        r.startListening(intent)
    }

    fun stop() { recognizer?.stopListening() }

    fun cancel() { recognizer?.cancel(); _state.value = ListenState.Idle }

    fun destroy() { recognizer?.destroy(); recognizer = null }

    private fun errorText(error: Int) = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed for voice input"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice input needs a connection on this device"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech recogniser is busy — try again"
        SpeechRecognizer.ERROR_AUDIO -> "Couldn't record audio"
        else -> "Voice input stopped (error $error)"
    }
}

/** Text-to-speech for coach replies. Initialises asynchronously; text spoken before it's ready is queued. */
class CoachSpeaker(context: Context) : TextToSpeech.OnInitListener {
    private var ready = false
    private var pending: String? = null
    private val tts = TextToSpeech(context.applicationContext, this)

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            tts.language = Locale.getDefault()
            pending?.let { speak(it) }
            pending = null
        }
    }

    fun speak(text: String) {
        val clean = forSpeech(text)
        if (clean.isEmpty()) return
        if (!ready) { pending = clean; return }
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "coach-${clean.hashCode()}")
    }

    fun stop() { pending = null; if (ready) tts.stop() }

    fun shutdown() { tts.stop(); tts.shutdown() }

    companion object {
        /** Drops bullets, symbols and parenthetical asides that read badly aloud. */
        fun forSpeech(text: String): String = text
            .replace("•", "")
            .replace("–", " to ")
            .replace("♩=", "metronome ")
            .replace(Regex("(\\d+)\\s?ms\\b"), "$1 milliseconds")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

@Composable
fun rememberSpeechInput(): SpeechInput {
    val context = LocalContext.current
    val input = remember(context) { SpeechInput(context) }
    DisposableEffect(input) { onDispose { input.destroy() } }
    return input
}

@Composable
fun rememberCoachSpeaker(): CoachSpeaker {
    val context = LocalContext.current
    val speaker = remember(context) { CoachSpeaker(context) }
    DisposableEffect(speaker) { onDispose { speaker.shutdown() } }
    return speaker
}
