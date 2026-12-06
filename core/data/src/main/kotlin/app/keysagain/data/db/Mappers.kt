package app.keysagain.data.db

import app.keysagain.data.progress.DayTotal
import app.keysagain.model.Achievement
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachSource
import app.keysagain.model.ConnectionType
import app.keysagain.model.DailyPlan
import app.keysagain.model.Hand
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.Piece
import app.keysagain.model.Recording
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.Verdict
import app.keysagain.model.WishlistStatus
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** JSON used for every stored blob. Lenient on read so older rows survive model additions. */
val DataJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

private val stringList = ListSerializer(String.serializer())

private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
    name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

// ----- Session / notes -----

fun Session.toEntity(localEpochDay: Long, xp: Int) = SessionEntity(
    id = id, startEpochMs = startEpochMs, durationMs = durationMs, mode = mode.name,
    lessonId = lessonId, pieceId = pieceId, exerciseId = exerciseId, keyboardProfileId = keyboardProfileId,
    overallScore = overallScore,
    summaryJson = summary?.let { DataJson.encodeToString(SessionSummary.serializer(), it) },
    accuracy = summary?.accuracy ?: overallScore?.div(100.0),
    localEpochDay = localEpochDay, xp = xp,
)

fun SessionEntity.toModel() = Session(
    id = id, startEpochMs = startEpochMs, durationMs = durationMs, mode = enumOr(mode, SessionMode.FREE_PLAY),
    lessonId = lessonId, pieceId = pieceId, exerciseId = exerciseId, keyboardProfileId = keyboardProfileId,
    overallScore = overallScore,
    summary = summaryJson?.let { runCatching { DataJson.decodeFromString(SessionSummary.serializer(), it) }.getOrNull() },
)

fun verdictBits(verdicts: Set<Verdict>): Int {
    var bits = 0
    for (v in verdicts) bits = bits or (1 shl v.ordinal)
    return bits
}

private val ALL_VERDICTS = Verdict.entries

fun verdictSet(bits: Int): Set<Verdict> {
    if (bits == 0) return emptySet()
    val out = java.util.EnumSet.noneOf(Verdict::class.java)
    for (v in ALL_VERDICTS) if (bits and (1 shl v.ordinal) != 0) out.add(v)
    return out
}

fun ScoredNote.toEntity(seq: Int) = ScoredNoteEntity(
    sessionId = sessionId, seq = seq, expectedNoteId = expectedNoteId, expectedPitch = expectedPitch,
    playedPitch = playedPitch, timingErrorMs = timingErrorMs, velocity = velocity, expectedVelocity = expectedVelocity,
    durationMs = durationMs, expectedDurationMs = expectedDurationMs, hand = hand?.name, finger = finger,
    measureIndex = measureIndex, verdicts = verdictBits(verdicts), playedAtNanos = playedAtNanos,
)

fun ScoredNoteEntity.toModel() = ScoredNote(
    sessionId = sessionId, expectedNoteId = expectedNoteId, expectedPitch = expectedPitch, playedPitch = playedPitch,
    timingErrorMs = timingErrorMs, velocity = velocity, expectedVelocity = expectedVelocity, durationMs = durationMs,
    expectedDurationMs = expectedDurationMs, hand = hand?.let { enumOr<Hand>(it, Hand.RIGHT) }, finger = finger,
    measureIndex = measureIndex, verdicts = verdictSet(verdicts), playedAtNanos = playedAtNanos,
)

fun RecordingEntity.toModel() = Recording(sessionId, midiPath, audioPath)

fun DayTotalRow.toModel() = DayTotal(epochDay, totalMs, sessions, avgAccuracy, xp)

// ----- Profiles / skills -----

fun KeyboardProfile.toEntity(now: Long) = KeyboardProfileEntity(
    id = id, name = name, connectionType = connectionType.name, lowestNote = lowestNote, highestNote = highestNote,
    latencyOffsetMs = latencyOffsetMs, velocityCurve = velocityCurve.joinToString(","), updatedEpochMs = now,
)

fun KeyboardProfileEntity.toModel() = KeyboardProfile(
    id = id, name = name, connectionType = enumOr(connectionType, ConnectionType.USB_MIDI),
    lowestNote = lowestNote, highestNote = highestNote, latencyOffsetMs = latencyOffsetMs,
    velocityCurve = if (velocityCurve.isBlank()) emptyList() else velocityCurve.split(',').mapNotNull { it.trim().toIntOrNull() },
)

fun SkillSnapshot.toEntity() = SkillSnapshotEntity(
    epochDay = epochDay,
    trebleReading = scores[SkillAxis.TREBLE_READING], bassReading = scores[SkillAxis.BASS_READING],
    rhythm = scores[SkillAxis.RHYTHM], technique = scores[SkillAxis.TECHNIQUE], harmony = scores[SkillAxis.HARMONY],
    ear = scores[SkillAxis.EAR], handIndependence = scores[SkillAxis.HAND_INDEPENDENCE], repertoire = scores[SkillAxis.REPERTOIRE],
)

fun SkillSnapshotEntity.toModel(): SkillSnapshot {
    val m = java.util.EnumMap<SkillAxis, Double>(SkillAxis::class.java)
    trebleReading?.let { m[SkillAxis.TREBLE_READING] = it }
    bassReading?.let { m[SkillAxis.BASS_READING] = it }
    rhythm?.let { m[SkillAxis.RHYTHM] = it }
    technique?.let { m[SkillAxis.TECHNIQUE] = it }
    harmony?.let { m[SkillAxis.HARMONY] = it }
    ear?.let { m[SkillAxis.EAR] = it }
    handIndependence?.let { m[SkillAxis.HAND_INDEPENDENCE] = it }
    repertoire?.let { m[SkillAxis.REPERTOIRE] = it }
    return SkillSnapshot(epochDay, m)
}

fun AchievementEntity.toModel() = Achievement(type, earnedEpochMs)

// ----- Review -----

fun ReviewItem.toEntity(lastReviewedEpochDay: Long?, lastGrade: Int?, createdEpochDay: Long) = ReviewItemEntity(
    id = id, kind = kind.name, refId = refId, title = title, intervalDays = intervalDays, ease = ease,
    dueEpochDay = dueEpochDay, repetitions = repetitions, lastReviewedEpochDay = lastReviewedEpochDay,
    lastGrade = lastGrade, createdEpochDay = createdEpochDay,
)

fun ReviewItemEntity.toModel() = ReviewItem(
    id = id, kind = enumOr(kind, ReviewKind.PIECE), refId = refId, title = title, intervalDays = intervalDays,
    ease = ease, dueEpochDay = dueEpochDay, repetitions = repetitions,
)

// ----- Coach -----

fun CoachMessage.toEntity() = CoachMessageEntity(
    id = id, epochMs = epochMs, kind = kind.name, text = text, source = source.name,
    linkedSessionIds = DataJson.encodeToString(stringList, linkedSessionIds),
)

fun CoachMessageEntity.toModel() = CoachMessage(
    id = id, epochMs = epochMs, kind = enumOr(kind, CoachMessageKind.FEEDBACK), text = text,
    source = enumOr(source, CoachSource.IN_APP),
    linkedSessionIds = runCatching { DataJson.decodeFromString(stringList, linkedSessionIds) }.getOrDefault(emptyList()),
)

fun DailyPlan.toEntity(now: Long) = DailyPlanEntity(epochDay, DataJson.encodeToString(DailyPlan.serializer(), this), source.name, now)

fun DailyPlanEntity.toModel(): DailyPlan? = runCatching { DataJson.decodeFromString(DailyPlan.serializer(), json) }.getOrNull()

// ----- Songs / pieces -----

fun Song.toEntity(addedEpochMs: Long) = SongEntity(
    spotifyTrackId = spotifyTrackId, title = title, artist = artist, wishlistStatus = wishlistStatus.name,
    linkedPieceId = linkedPieceId, albumArtUrl = albumArtUrl, addedEpochMs = addedEpochMs,
)

fun SongEntity.toModel() = Song(
    spotifyTrackId = spotifyTrackId, title = title, artist = artist,
    wishlistStatus = enumOr(wishlistStatus, WishlistStatus.WANT), linkedPieceId = linkedPieceId, albumArtUrl = albumArtUrl,
)

fun Piece.toEntity(now: Long) = UserPieceEntity(
    id = id, title = title, composer = composer, amebGrade = amebGrade, difficulty = difficulty,
    arrangementLevel = arrangementLevel.name, source = source.name, fileUri = fileUri, parentPieceId = parentPieceId,
    tags = DataJson.encodeToString(stringList, tags), updatedEpochMs = now,
)

fun UserPieceEntity.toModel() = Piece(
    id = id, title = title, composer = composer, amebGrade = amebGrade, difficulty = difficulty,
    arrangementLevel = enumOr(arrangementLevel, ArrangementLevel.FULL), source = enumOr(source, ScoreSource.MUSICXML),
    fileUri = fileUri, parentPieceId = parentPieceId,
    tags = runCatching { DataJson.decodeFromString(stringList, tags) }.getOrDefault(emptyList()),
)

fun Score.toJson(): String = DataJson.encodeToString(Score.serializer(), this)
fun scoreFromJson(json: String): Score? = runCatching { DataJson.decodeFromString(Score.serializer(), json) }.getOrNull()
