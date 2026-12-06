package app.keysagain.notation

import app.keysagain.model.Score
import app.keysagain.model.ScoreNote

internal object Fixtures {
    fun text(name: String): String =
        requireNotNull(Fixtures::class.java.classLoader!!.getResourceAsStream("musicxml/$name")) { "missing fixture $name" }
            .use { it.readBytes().toString(Charsets.UTF_8) }

    fun load(name: String): Score = ScoreImport.fromMusicXml(text(name), name)

    /** Notes with tie chains merged back into single sounding notes, as (hand, pitch, start, duration). */
    fun sounding(score: Score): List<String> {
        val out = ArrayList<MutableList<Long>>()
        val hands = ArrayList<String>()
        val open = HashMap<String, Int>()
        for (n in score.notes.sortedWith(compareBy<ScoreNote>({ it.startTick }, { it.pitch }))) {
            val key = "${n.hand}-${n.pitch}"
            val prev = open[key]
            if (n.tiedFromPrevious && prev != null && out[prev][1] + out[prev][2] == n.startTick) {
                out[prev][2] = out[prev][2] + n.durationTicks
                continue
            }
            open[key] = out.size
            out += mutableListOf(n.pitch.toLong(), n.startTick, n.durationTicks)
            hands += n.hand.name
        }
        return out.indices.map { "${hands[it]} p${out[it][0]} @${out[it][1]} d${out[it][2]}" }.sorted()
    }
}
