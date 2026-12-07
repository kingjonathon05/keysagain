package app.keysagain.importer.scan

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the backend lives. Workstream 9 owns the real setting (Connections screen); until integration this reads
 * the shared preferences file `keysagain_backend` (keys `base_url`, `auth_token`) so both sides can agree on it.
 */
interface BackendConfig {
    val baseUrl: StateFlow<String?>
    val authToken: StateFlow<String?>
    fun setBaseUrl(url: String?)
}

data class OmrPage(val bytes: ByteArray, val mimeType: String, val fileName: String)

sealed interface OmrResult {
    /** [bytes] is MusicXML text or a compressed .mxl archive ([compressed]). */
    class Success(val bytes: ByteArray, val compressed: Boolean) : OmrResult
    data object NotConfigured : OmrResult
    data class Offline(val message: String) : OmrResult
    data class Failed(val code: Int, val message: String) : OmrResult
}

/** Optical music recognition on the backend (Audiveris), `POST {base}/api/omr`. */
interface OmrService {
    suspend fun recognise(pages: List<OmrPage>): OmrResult
}

/**
 * Multipart upload: one `file` part per page (images or a PDF), plus `pages` = count. Accepts a MusicXML body
 * (`application/vnd.recordare.musicxml+xml` / XML), a compressed `.mxl` body (zip), or JSON
 * `{"musicxml": "..."}` / `{"mxl": "<base64>"}`.
 */
class HttpOmrClient @Inject constructor(private val config: BackendConfig) : OmrService {
    override suspend fun recognise(pages: List<OmrPage>): OmrResult = withContext(Dispatchers.IO) {
        val base = config.baseUrl.value ?: return@withContext OmrResult.NotConfigured
        if (pages.isEmpty()) return@withContext OmrResult.Failed(0, "No pages to recognise")
        val boundary = "----keysagain-" + UUID.randomUUID().toString().replace("-", "")
        val body = Multipart.build(boundary, pages)
        val conn = try {
            (URL("$base/api/omr").openConnection() as HttpURLConnection)
        } catch (e: Exception) {
            return@withContext OmrResult.Offline("The server address \"$base\" isn't valid")
        }
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 240_000 // Audiveris takes a while on multi-page scores.
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setRequestProperty("Accept", "application/vnd.recordare.musicxml+xml, application/vnd.recordare.musicxml, application/xml, application/json")
            config.authToken.value?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val msg = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()?.take(300).orEmpty()
                return@withContext OmrResult.Failed(code, when (code) {
                    401, 403 -> "Your server refused the request — sign in again in Connections."
                    404 -> "Your server doesn't offer sheet-music recognition yet."
                    413 -> "Those pages are too large for your server."
                    422 -> "No music could be recognised on those pages. ${msg}".trim()
                    else -> "Recognition failed ($code). $msg".trim()
                })
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            parseResponse(bytes, conn.contentType)
        } catch (e: UnknownHostException) {
            OmrResult.Offline("Can't reach your server — you seem to be offline.")
        } catch (e: SocketTimeoutException) {
            OmrResult.Offline("Your server took too long to answer.")
        } catch (e: IOException) {
            OmrResult.Offline("Couldn't talk to your Keys Again server. Please try again.")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun parseResponse(bytes: ByteArray, contentType: String?): OmrResult {
            if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return OmrResult.Success(bytes, compressed = true)
            val text = String(bytes, Charsets.UTF_8).trimStart('﻿', ' ', '\n', '\r', '\t')
            if (contentType?.contains("json") == true || text.startsWith("{")) {
                val obj = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull()
                    ?: return OmrResult.Failed(0, "Your server sent an unreadable answer")
                obj["musicxml"]?.jsonPrimitive?.content?.let { return OmrResult.Success(it.toByteArray(), compressed = false) }
                obj["mxl"]?.jsonPrimitive?.content?.let { return OmrResult.Success(Base64.getDecoder().decode(it), compressed = true) }
                val err = obj["error"]?.jsonPrimitive?.content ?: obj["message"]?.jsonPrimitive?.content
                return OmrResult.Failed(0, err ?: "Your server didn't return any music")
            }
            if (text.startsWith("<")) return OmrResult.Success(bytes, compressed = false)
            return OmrResult.Failed(0, "Your server sent an unexpected answer")
        }
    }
}

internal object Multipart {
    fun build(boundary: String, pages: List<OmrPage>): ByteArray {
        val out = ByteArrayOutputStream(pages.sumOf { it.bytes.size } + 1024)
        fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        w("--$boundary\r\nContent-Disposition: form-data; name=\"pages\"\r\n\r\n${pages.size}\r\n")
        for (p in pages) {
            val safeName = p.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            w("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safeName\"\r\nContent-Type: ${p.mimeType}\r\n\r\n")
            out.write(p.bytes)
            w("\r\n")
        }
        w("--$boundary--\r\n")
        return out.toByteArray()
    }
}
