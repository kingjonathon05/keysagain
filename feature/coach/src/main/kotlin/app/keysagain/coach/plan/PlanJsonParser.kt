package app.keysagain.coach.plan

import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

/** What a plan from Claude must satisfy. */
data class PlanValidation(
    val epochDay: Long,
    val targetMinutes: Int,
    /** Lesson, piece and review ids the plan may reference; anything else is dropped. */
    val knownRefs: Set<String>,
    /** Exercise generators available (null = accept the standard set). */
    val generators: Set<String>?,
)

sealed interface PlanParseResult {
    data class Ok(val plan: DailyPlan, val repairs: List<String>) : PlanParseResult
    data class Invalid(val reason: String) : PlanParseResult
}

/**
 * Turns Claude's reply into a [DailyPlan]: extracts the JSON object from any surrounding prose or code
 * fences, repairs common damage (trailing commas, smart quotes, truncation), maps loose field values
 * ("warm-up", "3 min"), checks every reference, and rescales minutes to the player's daily target.
 */
object PlanJsonParser {

    @OptIn(ExperimentalSerializationApi::class)
    private val lenient = Json {
        isLenient = true
        ignoreUnknownKeys = true
        allowTrailingComma = true
        allowComments = true
    }

    val STANDARD_GENERATORS = setOf("scale", "arpeggio", "sightread", "fivefinger", "chord-progression")

    fun parse(raw: String, v: PlanValidation, source: CoachSource = CoachSource.IN_APP): PlanParseResult {
        val element = parseElement(raw) ?: return PlanParseResult.Invalid("the reply did not contain a JSON object")
        val repairs = ArrayList<String>()
        val root = element as? JsonObject
        val blocksEl: JsonElement? = when {
            element is JsonArray -> element
            root == null -> null
            root["blocks"] != null -> root["blocks"]
            root["plan"] is JsonObject -> (root["plan"] as JsonObject)["blocks"]
            root["plan"] is JsonArray -> root["plan"]
            else -> null
        }
        val array = blocksEl as? JsonArray ?: return PlanParseResult.Invalid("missing \"blocks\" array")
        if (array.isEmpty()) return PlanParseResult.Invalid("\"blocks\" is empty")

        val blocks = ArrayList<PlanBlock>(array.size)
        var unknownKinds = 0
        for ((i, el) in array.withIndex()) {
            val o = el as? JsonObject ?: run { repairs += "block $i is not an object"; null } ?: continue
            val kind = kindOf(o.str("kind") ?: o.str("type") ?: o.str("block"))
            if (kind == null) { unknownKinds++; repairs += "block $i has unknown kind"; continue }
            var minutes = minutesOf(o["minutes"] ?: o["min"] ?: o["duration"])
            if (minutes == null || minutes <= 0) { minutes = DEFAULT_MINUTES[kind] ?: 3; repairs += "block $i minutes defaulted" }
            minutes = minutes.coerceAtMost(60)
            var title = (o.str("title") ?: o.str("name") ?: o.str("description"))?.trim().orEmpty()
            if (title.isEmpty()) { title = DEFAULT_TITLES.getValue(kind); repairs += "block $i title defaulted" }
            if (title.length > 140) title = title.take(137).trimEnd() + "…"
            val ref = refOf(o, v, i, repairs)
            blocks += PlanBlock(kind, minutes, title, ref)
        }
        if (unknownKinds * 2 > array.size) return PlanParseResult.Invalid("most blocks have an unknown \"kind\" (use one of ${PlanBlockKind.entries.joinToString()})")
        if (blocks.isEmpty()) return PlanParseResult.Invalid("no usable blocks")
        if (blocks.size > 10) return PlanParseResult.Invalid("too many blocks (${blocks.size}); use 4–7")

        val total = blocks.sumOf { it.minutes }
        val target = v.targetMinutes.coerceAtLeast(5)
        val finalBlocks = if (abs(total - target) > maxOf(2, target / 5)) {
            repairs += "minutes rescaled from $total to $target"
            val mins = LocalPlanner.allocate(target, blocks.map { it.minutes.toDouble() }, minEach = 1)
            blocks.mapIndexedNotNull { i, b -> if (mins[i] <= 0) null else b.copy(minutes = mins[i]) }
        } else blocks

        val note = root?.str("note")?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.length > 500) it.take(497).trimEnd() + "…" else it }
        return PlanParseResult.Ok(DailyPlan(v.epochDay, finalBlocks, note, source), repairs)
    }

    private fun refOf(o: JsonObject, v: PlanValidation, i: Int, repairs: MutableList<String>): String? {
        (o["exercise"] as? JsonObject)?.let { ex ->
            val gen = ex.str("generator") ?: ex.str("type")
            val allowed = v.generators ?: STANDARD_GENERATORS
            if (gen != null && gen in allowed) {
                val params = (ex["params"] as? JsonObject)?.mapNotNull { (k, value) ->
                    (value as? JsonPrimitive)?.contentOrNull?.let { k to it }
                }?.toMap().orEmpty()
                return PlanRefs.exercise(ExerciseSpec("plan-${v.epochDay}-$i", gen, params, seed = v.epochDay * 31 + i))
            }
            repairs += "block $i exercise generator \"$gen\" not available"
        }
        val ref = o.str("ref")?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        if (ref in v.knownRefs) return ref
        repairs += "block $i unknown ref dropped"
        return null
    }

    // ------------------------------------------------------------------ JSON extraction and repair

    internal fun parseElement(raw: String): JsonElement? {
        val candidate = extractJson(raw) ?: return null
        tryParse(candidate)?.let { return it }
        val repaired = repair(candidate)
        tryParse(repaired)?.let { return it }
        return tryParse(repair(candidate.replace('“', '"').replace('”', '"')))
    }

    private fun tryParse(s: String): JsonElement? = runCatching { lenient.parseToJsonElement(s) }.getOrNull()?.takeIf { it !is JsonPrimitive && it != JsonNull }

    /**
     * The first top-level JSON object or array in [raw] (string-aware brace matching). A truncated value is
     * returned as-is from its opening brace so [repair] can close it.
     */
    internal fun extractJson(raw: String): String? {
        val text = raw.replace("```json", "```").replace("```JSON", "```")
        val start = text.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> { depth--; if (depth == 0) return text.substring(start, i + 1) }
            }
        }
        return text.substring(start).substringBeforeLast("```").trimEnd()
    }

    /** Removes trailing commas and closes an unterminated string and any open objects/arrays. */
    internal fun repair(json: String): String {
        val out = StringBuilder(json.length + 8)
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (c in json) {
            if (inString) {
                out.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> { inString = true; out.append(c) }
                '{' -> { stack.addLast('}'); out.append(c) }
                '[' -> { stack.addLast(']'); out.append(c) }
                '}', ']' -> {
                    trimTrailingComma(out)
                    if (stack.isNotEmpty()) stack.removeLast()
                    out.append(c)
                }
                else -> out.append(c)
            }
        }
        if (inString) out.append('"')
        // A truncated reply often ends mid-pair: drop a dangling key or separator before closing.
        while (stack.isNotEmpty()) {
            val closer = stack.removeLast()
            trimDangling(out, inObject = closer == '}')
            out.append(closer)
        }
        return out.toString()
    }

    private fun trimTrailingComma(sb: StringBuilder) {
        var i = sb.length - 1
        while (i >= 0 && sb[i].isWhitespace()) i--
        if (i >= 0 && sb[i] == ',') sb.setLength(i)
    }

    private fun trimDangling(sb: StringBuilder, inObject: Boolean) {
        while (true) {
            var i = sb.length - 1
            while (i >= 0 && sb[i].isWhitespace()) i--
            if (i < 0) return
            when (sb[i]) {
                ',' -> sb.setLength(i)
                ':' -> {
                    // remove `"key":`
                    sb.setLength(i)
                    val q2 = sb.lastIndexOf("\"")
                    val q1 = if (q2 > 0) sb.lastIndexOf("\"", q2 - 1) else -1
                    if (q1 >= 0) sb.setLength(q1)
                }
                '"' -> {
                    // In an object, a string directly after `{` or `,` is a key with no value: drop it.
                    if (!inObject) return
                    val q1 = sb.lastIndexOf("\"", i - 1)
                    if (q1 < 0) return
                    var j = q1 - 1
                    while (j >= 0 && sb[j].isWhitespace()) j--
                    if (j >= 0 && (sb[j] == ',' || sb[j] == '{')) sb.setLength(q1) else return
                }
                else -> return
            }
        }
    }

    // ------------------------------------------------------------------ loose values

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun minutesOf(el: JsonElement?): Int? {
        val p = el as? JsonPrimitive ?: return null
        p.contentOrNull?.toDoubleOrNull()?.let { return Math.round(it).toInt() }
        return p.contentOrNull?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }
    }

    internal fun kindOf(raw: String?): PlanBlockKind? {
        val k = raw?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
        PlanBlockKind.entries.firstOrNull { it.name == k }?.let { return it }
        return when (k) {
            "WARMUP", "WARM", "WARM_UPS", "WARMING_UP" -> PlanBlockKind.WARM_UP
            "SCALES", "SCALE", "ARPEGGIO", "ARPEGGIOS", "CHORDS", "DRILL", "TECHNIQUE_DRILL" -> PlanBlockKind.TECHNIQUE
            "SIGHT_READING", "SIGHTREADING", "SIGHT_READ", "NOTE_READING" -> PlanBlockKind.READING
            "REPERTOIRE", "SONG", "PIECE_PRACTICE", "PIECES" -> PlanBlockKind.PIECE
            "SPACED_REPETITION", "REVISION", "REVISIT" -> PlanBlockKind.REVIEW
            "EAR_TRAINING", "LISTENING" -> PlanBlockKind.EAR
            "FREE_PLAY", "IMPROV", "IMPROVISATION", "CREATIVE" -> PlanBlockKind.FREE
            "MUSIC_THEORY" -> PlanBlockKind.THEORY
            else -> null
        }
    }

    private val DEFAULT_MINUTES = mapOf(
        PlanBlockKind.WARM_UP to 2, PlanBlockKind.TECHNIQUE to 3, PlanBlockKind.READING to 3,
        PlanBlockKind.PIECE to 5, PlanBlockKind.REVIEW to 2, PlanBlockKind.THEORY to 3, PlanBlockKind.EAR to 3, PlanBlockKind.FREE to 3,
    )
    private val DEFAULT_TITLES = mapOf(
        PlanBlockKind.WARM_UP to "Warm-up", PlanBlockKind.TECHNIQUE to "Technique", PlanBlockKind.READING to "Sight-reading",
        PlanBlockKind.PIECE to "Current piece", PlanBlockKind.REVIEW to "Review", PlanBlockKind.THEORY to "Theory",
        PlanBlockKind.EAR to "Ear training", PlanBlockKind.FREE to "Free play",
    )
}
