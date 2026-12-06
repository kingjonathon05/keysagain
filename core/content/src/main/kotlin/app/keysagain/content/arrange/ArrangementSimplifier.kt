package app.keysagain.content.arrange

import app.keysagain.content.score.MusicXmlWriter
import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.MusicKey
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import kotlin.math.roundToInt

/**
 * The arrangement simplifier: makes EASY / MEDIUM / FULL versions of any [Score] (imports, songs, built-ins).
 *
 * - FULL: the original (re-identified), hands split when the source has everything in one hand.
 * - MEDIUM: chords thinned to two notes per hand (melody + one harmony note on top, bass + one note below),
 *   octave doublings removed, extreme bass notes brought up an octave, ties merged.
 * - EASY: right-hand melody only (top line, folded into G3–C6) over left-hand roots, one per half bar
 *   (one per bar in triple and compound time), folded into F2–B3; when the source has no left hand but
 *   has chord symbols, the roots come from the symbols.
 *
 * Fingering is cleared on changed notes so the fingering generator can re-finger the new texture.
 */
object ArrangementSimplifier {
    fun simplify(score: Score, level: ArrangementLevel): Score {
        val merged = mergeTies(splitHandsIfNeeded(score))
        val notes = when (level) {
            ArrangementLevel.FULL -> merged.notes
            ArrangementLevel.MEDIUM -> medium(merged)
            ArrangementLevel.EASY -> easy(merged)
        }
        val suffix = level.name.lowercase()
        val titleSuffix = when (level) { ArrangementLevel.EASY -> " (easy)"; ArrangementLevel.MEDIUM -> " (medium)"; ArrangementLevel.FULL -> "" }
        val rebuilt = renumber(merged, notes).copy(
            id = "${score.id}@$suffix",
            title = score.title + titleSuffix,
            musicXml = null,
        )
        return rebuilt.copy(musicXml = MusicXmlWriter.write(rebuilt))
    }

    /** Builds the arranged [Piece] (linked to its parent) together with its Score. */
    fun arrange(piece: Piece, score: Score, level: ArrangementLevel): Pair<Piece, Score> {
        val s = simplify(score, level).let { it.copy(id = "${piece.id}@${level.name.lowercase()}") }
        val gradeDrop = when (level) { ArrangementLevel.EASY -> 2.0; ArrangementLevel.MEDIUM -> 1.0; ArrangementLevel.FULL -> 0.0 }
        val p = piece.copy(
            id = s.id,
            title = s.title,
            amebGrade = piece.amebGrade?.let { (it - gradeDrop).coerceAtLeast(0.0) },
            difficulty = estimateDifficulty(s),
            arrangementLevel = level,
            parentPieceId = piece.id,
            fileUri = null,
            tags = (piece.tags + "arrangement").distinct(),
        )
        return p to s
    }

    /** When everything sits in one hand across a wide range, moves the lower notes to the left hand (top note of each chord stays right). */
    fun splitHandsIfNeeded(score: Score, splitPoint: Int = 60): Score {
        if (score.notes.isEmpty()) return score
        val hands = score.notes.map { it.hand }.toSet()
        if (hands.size > 1) return score
        val range = score.notes.maxOf { it.pitch } - score.notes.minOf { it.pitch }
        if (range <= 19) return score
        val tops = score.notes.groupBy { it.startTick }.mapValues { (_, g) -> g.maxOf { it.pitch } }
        return score.copy(notes = score.notes.map { n ->
            val hand = if (n.pitch == tops.getValue(n.startTick) || n.pitch >= splitPoint) Hand.RIGHT else Hand.LEFT
            n.copy(hand = hand, staff = if (hand == Hand.LEFT) 2 else 1, finger = if (hand != n.hand) null else n.finger)
        })
    }

    /** Joins tied continuations into single notes. */
    fun mergeTies(score: Score): Score {
        if (score.notes.none { it.tiedFromPrevious }) return score
        val out = ArrayList<ScoreNote>(score.notes.size)
        val open = HashMap<Pair<Hand, Int>, Int>() // (hand, pitch) -> index in out of the note that ends where a tie may continue
        for (n in score.notes) {
            val k = n.hand to n.pitch
            val idx = open[k]
            if (n.tiedFromPrevious && idx != null && out[idx].endTick == n.startTick) {
                out[idx] = out[idx].copy(durationTicks = out[idx].durationTicks + n.durationTicks)
            } else {
                out += n.copy(tiedFromPrevious = false)
                open[k] = out.size - 1
            }
        }
        return score.copy(notes = out)
    }

    private fun medium(score: Score): List<ScoreNote> {
        val out = ArrayList<ScoreNote>()
        for ((_, cluster) in score.notes.groupBy { Triple(it.hand, it.startTick, it.voice) }) {
            val sorted = cluster.sortedBy { it.pitch }
            if (sorted.first().hand == Hand.RIGHT) {
                val top = sorted.last()
                out += top
                sorted.dropLast(1).lastOrNull { top.pitch - it.pitch in 3..9 && (it.pitch - top.pitch) % 12 != 0 }?.let { out += it.copy(finger = null) }
            } else {
                var bass = sorted.first()
                while (bass.pitch < 36) bass = bass.copy(pitch = bass.pitch + 12, spelling = null)
                out += bass
                sorted.drop(1).lastOrNull { it.pitch - bass.pitch in 3..12 && (it.pitch - bass.pitch) % 12 != 0 }?.let { out += it.copy(finger = null) }
            }
        }
        return dedupe(out)
    }

    private fun easy(score: Score): List<ScoreNote> {
        val out = ArrayList<ScoreNote>()
        // Melody: top right-hand note at each onset, cut where the next onset begins.
        val rh = score.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }.toSortedMap().values.map { g -> g.maxBy { it.pitch } }
        for ((i, n) in rh.withIndex()) {
            val nextStart = rh.getOrNull(i + 1)?.startTick ?: Long.MAX_VALUE
            var p = n.pitch
            while (p > 84) p -= 12
            while (p < 55) p += 12
            out += n.copy(pitch = p, durationTicks = minOf(n.durationTicks, nextStart - n.startTick), voice = 1, finger = if (p == n.pitch) n.finger else null, spelling = if (p == n.pitch) n.spelling else null)
        }
        // Bass: one root per segment.
        val lh = score.notes.filter { it.hand == Hand.LEFT }
        val q = score.ticksPerQuarter.toLong()
        for (m in score.measures) {
            val compoundOrTriple = m.timeSignature.numerator % 3 == 0
            val segLen = if (!compoundOrTriple && m.lengthTicks >= 4 * q) m.lengthTicks / 2 else m.lengthTicks
            var segStart = m.startTick
            val mEnd = m.startTick + m.lengthTicks
            while (segStart < mEnd) {
                val segEnd = minOf(segStart + segLen, mEnd)
                val bassPitch = bassAt(lh, segStart, segEnd) ?: chordRootAt(score, segStart, segEnd)
                if (bassPitch != null) {
                    var p = bassPitch
                    while (p > 59) p -= 12
                    while (p < 41) p += 12
                    val prev = out.lastOrNull { it.hand == Hand.LEFT }
                    if (prev != null && prev.pitch == p && prev.endTick == segStart && prev.measureIndex == m.index) {
                        out[out.indexOf(prev)] = prev.copy(durationTicks = prev.durationTicks + (segEnd - segStart))
                    } else {
                        out += ScoreNote(0, p, segStart, segEnd - segStart, Hand.LEFT, measureIndex = m.index)
                    }
                }
                segStart = segEnd
            }
        }
        return dedupe(out)
    }

    private fun bassAt(lh: List<ScoreNote>, start: Long, end: Long): Int? {
        val starting = lh.filter { it.startTick in start until end }
        if (starting.isNotEmpty()) {
            // The bass on the segment's first left-hand onset (the downbeat bass in most textures).
            val first = starting.minOf { it.startTick }
            return starting.filter { it.startTick == first }.minOf { it.pitch }
        }
        return lh.filter { it.startTick < start && it.endTick > start }.minOfOrNull { it.pitch }
    }

    private fun chordRootAt(score: Score, start: Long, end: Long): Int? {
        val sym = score.chordSymbols.lastOrNull { it.tick < end && it.tick >= start } ?: score.chordSymbols.lastOrNull { it.tick <= start } ?: return null
        val chord = Chord.parse(sym.symbol) ?: return null
        return 48 + chord.bass
    }

    private fun dedupe(notes: List<ScoreNote>): List<ScoreNote> =
        notes.distinctBy { Triple(it.startTick, it.pitch, it.hand) }

    private fun renumber(source: Score, notes: List<ScoreNote>): Score {
        val ks = source.keySignatures.firstOrNull()
        val key = MusicKey((ks?.fifths ?: 0).coerceIn(-7, 7), ks?.mode ?: Mode.MAJOR)
        val sorted = notes.sortedWith(compareBy({ it.startTick }, { it.pitch }, { it.hand }))
        val renumbered = sorted.mapIndexed { i, n ->
            n.copy(
                id = i,
                measureIndex = if (source.measures.isEmpty()) 0 else ScoreBuilder.measureIndexAt(source.measures, n.startTick),
                staff = if (n.hand == Hand.LEFT) 2 else 1,
                spelling = n.spelling ?: key.spell(n.pitch),
            )
        }
        return source.copy(notes = renumbered)
    }

    /**
     * Rough 1..10 difficulty from note density, polyphony, hand span, accidentals, and how busy the left hand is.
     */
    fun estimateDifficulty(score: Score): Int {
        if (score.notes.isEmpty()) return 1
        val seconds = (score.tempoMap.tickToMs(score.endTick) / 1000.0).coerceAtLeast(1.0)
        val onsets = score.notes.map { it.startTick }.distinct().size
        val density = onsets / seconds
        val maxChord = score.notes.groupBy { it.startTick to it.hand }.values.maxOf { it.size }
        val ks = score.keySignatures.firstOrNull()
        val key = MusicKey((ks?.fifths ?: 0).coerceIn(-7, 7), ks?.mode ?: Mode.MAJOR)
        val chromatic = score.notes.count { key.degreeOf(Math.floorMod(it.pitch, 12)) < 0 }.toDouble() / score.notes.size
        val lhShare = score.notes.count { it.hand == Hand.LEFT }.toDouble() / score.notes.size
        val span = score.notes.maxOf { it.pitch } - score.notes.minOf { it.pitch }
        val raw = 1.0 + density * 1.1 + (maxChord - 1) * 0.6 + chromatic * 6 + lhShare * 2.5 + (span / 12.0) * 0.5 + kotlin.math.abs(key.fifths) * 0.2
        return raw.roundToInt().coerceIn(1, 10)
    }
}
