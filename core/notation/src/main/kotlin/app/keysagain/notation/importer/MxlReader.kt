package app.keysagain.notation.importer

import app.keysagain.notation.importer.Xml.attr
import app.keysagain.notation.importer.Xml.child
import app.keysagain.notation.importer.Xml.children
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/** Unpacks compressed MusicXML (.mxl) and decodes XML bytes honouring BOMs and the encoding declaration. */
internal object MxlReader {

    private const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

    fun extractXml(bytes: ByteArray): String {
        if (!isZip(bytes)) return decode(bytes) // an uncompressed .musicxml handed to fromMxl
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) entries[e.name.trimStart('/')] = readLimited(zip, e.name)
            }
        }
        require(entries.isNotEmpty()) { "Empty .mxl archive" }
        val rootPath = entries["META-INF/container.xml"]?.let { rootFileFromContainer(decode(it)) }
        val data = rootPath?.let { entries[it.trimStart('/')] }
            ?: entries.entries.firstOrNull { (name, _) -> !name.startsWith("META-INF") && (name.endsWith(".musicxml") || name.endsWith(".xml")) }?.value
            ?: throw IllegalArgumentException("No MusicXML file inside .mxl archive")
        return decode(data)
    }

    private fun readLimited(zip: ZipInputStream, name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = zip.read(buf)
            if (n < 0) break
            total += n
            require(total <= MAX_ENTRY_BYTES) { "Entry $name is too large" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun rootFileFromContainer(xml: String): String? = try {
        val doc = Xml.parse(xml)
        val rootfiles = doc.documentElement.child("rootfiles")?.children("rootfile").orEmpty()
        (rootfiles.firstOrNull { it.attr("media-type")?.contains("musicxml") == true } ?: rootfiles.firstOrNull())?.attr("full-path")
    } catch (_: Exception) {
        null
    }

    fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2].toInt() == 3 && b[3].toInt() == 4

    /** Decodes XML bytes: BOM first, then the `encoding` pseudo-attribute, else UTF-8. */
    fun decode(b: ByteArray): String {
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0].toInt() == 0 && b[1] == '<'.code.toByte()) return String(b, Charsets.UTF_16BE)
        if (b.size >= 2 && b[0] == '<'.code.toByte() && b[1].toInt() == 0) return String(b, Charsets.UTF_16LE)
        val head = String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1)
        val enc = Regex("encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']").find(head)?.groupValues?.get(1)
        val cs = enc?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(b, cs)
    }
}
