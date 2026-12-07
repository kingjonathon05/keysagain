package app.keysagain.songmatch

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/** Title and artist normalisation plus fuzzy similarity (token coverage + Jaro-Winkler + Levenshtein). */
object TextMatch {
    private val MARKS = Regex("\\p{M}+")
    private val EXTENSION = Regex("\\.(mid|midi|kar|rmi|smf)\\s*$")
    private val BRACKETS = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val FEAT = Regex("\\s(feat\\.?|ft\\.?|featuring)\\s.*$")
    private val SUFFIX = Regex(
        "\\s+[-–—]\\s+[^-–—]*\\b(remaster(ed)?|live|version|edit|mix|mono|stereo|demo|acoustic|instrumental|bonus|single|deluxe|radio|from|recorded|anniversary|session)\\b.*$",
    )
    private val NON_ALNUM = Regex("[^a-z0-9 ]+")
    private val SPACES = Regex("\\s+")
    private val STOP = setOf("the")
    private val APOSTROPHES = Regex("['’‘`´]")
    private val SITE_PUNCT = Regex("[\"“”«»!?¡¿,;:*/\\\\|]+")
    private val DASH = Regex("(^|\\s)[-–—]+(\\s|$)")

    /** Tokens that say nothing about which song a file is. */
    private val NOISE = setOf("mid", "midi", "kar", "karaoke", "version", "ver", "v1", "v2", "v3", "v4", "v5", "file", "remastered", "remaster")

    private fun fold(s: String) = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()

    fun normalizeTitle(s: String): String {
        var t = fold(s).trim()
        t = EXTENSION.replace(t, "")
        t = t.replace('_', ' ')
        t = BRACKETS.replace(t, " ")
        t = FEAT.replace(t, " ")
        t = SUFFIX.replace(t, " ")
        t = t.replace("&", " and ").replace("'", "").replace("’", "")
        t = NON_ALNUM.replace(t, " ")
        return SPACES.split(t.trim()).filter { it.isNotEmpty() && it !in STOP }.joinToString(" ")
    }

    /** A title as typed into a site's search box: brackets, "feat." and " - Remastered" style suffixes removed, case and punctuation kept. */
    fun searchText(s: String): String {
        var t = s.trim()
        t = BRACKETS.replace(t, " ")
        t = Regex("\\s(feat\\.?|ft\\.?|featuring)\\s.*$", RegexOption.IGNORE_CASE).replace(t, " ")
        t = Regex(SUFFIX.pattern, RegexOption.IGNORE_CASE).replace(t, " ")
        return SPACES.replace(t, " ").trim().ifEmpty { s.trim() }
    }

    /**
     * Text for a site's search box: [searchText] with accents folded and apostrophes / quotes / stray punctuation
     * dropped. The sites match literally, so "Don't Stop Believin'" finds nothing on FreeMidi while "Dont Stop Believin"
     * does, and Mutopia finds "Fur Elise" but not "Für Elise". (Addition.)
     */
    fun siteQuery(s: String): String {
        var t = MARKS.replace(Normalizer.normalize(searchText(s), Normalizer.Form.NFD), "")
        t = APOSTROPHES.replace(t, "")
        t = SITE_PUNCT.replace(t, " ")
        t = DASH.replace(t, " ")
        return SPACES.replace(t, " ").trim()
    }

    fun normalizeArtist(s: String): String {
        val t = NON_ALNUM.replace(fold(s).replace("&", " and ").replace("'", "").replace("’", ""), " ")
        return SPACES.split(t.trim()).filter { it.isNotEmpty() && it !in STOP }.joinToString(" ")
    }

    /** Spotify joins several artists with ", "; the first is the main one. */
    fun splitArtists(s: String): List<String> = s.split(Regex(",|;|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+x\\s+", RegexOption.IGNORE_CASE))
        .map { it.trim() }.filter { it.isNotEmpty() }

    fun artistTokens(s: String): Set<String> = splitArtists(s).flatMap { tokens(normalizeArtist(it)) }.toSet()

    private fun tokens(s: String) = s.split(' ').filter { it.isNotEmpty() }

    private fun tokenMatch(a: String, b: String) = a == b || (min(a.length, b.length) >= 4 && jaroWinkler(a, b) >= 0.92)

    /**
     * 0..1: how well [candidate] (a listing title or file name) names the song [query]. Artist words are ignored on the
     * candidate side (unless the title itself contains them), as are words like "version" and stray numbers.
     */
    fun titleSimilarity(query: String, candidate: String, queryArtistTokens: Set<String> = emptySet(), candidateArtist: String? = null): Double {
        val q = tokens(normalizeTitle(query))
        if (q.isEmpty()) return 0.0
        val drop = queryArtistTokens + (candidateArtist?.let { tokens(normalizeArtist(it)) }.orEmpty())
        val vocab = q.toSet() + drop
        val c = tokens(normalizeTitle(candidate)).flatMap { t -> if (t in vocab) listOf(t) else unglue(t, vocab) }.filter { t ->
            t in q || (t !in drop && t !in NOISE && !(t.all(Char::isDigit) && t.length <= 2))
        }
        if (c.isEmpty()) return 0.0
        if (q == c) return 1.0
        val coverage = q.count { qt -> c.any { tokenMatch(qt, it) } }.toDouble() / q.size
        val precision = c.count { ct -> q.any { tokenMatch(ct, it) } }.toDouble() / c.size
        val qs = q.joinToString(" ")
        val cs = c.joinToString(" ")
        val seq = 0.5 * jaroWinkler(qs, cs) + 0.5 * levenshteinRatio(qs, cs)
        // Coverage is squared: a query word missing from the candidate ("Minuet in G" vs "Minuet in A minor") costs a lot.
        return (0.55 * coverage * coverage + 0.15 * precision + 0.30 * seq).coerceIn(0.0, 1.0)
    }

    /**
     * Splits a glued file-name word ("letitbe", "beatlesletitbe") into words of [vocab] when it is made of nothing else
     * (at least two of them); otherwise returns it unchanged. (Addition.)
     */
    fun unglue(word: String, vocab: Set<String>): List<String> {
        if (word.length < 4) return listOf(word)
        // "letitbe2": split the letters, keep the trailing number as its own (ignorable) word.
        val digits = word.takeLastWhile(Char::isDigit)
        if (digits.isNotEmpty() && digits.length < word.length) {
            val head = unglue(word.dropLast(digits.length), vocab)
            return if (head.size >= 2) head + digits else listOf(word)
        }
        val words = vocab.filter { it.isNotEmpty() && it.length <= word.length }
        // best[i] = fewest vocabulary words spelling word[0, i).
        val best = arrayOfNulls<List<String>>(word.length + 1)
        best[0] = emptyList()
        for (i in 0 until word.length) {
            val prev = best[i] ?: continue
            for (w in words) {
                if (word.startsWith(w, i)) {
                    val cur = best[i + w.length]
                    if (cur == null || prev.size + 1 < cur.size) best[i + w.length] = prev + w
                }
            }
        }
        val split = best[word.length]
        return if (split != null && split.size >= 2) split else listOf(word)
    }

    /**
     * A free-text query that names the artist too ("let it be beatles", "ed sheeran shape of you"): when the
     * [candidateArtist]'s words make up the start or the end of the query, returns (title part, artist part). The artist
     * words must include one of 3+ letters, and at least one title word must remain. (Addition.)
     */
    fun splitTitleArtist(query: String, candidateArtist: String?): Pair<String, String>? {
        if (candidateArtist.isNullOrBlank()) return null
        val q = tokens(normalizeTitle(query))
        if (q.size < 2) return null
        val at = artistTokens(candidateArtist)
        if (at.none { it.length >= 3 }) return null
        fun isArtist(t: String) = at.any { tokenMatch(t, it) }
        // A run of artist words needs one real (3+ letter) word: "me" alone isn't "Me First".
        fun run(words: List<String>) = words.size.takeIf { n -> n > 0 && words.any { it.length >= 3 } } ?: 0
        val lead = run(q.takeWhile(::isArtist)).coerceAtMost(q.size - 1)
        val trail = run(q.takeLastWhile(::isArtist)).coerceAtMost(q.size - 1)
        return when {
            lead == 0 && trail == 0 -> null
            trail >= lead -> q.dropLast(trail).joinToString(" ") to q.takeLast(trail).joinToString(" ")
            else -> q.drop(lead).joinToString(" ") to q.take(lead).joinToString(" ")
        }
    }

    /**
     * 0..1: is the query's artist the candidate's? Looks at the listing's artist field and for the artist's words in the
     * title / file name. Featured artists count a little less than the main one.
     */
    fun artistSimilarity(queryArtist: String, candidateArtist: String?, texts: List<String>): Double {
        val artists = splitArtists(queryArtist)
        return artists.mapIndexed { i, a -> (if (i == 0) 1.0 else 0.8) * oneArtist(a, candidateArtist, texts) }.maxOrNull() ?: 0.0
    }

    private fun oneArtist(artist: String, candidateArtist: String?, texts: List<String>): Double {
        val at = tokens(normalizeArtist(artist))
        if (at.isEmpty()) return 0.0
        var best = 0.0
        if (!candidateArtist.isNullOrBlank()) {
            val ct = tokens(normalizeArtist(candidateArtist))
            if (ct.isNotEmpty()) {
                val cov = at.count { a -> ct.any { tokenMatch(a, it) } }.toDouble() / at.size
                val prec = ct.count { c -> at.any { tokenMatch(c, it) } }.toDouble() / ct.size
                best = max(best, 0.6 * cov + 0.1 * prec + 0.3 * levenshteinRatio(at.joinToString(" "), ct.joinToString(" ")))
            }
        }
        val glued = at.joinToString("")
        for (text in texts) {
            val tt = tokens(normalizeArtist(text.replace('_', ' ')))
            val cov = at.count { a -> tt.any { tokenMatch(a, it) } }.toDouble() / at.size
            best = max(best, if (cov >= 1.0) 1.0 else 0.7 * cov)
            if (glued.length >= 4 && tt.joinToString("").contains(glued)) best = max(best, 0.9)
        }
        return best.coerceIn(0.0, 1.0)
    }

    fun jaroWinkler(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val window = max(0, max(a.length, b.length) / 2 - 1)
        val aM = BooleanArray(a.length)
        val bM = BooleanArray(b.length)
        var matches = 0
        for (i in a.indices) {
            val lo = max(0, i - window)
            val hi = min(b.length - 1, i + window)
            for (j in lo..hi) {
                if (!bM[j] && a[i] == b[j]) { aM[i] = true; bM[j] = true; matches++; break }
            }
        }
        if (matches == 0) return 0.0
        var t = 0
        var k = 0
        for (i in a.indices) {
            if (!aM[i]) continue
            while (!bM[k]) k++
            if (a[i] != b[k]) t++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / a.length + m / b.length + (m - t / 2.0) / m) / 3.0
        var prefix = 0
        while (prefix < min(4, min(a.length, b.length)) && a[prefix] == b[prefix]) prefix++
        return jaro + prefix * 0.1 * (1 - jaro)
    }

    fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    fun levenshteinRatio(a: String, b: String): Double {
        val m = max(a.length, b.length)
        return if (m == 0) 1.0 else 1.0 - levenshtein(a, b).toDouble() / m
    }
}
