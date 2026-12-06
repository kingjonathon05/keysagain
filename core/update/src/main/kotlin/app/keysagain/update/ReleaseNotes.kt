package app.keysagain.update

/**
 * A deliberately small Markdown reader for GitHub release notes: headings, bullet lists (nested by indent),
 * paragraphs, `**bold**`, `` `code` `` and `[links](url)` (shown as their text). Enough for generated
 * changelogs without pulling in a Markdown library.
 */
object ReleaseNotes {

    sealed interface Block {
        data class Heading(val level: Int, val spans: List<Span>) : Block
        data class Bullet(val depth: Int, val spans: List<Span>) : Block
        data class Paragraph(val spans: List<Span>) : Block
    }

    data class Span(val text: String, val bold: Boolean = false, val code: Boolean = false)

    private val HEADING = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val BULLET = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val NUMBERED = Regex("""^(\s*)\d+[.)]\s+(.*)$""")
    private val LINK = Regex("""\[([^\]]*)]\(([^)]*)\)""")
    private val HTML_COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")

    fun parse(markdown: String): List<Block> {
        val blocks = ArrayList<Block>()
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isNotEmpty()) {
                blocks += Block.Paragraph(spans(paragraph.toString()))
                paragraph.setLength(0)
            }
        }
        for (rawLine in markdown.replace(HTML_COMMENT, "").replace("\r\n", "\n").lineSequence()) {
            val line = rawLine.trimEnd()
            if (line.isBlank() || RULE.matches(line)) { flush(); continue }
            val heading = HEADING.matchEntire(line.trimStart())
            if (heading != null) {
                flush()
                blocks += Block.Heading(heading.groupValues[1].length, spans(heading.groupValues[2]))
                continue
            }
            val bullet = BULLET.matchEntire(line) ?: NUMBERED.matchEntire(line)
            if (bullet != null) {
                flush()
                val indent = bullet.groupValues[1].replace("\t", "    ").length
                blocks += Block.Bullet(indent / 2, spans(bullet.groupValues[2]))
                continue
            }
            if (paragraph.isNotEmpty()) paragraph.append(' ')
            paragraph.append(line.trim())
        }
        flush()
        return blocks
    }

    /** Splits inline text into plain, bold and code spans. Unclosed markers are kept as literal text. */
    fun spans(text: String): List<Span> {
        val src = LINK.replace(text) { it.groupValues[1] }
        val out = ArrayList<Span>()
        val buf = StringBuilder()
        var bold = false
        var i = 0
        fun emit(code: Boolean = false) {
            if (buf.isNotEmpty()) { out += Span(buf.toString(), bold = bold, code = code); buf.setLength(0) }
        }
        while (i < src.length) {
            val c = src[i]
            when {
                c == '`' -> {
                    val end = src.indexOf('`', i + 1)
                    if (end < 0) { buf.append(c); i++ } else {
                        emit(); buf.append(src, i + 1, end); emit(code = true); i = end + 1
                    }
                }
                (c == '*' || c == '_') && i + 1 < src.length && src[i + 1] == c -> {
                    val marker = src.substring(i, i + 2)
                    if (!bold && src.indexOf(marker, i + 2) < 0) { buf.append(marker); i += 2 } else {
                        emit(); bold = !bold; i += 2
                    }
                }
                else -> { buf.append(c); i++ }
            }
        }
        emit()
        return out
    }

    /** Plain text, e.g. for notifications. */
    fun plainText(markdown: String, maxChars: Int = Int.MAX_VALUE): String {
        val text = parse(markdown).joinToString("\n") { b ->
            when (b) {
                is Block.Heading -> b.spans.joinToString("") { it.text }
                is Block.Bullet -> "• " + b.spans.joinToString("") { it.text }
                is Block.Paragraph -> b.spans.joinToString("") { it.text }
            }
        }
        return if (text.length <= maxChars) text else text.take(maxChars - 1).trimEnd() + "…"
    }
}
