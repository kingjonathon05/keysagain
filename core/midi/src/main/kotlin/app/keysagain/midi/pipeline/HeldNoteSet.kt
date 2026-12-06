package app.keysagain.midi.pipeline

/**
 * Immutable set of MIDI notes 0..127 stored as a 128-bit mask. Adding/removing allocates one tiny object and
 * iteration boxes only cached Integers (0..127), so held-note tracking stays cheap on the input thread.
 */
class HeldNoteSet private constructor(private val lo: Long, private val hi: Long) : AbstractSet<Int>() {
    override val size: Int get() = java.lang.Long.bitCount(lo) + java.lang.Long.bitCount(hi)

    override fun contains(element: Int): Boolean = when (element) {
        in 0..63 -> (lo ushr element) and 1L == 1L
        in 64..127 -> (hi ushr (element - 64)) and 1L == 1L
        else -> false
    }

    override fun isEmpty(): Boolean = lo == 0L && hi == 0L

    fun plus(note: Int): HeldNoteSet = when (note) {
        in 0..63 -> if (contains(note)) this else HeldNoteSet(lo or (1L shl note), hi)
        in 64..127 -> if (contains(note)) this else HeldNoteSet(lo, hi or (1L shl (note - 64)))
        else -> this
    }

    fun minus(note: Int): HeldNoteSet = when (note) {
        in 0..63 -> if (!contains(note)) this else of(lo and (1L shl note).inv(), hi)
        in 64..127 -> if (!contains(note)) this else of(lo, hi and (1L shl (note - 64)).inv())
        else -> this
    }

    val lowest: Int get() = if (lo != 0L) java.lang.Long.numberOfTrailingZeros(lo) else if (hi != 0L) 64 + java.lang.Long.numberOfTrailingZeros(hi) else -1
    val highest: Int get() = if (hi != 0L) 127 - java.lang.Long.numberOfLeadingZeros(hi) else if (lo != 0L) 63 - java.lang.Long.numberOfLeadingZeros(lo) else -1

    override fun iterator(): Iterator<Int> = object : Iterator<Int> {
        private var next = nextFrom(0)
        override fun hasNext() = next >= 0
        override fun next(): Int {
            val n = next
            if (n < 0) throw NoSuchElementException()
            next = nextFrom(n + 1)
            return n
        }
    }

    private fun nextFrom(from: Int): Int {
        if (from < 64) {
            val m = lo and (-1L shl from)
            if (m != 0L) return java.lang.Long.numberOfTrailingZeros(m)
        }
        val start = maxOf(0, from - 64)
        if (start >= 64) return -1
        val m = hi and (-1L shl start)
        return if (m != 0L) 64 + java.lang.Long.numberOfTrailingZeros(m) else -1
    }

    override fun equals(other: Any?): Boolean =
        if (other is HeldNoteSet) other.lo == lo && other.hi == hi else super.equals(other)

    override fun hashCode(): Int = super.hashCode()

    companion object {
        val EMPTY = HeldNoteSet(0L, 0L)
        private fun of(lo: Long, hi: Long) = if (lo == 0L && hi == 0L) EMPTY else HeldNoteSet(lo, hi)
        fun of(vararg notes: Int): HeldNoteSet = notes.fold(EMPTY) { s, n -> s.plus(n) }
    }
}
