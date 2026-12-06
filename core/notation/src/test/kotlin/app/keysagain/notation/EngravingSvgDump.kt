package app.keysagain.notation

import app.keysagain.model.Score
import app.keysagain.notation.engrave.DrawOp
import app.keysagain.notation.engrave.EngravedScore
import app.keysagain.notation.engrave.Engraver
import app.keysagain.notation.engrave.TextStyle
import app.keysagain.notation.notate.Notator
import app.keysagain.testing.TestScores
import org.junit.Test
import java.io.File

/**
 * Writes the engraver's display list as SVG (build/engraving/…) so layout can be inspected
 * visually without a device. Uses the same Bravura font file the app ships.
 */
class EngravingSvgDump {

    @Test
    fun dump() {
        val out = File("build/engraving").apply { mkdirs() }
        val font = File("src/main/res/font/bravura.otf").absoluteFile
        val scores = listOf(
            "ode" to TestScores.odeToJoy,
            "chords" to Fixtures.load("grand_staff_chords.musicxml"),
            "ties" to Fixtures.load("ties_and_changes.musicxml"),
            "twoparts" to Fixtures.load("two_parts.musicxml"),
            "voices" to Fixtures.load("voices.musicxml"),
        )
        for ((name, s) in scores) for (w in listOf(60f, 110f)) {
            File(out, "$name-$w.svg").writeText(svg(s, w, font))
        }
    }

    private fun svg(score: Score, widthSp: Float, font: File): String {
        val e: EngravedScore = Engraver.engrave(Notator.notate(score), widthSp)
        val k = 12f
        val h = e.systemHeight * e.systems.size
        val sb = StringBuilder()
        sb.append("<svg xmlns='http://www.w3.org/2000/svg' width='${widthSp * k}' height='${h * k}' viewBox='0 0 $widthSp $h'>")
        sb.append("<style>@font-face{font-family:Bravura;src:url('file://${font.path}');} .m{font-family:Bravura;font-size:4px} .t{font-family:sans-serif;font-weight:bold;font-size:1.75px} .n{font-family:serif;font-style:italic;font-size:1.2px}</style>")
        sb.append("<rect width='100%' height='100%' fill='white'/>")
        for ((i, sys) in e.systems.withIndex()) {
            sb.append("<g transform='translate(0 ${i * e.systemHeight})'>")
            for (op in sys.ops) when (op) {
                is DrawOp.Line -> sb.append("<line x1='${op.x1}' y1='${op.y1}' x2='${op.x2}' y2='${op.y2}' stroke='black' stroke-width='${op.width}'/>")
                is DrawOp.Glyph -> if (op.scaleY == 1f) sb.append("<text class='m' x='${op.x}' y='${op.y}'>&#x${op.glyph.code.toString(16)};</text>")
                    else sb.append("<text class='m' transform='translate(${op.x} ${op.y}) scale(${1f + (op.scaleY - 1f) * 0.3f} ${op.scaleY})'>&#x${op.glyph.code.toString(16)};</text>")
                is DrawOp.Beam -> { val t = op.thickness * if (op.down) 1 else -1; sb.append("<polygon points='${op.x1},${op.y1} ${op.x2},${op.y2} ${op.x2},${op.y2 + t} ${op.x1},${op.y1 + t}'/>") }
                is DrawOp.Tie -> {
                    val len = Math.hypot((op.x2 - op.x1).toDouble(), (op.y2 - op.y1).toDouble()).toFloat()
                    val hh = (len * 0.12f).coerceIn(0.5f, 1.4f); val d = if (op.up) -1 else 1
                    val mx = (op.x1 + op.x2) / 2; val my = (op.y1 + op.y2) / 2
                    sb.append("<path d='M${op.x1},${op.y1} Q$mx,${my + d * 2 * hh} ${op.x2},${op.y2} Q$mx,${my + d * 2 * (hh - 0.2f)} ${op.x1},${op.y1}Z'/>")
                }
                is DrawOp.Text -> sb.append("<text class='${if (op.style == TextStyle.CHORD) "t" else "n"}' x='${op.x}' y='${op.y}'>${op.text.replace("&", "&amp;").replace("<", "&lt;")}</text>")
            }
            for (j in sys.headX.indices) sb.append("<text class='m' x='${sys.headX[j]}' y='${sys.headY[j]}'>&#x${sys.headGlyph[j].code.toString(16)};</text>")
            for (j in sys.fingerX.indices) sb.append("<text class='m' x='${sys.fingerX[j]}' y='${sys.fingerY[j]}'>&#x${sys.fingerGlyph[j].code.toString(16)};</text>")
            sb.append("</g>")
        }
        sb.append("</svg>")
        return sb.toString()
    }
}
