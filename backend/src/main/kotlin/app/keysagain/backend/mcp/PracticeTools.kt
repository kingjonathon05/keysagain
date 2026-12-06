package app.keysagain.backend.mcp

import app.keysagain.backend.ApiException
import app.keysagain.backend.Secrets
import app.keysagain.backend.sync.Origins
import app.keysagain.backend.sync.RecordStore
import app.keysagain.backend.sync.RecordType
import app.keysagain.backend.sync.SyncService
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.UserProfile
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.SessionRecord
import app.keysagain.model.remote.Stamped
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt

/**
 * The practice data behind the MCP tools. Pure functions over [RecordStore]; every result is a JSON object an
 * assistant can read directly. Inputs that are wrong throw [ApiException] with a message meant for the model.
 */
class PracticeTools(
    private val store: RecordStore,
    private val zone: ZoneId,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
    private fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun parseDate(s: String?): LocalDate = when (val v = s?.trim()?.lowercase()) {
        null, "", "today" -> today()
        "tomorrow" -> today().plusDays(1)
        "yesterday" -> today().minusDays(1)
        else -> try {
            LocalDate.parse(v)
        } catch (_: DateTimeParseException) {
            bad("date must be YYYY-MM-DD, 'today' or 'tomorrow' (got '$s')")
        }
    }

    private fun sessions(): List<SessionRecord> = store.all(RecordType.SESSION, SessionRecord.serializer()).map { it.stamped.value }

    fun practiceSummary(days: Int): JsonObject {
        if (days !in 1..365) bad("days must be between 1 and 365")
        val today = today()
        val from = today.minusDays(days - 1L)
        val all = sessions()
        val inRange = all.filter { !dateOf(it.session.startEpochMs).isBefore(from) }.sortedByDescending { it.session.startEpochMs }
        val minutesByDay = inRange.groupBy { dateOf(it.session.startEpochMs) }.mapValues { (_, l) -> l.sumOf { it.session.durationMs } / 60_000.0 }
        val scored = inRange.mapNotNull { it.session.overallScore }
        val practicedDays = all.map { dateOf(it.session.startEpochMs) }.toSet()
        var streak = 0
        var d = if (today in practicedDays) today else today.minusDays(1)
        while (d in practicedDays) { streak++; d = d.minusDays(1) }
        return buildJsonObject {
            put("from", from.toString()); put("to", today.toString()); put("days", days)
            put("sessions", inRange.size)
            put("totalMinutes", round1(inRange.sumOf { it.session.durationMs } / 60_000.0))
            put("activeDays", minutesByDay.size)
            put("currentStreakDays", streak)
            scored.takeIf { it.isNotEmpty() }?.let { put("averageScore", round1(it.average())) }
            putJsonArray("perDay") {
                var day = from
                while (!day.isAfter(today)) {
                    addJsonObject { put("date", day.toString()); put("minutes", round1(minutesByDay[day] ?: 0.0)) }
                    day = day.plusDays(1)
                }
            }
            putJsonObject("byMode") {
                inRange.groupBy { it.session.mode }.forEach { (mode, l) ->
                    putJsonObject(mode.name) { put("sessions", l.size); put("minutes", round1(l.sumOf { it.session.durationMs } / 60_000.0)) }
                }
            }
            putJsonArray("pieces") {
                inRange.filter { it.session.pieceId != null }.groupBy { it.session.pieceId!! }.forEach { (pid, l) ->
                    addJsonObject {
                        put("pieceId", pid)
                        l.firstNotNullOfOrNull { it.pieceTitle }?.let { put("title", it) }
                        put("sessions", l.size)
                        l.mapNotNull { it.session.overallScore }.takeIf { it.isNotEmpty() }?.let { put("averageScore", round1(it.average())) }
                        l.firstOrNull()?.session?.overallScore?.let { put("latestScore", round1(it)) }
                        val weak = l.flatMap { it.session.summary?.weakMeasures.orEmpty() }.groupingBy { it }.eachCount()
                            .entries.sortedByDescending { it.value }.take(5).map { it.key + 1 }
                        if (weak.isNotEmpty()) put("weakBars", JsonArray(weak.map(::JsonPrimitive)))
                    }
                }
            }
            putJsonArray("recentSessions") { inRange.take(10).forEach { add(brief(it)) } }
        }
    }

    fun sessionDetails(id: String): JsonObject {
        val r = store.get(RecordType.SESSION, id, SessionRecord.serializer())?.stamped?.value ?: notFound("No session with id '$id'")
        val s = r.session
        return buildJsonObject {
            put("id", s.id)
            put("start", Instant.ofEpochMilli(s.startEpochMs).atZone(zone).toOffsetDateTime().toString())
            put("minutes", round1(s.durationMs / 60_000.0))
            put("mode", s.mode.name)
            s.pieceId?.let { put("pieceId", it) }; r.pieceTitle?.let { put("pieceTitle", it) }
            s.lessonId?.let { put("lessonId", it) }; r.lessonTitle?.let { put("lessonTitle", it) }
            s.exerciseId?.let { put("exerciseId", it) }
            s.overallScore?.let { put("overallScore", round1(it)) }
            r.note?.let { put("note", it) }
            s.summary?.let { m ->
                putJsonObject("summary") {
                    put("notesExpected", m.notesExpected); put("notesCorrect", m.notesCorrect)
                    put("wrongNotes", m.wrongNotes); put("missedNotes", m.missedNotes); put("extraNotes", m.extraNotes)
                    put("accuracyPercent", round1(m.accuracy * 100)); put("timingScorePercent", round1(m.timingScore * 100))
                    put("dynamicsScorePercent", round1(m.dynamicsScore * 100))
                    put("meanTimingErrorMs", round1(m.meanTimingErrorMs)); put("timingStdDevMs", round1(m.timingStdDevMs))
                    put("tempoPercent", m.tempoPercent); put("hands", m.hands.name)
                    put("weakBars", JsonArray(m.weakMeasures.map { JsonPrimitive(it + 1) }))
                    put("timingTendency", when {
                        m.meanTimingErrorMs < -25 -> "rushing (early on average)"
                        m.meanTimingErrorMs > 25 -> "dragging (late on average)"
                        else -> "on time on average"
                    })
                }
            }
        }
    }

    fun skillRadar(): JsonObject {
        val history = store.all(RecordType.SKILL, SkillSnapshot.serializer()).map { it.stamped.value }.sortedBy { it.epochDay }
        val profile = store.get(RecordType.PROFILE, SyncService.PROFILE_ID, UserProfile.serializer())?.stamped?.value
        val latest = history.lastOrNull()
        val monthAgo = latest?.let { l -> history.lastOrNull { it.epochDay <= l.epochDay - 28 } ?: history.firstOrNull()?.takeIf { it !== l } }
        val scores = latest?.scores ?: profile?.skills.orEmpty()
        return buildJsonObject {
            profile?.let { put("stage", it.stage.name); put("dailyMinutesGoal", it.dailyMinutes); put("placementDone", it.placementDone) }
            latest?.let { put("asOf", LocalDate.ofEpochDay(it.epochDay).toString()) }
            if (scores.isEmpty()) put("message", "No skill data synced yet. Practise with the app and let it sync.")
            putJsonObject("axes") {
                SkillAxis.entries.forEach { axis ->
                    val v = scores[axis] ?: return@forEach
                    putJsonObject(axis.name) {
                        put("score", round1(v))
                        monthAgo?.scores?.get(axis)?.let { put("changeSince${LocalDate.ofEpochDay(monthAgo.epochDay)}", round1(v - it)) }
                    }
                }
            }
            scores.minByOrNull { it.value }?.let { put("weakestAxis", it.key.name) }
            scores.maxByOrNull { it.value }?.let { put("strongestAxis", it.key.name) }
        }
    }

    fun dailyPlan(date: LocalDate): JsonObject {
        val plan = store.get(RecordType.PLAN, date.toEpochDay().toString(), DailyPlan.serializer())?.stamped?.takeUnless { it.deleted }?.value
        return buildJsonObject {
            put("date", date.toString())
            if (plan == null) {
                put("plan", "none")
                put("message", "No plan is set for $date. The app builds one with its local coach when opened, or you can set one with set_daily_plan.")
            } else {
                put("source", plan.source.name)
                plan.note?.let { put("note", it) }
                put("totalMinutes", plan.blocks.sumOf { it.minutes })
                putJsonArray("blocks") {
                    plan.blocks.forEach { b ->
                        addJsonObject { put("kind", b.kind.name); put("minutes", b.minutes); put("title", b.title); b.ref?.let { put("ref", it) }; put("done", b.done) }
                    }
                }
            }
        }
    }

    fun setDailyPlan(date: LocalDate, blocks: JsonArray, note: String?, clientName: String): JsonObject {
        if (blocks.isEmpty() || blocks.size > 12) bad("blocks must have 1 to 12 entries")
        val parsed = blocks.mapIndexed { i, el ->
            val o = el as? JsonObject ?: bad("blocks[$i] must be an object")
            val kindName = o["kind"]?.jsonPrimitive?.contentOrNull?.uppercase()?.replace('-', '_')?.replace(' ', '_') ?: bad("blocks[$i].kind is required")
            val kind = PlanBlockKind.entries.find { it.name == kindName } ?: bad("blocks[$i].kind must be one of ${PlanBlockKind.entries.joinToString()}")
            val minutes = o["minutes"]?.jsonPrimitive?.intOrNull ?: bad("blocks[$i].minutes must be a whole number")
            if (minutes !in 1..180) bad("blocks[$i].minutes must be 1..180")
            val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: bad("blocks[$i].title is required")
            PlanBlock(kind, minutes, title.take(200), o["ref"]?.jsonPrimitive?.contentOrNull)
        }
        val source = sourceFor(clientName)
        val plan = DailyPlan(date.toEpochDay(), parsed, note?.take(2000), source)
        store.put(RecordType.PLAN, plan.epochDay.toString(), Stamped(plan, clock()), DailyPlan.serializer(), Origins.mcp(clientName))
        return buildJsonObject {
            put("saved", true); put("date", date.toString()); put("source", source.name)
            put("totalMinutes", parsed.sumOf { it.minutes })
            put("message", "Plan saved. The phone picks it up on its next sync.")
        }
    }

    fun addSong(title: String, artist: String, spotifyTrackId: String?, clientName: String): JsonObject {
        val t = title.trim().take(200).ifEmpty { bad("title is required") }
        val a = artist.trim().take(200).ifEmpty { bad("artist is required") }
        val id = spotifyTrackId?.trim()?.removePrefix("spotify:track:")?.takeIf { it.isNotEmpty() }
            ?.also { if (!it.matches(Regex("[A-Za-z0-9]{10,40}"))) bad("spotify_track_id looks wrong: '$it'") }
            ?: ("manual:" + Secrets.sha256("${t.lowercase()}|${a.lowercase()}").take(16))
        val song = Song(id, t, a, WishlistStatus.WANT)
        val added = store.putIfAbsent(RecordType.SONG, id, Stamped(song, clock()), Song.serializer(), Origins.mcp(clientName))
        return buildJsonObject {
            put("added", added); put("songId", id); put("title", t); put("artist", a)
            put("message", if (added) "Added to the wishlist. The phone picks it up on its next sync." else "That song is already on the wishlist.")
        }
    }

    fun repertoireDue(): JsonObject {
        val today = today().toEpochDay()
        val due = store.all(RecordType.REVIEW, ReviewItem.serializer()).map { it.stamped.value }
            .filter { it.dueEpochDay <= today }.sortedBy { it.dueEpochDay }
        return buildJsonObject {
            put("date", today().toString())
            put("dueCount", due.size)
            putJsonArray("items") {
                due.forEach { r ->
                    addJsonObject {
                        put("id", r.id); put("kind", r.kind.name); put("title", r.title); put("refId", r.refId)
                        put("due", LocalDate.ofEpochDay(r.dueEpochDay).toString()); put("daysOverdue", today - r.dueEpochDay)
                        put("repetitions", r.repetitions); put("intervalDays", round1(r.intervalDays))
                    }
                }
            }
        }
    }

    fun logPractice(minutes: Int, note: String?, clientName: String): JsonObject {
        if (minutes !in 1..600) bad("minutes must be 1..600")
        val now = clock()
        val id = "log-" + Secrets.token(9)
        val session = Session(id, now - minutes * 60_000L, minutes * 60_000L, SessionMode.FREE_PLAY)
        val origin = Origins.mcp(clientName)
        val cleanNote = note?.trim()?.take(2000)?.takeIf { it.isNotEmpty() }
        store.put(RecordType.SESSION, id, Stamped(SessionRecord(session, note = cleanNote), now), SessionRecord.serializer(), origin)
        val msg = CoachMessage(
            "msg-" + Secrets.token(9), now, CoachMessageKind.FEEDBACK,
            "Logged $minutes min of practice by chat" + (cleanNote?.let { ": $it" } ?: "."), sourceFor(clientName), listOf(id),
        )
        store.put(RecordType.MESSAGE, msg.id, Stamped(msg, now), CoachMessage.serializer(), origin)
        val todayMinutes = sessions().filter { dateOf(it.session.startEpochMs) == today() }.sumOf { it.session.durationMs } / 60_000.0
        return buildJsonObject {
            put("logged", true); put("sessionId", id); put("minutes", minutes)
            put("minutesToday", round1(todayMinutes))
        }
    }

    private fun brief(r: SessionRecord) = buildJsonObject {
        put("id", r.session.id)
        put("start", Instant.ofEpochMilli(r.session.startEpochMs).atZone(zone).toLocalDateTime().toString())
        put("minutes", round1(r.session.durationMs / 60_000.0))
        put("mode", r.session.mode.name)
        (r.pieceTitle ?: r.lessonTitle)?.let { put("what", it) }
        r.session.overallScore?.let { put("score", round1(it)) }
        r.note?.let { put("note", it) }
    }

    companion object {
        fun sourceFor(clientName: String): CoachSource = if (clientName.contains("hermes", ignoreCase = true)) CoachSource.HERMES else CoachSource.CLAUDE_APP
        private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
        private fun bad(msg: String): Nothing = throw ApiException(HttpStatusCode.BadRequest, "bad_request", msg)
        private fun notFound(msg: String): Nothing = throw ApiException(HttpStatusCode.NotFound, "not_found", msg)
    }
}

internal fun JsonObject.str(key: String): String? = this[key]?.let { (it as? JsonPrimitive)?.contentOrNull }
internal fun JsonObject.int(key: String): Int? = this[key]?.let { (it as? JsonPrimitive)?.let { p -> p.intOrNull ?: p.contentOrNull?.toIntOrNull() } }
internal fun JsonObject.obj(key: String): JsonObject? = this[key]?.let { runCatching { it.jsonObject }.getOrNull() }
