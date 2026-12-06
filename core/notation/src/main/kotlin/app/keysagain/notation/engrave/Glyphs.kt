package app.keysagain.notation.engrave

import app.keysagain.notation.notate.NoteType

/**
 * SMuFL code points and Bravura metrics (staff spaces; the font is drawn at 4 staff spaces per em).
 * Metrics are from Bravura's bravura_metadata (Bravura.json), so layout runs without Android.
 */
internal object Glyphs {
    const val BRACE = ''
    const val G_CLEF = ''
    const val F_CLEF = ''
    const val TIME_SIG_0 = 0xE080
    const val HEAD_WHOLE = ''
    const val HEAD_HALF = ''
    const val HEAD_BLACK = ''
    const val AUG_DOT = ''
    const val FLAT = ''
    const val NATURAL = ''
    const val SHARP = ''
    const val DOUBLE_SHARP = ''
    const val DOUBLE_FLAT = ''
    const val REST_WHOLE = ''
    const val TUPLET_3 = ''
    const val FINGERING_0 = 0xED10

    const val HEAD_W = 1.18f
    const val WHOLE_W = 1.688f
    const val G_CLEF_W = 2.684f
    const val F_CLEF_W = 2.736f
    const val DOT_W = 0.4f
    const val TUPLET_3_W = 1.184f
    const val BRACE_W = 0.28f

    private val TIME_SIG_W = floatArrayOf(1.88f, 1.336f, 1.784f, 1.684f, 1.88f, 1.612f, 1.736f, 1.764f, 1.744f, 1.736f)
    private val FINGERING_W = floatArrayOf(1.02f, 0.628f, 0.968f, 0.9f, 0.944f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f)

    fun head(type: NoteType): Char = when (type) {
        NoteType.WHOLE -> HEAD_WHOLE
        NoteType.HALF -> HEAD_HALF
        else -> HEAD_BLACK
    }

    fun headWidth(type: NoteType) = if (type == NoteType.WHOLE) WHOLE_W else HEAD_W

    fun rest(type: NoteType): Char = (0xE4E3 + type.shift).toChar()

    fun restWidth(type: NoteType) = when (type) {
        NoteType.WHOLE, NoteType.HALF -> 1.128f
        NoteType.QUARTER -> 1.08f
        NoteType.EIGHTH -> 0.988f
        NoteType.N16 -> 1.28f
        NoteType.N32 -> 1.452f
        NoteType.N64 -> 1.692f
    }

    /** Flag glyph for [beams] flags (1 = eighth). */
    fun flag(beams: Int, up: Boolean): Char = (0xE240 + (beams - 1).coerceIn(0, 3) * 2 + if (up) 0 else 1).toChar()

    fun accidental(alter: Int): Char = when (alter) {
        -2 -> DOUBLE_FLAT; -1 -> FLAT; 1 -> SHARP; 2 -> DOUBLE_SHARP; else -> NATURAL
    }

    fun accidentalWidth(alter: Int) = when (alter) {
        -2 -> 1.644f; -1 -> 0.904f; 1 -> 0.996f; 2 -> 0.988f; else -> 0.672f
    }

    fun timeSigDigit(d: Int): Char = (TIME_SIG_0 + d).toChar()
    fun timeSigWidth(d: Int) = TIME_SIG_W[d]
    fun timeSigNumberWidth(n: Int) = n.toString().sumOf { timeSigWidth(it - '0').toDouble() }.toFloat()

    fun fingering(d: Int): Char = (FINGERING_0 + d).toChar()
    fun fingeringWidth(d: Int) = FINGERING_W[d.coerceIn(0, 9)]

    /** Dynamic letters p m f r s z n as SMuFL glyphs, with advances. */
    fun dynamicLetter(c: Char): Char? = when (c) {
        'p' -> ''; 'm' -> ''; 'f' -> ''; 'r' -> ''; 's' -> ''; 'z' -> ''; 'n' -> ''
        else -> null
    }

    fun dynamicLetterWidth(c: Char) = when (c) {
        'p' -> 1.46f; 'm' -> 1.748f; 'f' -> 1.456f; 'r' -> 1.108f; 's' -> 0.916f; 'z' -> 0.976f; 'n' -> 1.232f
        else -> 1f
    }
}
