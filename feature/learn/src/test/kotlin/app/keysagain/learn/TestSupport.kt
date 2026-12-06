package app.keysagain.learn

import app.keysagain.learn.common.LearnClock
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.RecordingWriter
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoringEngine
import app.keysagain.model.Synth
import app.keysagain.model.midi.SmfFile
import app.keysagain.testing.FakeCoachService
import app.keysagain.testing.FakeKeyboard
import app.keysagain.testing.FakeNoteOutput
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.FakeProfileRepository
import app.keysagain.testing.FakeReviewRepository
import app.keysagain.testing.FakeSessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher

/** Clock driven by the coroutine test scheduler's virtual time. */
class SchedulerClock(private val scheduler: TestCoroutineScheduler, private val epochDay: Long = 20_000) : LearnClock {
    override fun nanoTime() = scheduler.currentTime * 1_000_000L
    override fun epochMs() = epochDay * 86_400_000L + 12 * 3_600_000L + scheduler.currentTime
    override fun epochDay() = epochDay
}

class FakeSynth : Synth {
    val log = mutableListOf<String>()
    var metronomeSettings: MetronomeSettings? = null
    override fun noteOn(note: Int, velocity: Int, channel: Int) { log += "on $note" }
    override fun noteOff(note: Int, channel: Int) { log += "off $note" }
    override fun allNotesOff() { log += "all off" }
    override fun setProgram(program: Int, channel: Int) { log += "pc $program" }
    override fun metronome(settings: MetronomeSettings?) { metronomeSettings = settings; log += "metronome ${settings?.bpm}" }
    override val outputLatencyMs = MutableStateFlow(10.0)
}

class FakeRecordingWriter : RecordingWriter {
    val files = mutableMapOf<String, SmfFile>()
    override suspend fun write(sessionId: String, smf: SmfFile): String { files["/rec/$sessionId.mid"] = smf; return "/rec/$sessionId.mid" }
    override suspend fun read(path: String): SmfFile? = files[path]
}

class TestEnv(scheduler: TestCoroutineScheduler, dispatcher: TestDispatcher, pieces: List<Pair<Piece, Score>> = emptyList(),
              scoring: ScoringEngine? = null, curriculum: Curriculum? = null, exercises: ExerciseGenerator? = null, withSynth: Boolean = true) {
    val keyboard = FakeKeyboard { scheduler.currentTime * 1_000_000L }
    val output = FakeNoteOutput()
    val synth = if (withSynth) FakeSynth() else null
    val sessions = FakeSessionRepository()
    val profiles = FakeProfileRepository()
    val reviews = FakeReviewRepository()
    val library = FakePieceLibrary(pieces)
    val coach = FakeCoachService()
    val clock = SchedulerClock(scheduler)
    val recordings = FakeRecordingWriter()
    val services = LearnServices(keyboard, output, synth, scoring, null, curriculum, exercises, library, sessions, profiles, reviews, coach, clock, recordings, dispatcher)
}
