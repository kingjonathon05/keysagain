package app.keysagain.content.exercise

import app.keysagain.content.theory.MusicKey
import app.keysagain.model.ExerciseSpec
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * String form of an [ExerciseSpec], used as lesson content refs and plan-block refs:
 * `exercise:scale?hands=both&key=D&octaves=2&seed=0`. Params are sorted so equal specs give equal strings,
 * and the string is also the spec's id.
 */
object ExerciseRefs {
    const val PREFIX = "exercise:"

    fun spec(generator: String, params: Map<String, String> = emptyMap(), seed: Long = 0): ExerciseSpec {
        val clean = params - "seed"
        val body = body(generator, clean, seed)
        return ExerciseSpec(id = body, generator = generator, params = clean, seed = seed)
    }

    fun format(spec: ExerciseSpec): String = PREFIX + body(spec.generator, spec.params, spec.seed)

    fun parse(ref: String): ExerciseSpec {
        val body = ref.removePrefix(PREFIX)
        val q = body.indexOf('?')
        val generator = if (q < 0) body else body.substring(0, q)
        require(generator.isNotBlank()) { "Bad exercise ref: $ref" }
        val params = LinkedHashMap<String, String>()
        var seed = 0L
        if (q >= 0) for (pair in body.substring(q + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = dec(if (eq < 0) pair else pair.substring(0, eq))
            val v = if (eq < 0) "" else dec(pair.substring(eq + 1))
            if (k == "seed") seed = v.toLong() else params[k] = v
        }
        return spec(generator, params, seed)
    }

    private fun body(generator: String, params: Map<String, String>, seed: Long): String {
        val parts = params.entries.sortedBy { it.key }.map { "${enc(it.key)}=${enc(it.value)}" } + "seed=$seed"
        return "$generator?${parts.joinToString("&")}"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}

/** Typed access to [ExerciseSpec.params] with defaults and validation. */
internal class Params(private val spec: ExerciseSpec) {
    fun string(name: String, default: String): String = spec.params[name]?.takeIf { it.isNotBlank() } ?: default
    fun int(name: String, default: Int, range: IntRange): Int = (spec.params[name]?.toIntOrNull() ?: default).coerceIn(range)
    fun double(name: String, default: Double): Double = spec.params[name]?.toDoubleOrNull() ?: default
    fun bool(name: String, default: Boolean): Boolean = spec.params[name]?.let { it == "true" || it == "1" || it == "yes" } ?: default
    fun key(name: String = "key", default: MusicKey = MusicKey.C_MAJOR): MusicKey {
        val text = spec.params[name] ?: return default
        val mode = spec.params["mode"]
        // "key=A&mode=minor" and "key=Am" are both accepted.
        return runCatching {
            if (mode != null && (mode.startsWith("minor") || mode == "harmonic" || mode == "natural") && !text.endsWith("m")) MusicKey.parse(text + "m")
            else MusicKey.parse(text)
        }.getOrDefault(default)
    }
    fun <E : Enum<E>> enum(name: String, default: E, values: Array<E>): E =
        spec.params[name]?.let { v -> values.firstOrNull { it.name.equals(v.replace('-', '_'), ignoreCase = true) } } ?: default
}
