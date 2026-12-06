package app.keysagain.coach.analysis

import app.keysagain.model.Hand

/**
 * Plain-words templates for [Finding]s, used when Claude is unavailable and for the compact "tendencies"
 * lines in the prompt digest. Each sentence names the hand, beat and bars, and gives one concrete fix.
 */
object MistakePhrasing {

    fun hand(h: Hand?) = when (h) { Hand.LEFT -> "left hand"; Hand.RIGHT -> "right hand"; null -> "hands" }

    private fun Hand.short() = if (this == Hand.LEFT) "LH" else "RH"

    /** One-sentence observation, e.g. "Your left hand rushes on beat 3 in bars 9–12 (about 60 ms early)." */
    fun observation(f: Finding): String = when (f) {
        is Finding.BeatTiming -> buildString {
            append("Your ").append(hand(f.hand)).append(if (f.direction == TimingDirection.EARLY) " rushes" else " drags")
            append(" on beat ").append(f.beat)
            append(f.bars?.let { " in $it" } ?: " throughout")
            append(" (about ").append(f.meanMs).append(" ms ").append(if (f.direction == TimingDirection.EARLY) "early" else "late").append(").")
        }
        is Finding.HandTiming -> buildString {
            append("Your ").append(hand(f.hand)).append(" tends to come in ")
            append(if (f.direction == TimingDirection.EARLY) "ahead of" else "behind").append(" the beat")
            append(f.bars?.let { " in $it" } ?: "")
            append(" (about ").append(f.meanMs).append(" ms).")
        }
        is Finding.Unsteady -> "Your ${hand(f.hand)}'s timing wanders — notes land up to about ${f.spreadMs} ms either side of the beat."
        is Finding.TempoDrift -> if (f.speedingUp) "You gradually sped up as you went (later notes about ${f.driftMs} ms earlier than at the start)."
            else "You gradually slowed down as you went (later notes about ${f.driftMs} ms later than at the start)."
        is Finding.TroubleBars -> buildString {
            append(f.bars.toString().replaceFirstChar { it.uppercase() })
            append(if (f.bars.first == f.bars.last) " is" else " are").append(" the rough spot")
            f.hand?.let { append(" for your ").append(hand(it)) }
            append(": ")
            val parts = listOfNotNull(
                f.wrong.takeIf { it > 0 }?.let { "$it wrong ${plural(it, "note")}" },
                f.missed.takeIf { it > 0 }?.let { "$it missed" },
            )
            append(parts.joinToString(" and ")).append(".")
        }
        is Finding.Dynamics -> "Your ${hand(f.hand)} plays ${if (f.direction == LoudnessDirection.LOUD) "louder" else "softer"} than marked" +
            (if (f.meanVelocityDelta != 0) " (about ${kotlin.math.abs(f.meanVelocityDelta)} velocity steps)." else ".")
        is Finding.Balance -> "Your left hand is covering the melody — it's about ${f.velocityGap} velocity steps louder than it should be relative to the right."
        is Finding.Duration -> if (f.tooShort) "Your ${hand(f.hand)} lets go of ${f.percent}% of its notes too early."
            else "Your ${hand(f.hand)} holds ${f.percent}% of its notes too long, blurring into the next ones."
        is Finding.ExtraNotes -> "There were ${f.count} extra notes not in the score (${f.percentOfExpected}% of the notes) — mostly brushed neighbouring keys."
    }

    /** One concrete practice fix for the finding. */
    fun fix(f: Finding): String = when (f) {
        is Finding.BeatTiming -> {
            val where = f.bars?.let { "loop $it" } ?: "play a few bars"
            if (f.direction == TimingDirection.EARLY) {
                val wait = if (f.beat > 1) "hold beat ${f.beat - 1} for its full length" else "breathe at the end of the bar"
                "Try this: $where with the ${hand(f.hand)} alone at about 70% tempo, counting out loud — $wait so beat ${f.beat} waits for the click."
            } else "Try this: $where with the ${hand(f.hand)} alone at about 70% tempo, and think of beat ${f.beat} as the start of the next gesture so it isn't late."
        }
        is Finding.HandTiming -> "Try this: ${f.bars?.let { "loop $it" } ?: "take a short passage"} with the ${hand(f.hand)} alone against the metronome until it sits on the click, then add the other hand."
        is Finding.Unsteady -> "Try this: put the metronome on subdivisions (eighths) and play the ${hand(f.hand)} alone slowly enough that every note lands on a click."
        is Finding.TempoDrift -> if (f.speedingUp) "Try this: keep the metronome on for the whole run, and count the last line as calmly as the first."
            else "Try this: keep the metronome on, and practise the later bars on their own so they feel as easy as the opening."
        is Finding.TroubleBars -> "Try this: loop ${f.bars} slowly${f.hand?.let { " with the ${hand(it)} alone" } ?: " hands separately"} — three clean passes in a row before speeding up."
        is Finding.Dynamics -> if (f.direction == LoudnessDirection.LOUD) "Try this: play from the fingertips with a loose wrist and aim for half the sound you think you need."
            else "Try this: drop a little arm weight into each key so the sound carries, without tensing up."
        is Finding.Balance -> "Try this: play the left hand alone at a whisper, then add the right hand singing over it."
        is Finding.Duration -> if (f.tooShort) "Try this: count the full value of each note and only lift as the next one goes down."
            else "Try this: lift exactly on the next beat — listen for a clean gap between notes."
        is Finding.ExtraNotes -> "Try this: slow down a notch and look one note ahead so your hand is in position before it plays."
    }

    /** Short line for the prompt digest's "tendencies" list (token efficient, no fix). */
    fun digestLine(f: Finding, pieceTitle: String?): String {
        val core = when (f) {
            is Finding.BeatTiming -> "${f.hand.short()} ${if (f.direction == TimingDirection.EARLY) "rushes" else "drags"} beat ${f.beat}${f.bars?.let { ", $it" } ?: ""}, ~${f.meanMs}ms"
            is Finding.HandTiming -> "${f.hand.short()} ${if (f.direction == TimingDirection.EARLY) "early" else "late"} overall${f.bars?.let { ", $it" } ?: ""}, ~${f.meanMs}ms"
            is Finding.Unsteady -> "${f.hand?.short() ?: "both"} uneven timing, spread ~${f.spreadMs}ms"
            is Finding.TempoDrift -> if (f.speedingUp) "speeds up over the run (~${f.driftMs}ms)" else "slows down over the run (~${f.driftMs}ms)"
            is Finding.TroubleBars -> "note errors ${f.bars}${f.hand?.let { " (${it.short()})" } ?: ""}: ${f.wrong} wrong, ${f.missed} missed"
            is Finding.Dynamics -> "${f.hand.short()} too ${if (f.direction == LoudnessDirection.LOUD) "loud" else "soft"}"
            is Finding.Balance -> "LH covers melody (+${f.velocityGap} vel)"
            is Finding.Duration -> "${f.hand.short()} ${if (f.tooShort) "releases early" else "holds too long"} ${f.percent}%"
            is Finding.ExtraNotes -> "${f.count} extra notes"
        }
        return if (pieceTitle != null) "$core ($pieceTitle)" else core
    }

    /** Full offline explanation of a session: headline, up to three observations with fixes, encouragement. */
    fun explanation(analysis: MistakeAnalysis, pieceTitle: String?, tempoPercent: Int?): String {
        if (analysis.expected == 0) return "I didn't get any judged notes from that session, so there's nothing to analyse yet. Play through a piece or exercise and I'll tell you what I hear."
        val what = pieceTitle?.let { "\"$it\"" } ?: "that run"
        val tempo = tempoPercent?.takeIf { it != 100 }?.let { " at $it% tempo" } ?: ""
        val head = "You played ${analysis.accuracyPercent}% of the notes in $what correctly$tempo."
        val top = analysis.findings.take(3)
        if (top.isEmpty()) {
            return "$head Nothing stood out — timing, notes and touch were all consistent. " +
                if ((tempoPercent ?: 100) < 100) "Nudge the tempo up 10% next time." else "Time to polish phrasing, or move on to the next section."
        }
        return buildString {
            append(head)
            for (f in top) append("\n\n• ").append(observation(f)).append(" ").append(fix(f))
            append("\n\nFix the first one and the rest often settle with it.")
        }
    }

    private fun plural(n: Int, word: String) = if (n == 1) word else word + "s"
}
