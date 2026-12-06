package app.keysagain.update.install

import app.keysagain.update.SigningCertificates
import app.keysagain.update.data.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Primitive progress callback: no boxing per chunk. [total] is -1 when unknown. */
fun interface DownloadProgress {
    fun onProgress(read: Long, total: Long)
}

class DownloadException(message: String) : IOException(message)

/**
 * Streams an APK to a file with progress, computing its SHA-256 on the way. Writes to `<dest>.part` and renames
 * on success, so a half-downloaded file is never mistaken for a complete one. Cancelling the coroutine cancels
 * the HTTP call.
 */
class ApkDownloader(private val client: OkHttpClient) {

    /**
     * @param expectedSize the asset size from GitHub; checked when > 0.
     * @param expectedSha256 lower-case hex; when given, a mismatch fails the download and deletes the file.
     * @return lower-case hex SHA-256 of the downloaded file.
     */
    suspend fun download(
        url: String,
        dest: File,
        expectedSize: Long,
        expectedSha256: String?,
        progress: DownloadProgress,
    ): String {
        reuseExisting(dest, expectedSize, expectedSha256)?.let { sha ->
            progress.onProgress(dest.length(), dest.length())
            return sha
        }
        dest.parentFile?.mkdirs()
        val part = File(dest.parentFile, dest.name + ".part")
        val response = client.newCall(Request.Builder().url(url).header("Accept", "application/octet-stream").build()).await()
        return response.use { r ->
            if (!r.isSuccessful) throw DownloadException("Download failed (HTTP ${r.code})")
            withContext(Dispatchers.IO) {
                val body = r.body
                val total = body.contentLength().takeIf { it > 0 } ?: expectedSize.takeIf { it > 0 } ?: -1L
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_SIZE)
                var read = 0L
                var lastReported = -1L
                val step = if (total > 0) maxOf(total / 200, MIN_REPORT_STEP) else MIN_REPORT_STEP
                progress.onProgress(0, total)
                body.byteStream().use { input ->
                    FileOutputStream(part).use { out ->
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            read += n
                            if (read - lastReported >= step) {
                                lastReported = read
                                progress.onProgress(read, total)
                            }
                        }
                        out.fd.sync()
                    }
                }
                progress.onProgress(read, total)
                if (expectedSize > 0 && read != expectedSize) {
                    part.delete()
                    throw DownloadException("Download was incomplete ($read of $expectedSize bytes)")
                }
                val sha = SigningCertificates.toHex(digest.digest())
                if (expectedSha256 != null && !sha.equals(expectedSha256, ignoreCase = true)) {
                    part.delete()
                    throw DownloadException("Checksum mismatch: the downloaded file is not the published APK")
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) throw DownloadException("Couldn't save the download")
                sha
            }
        }
    }

    /** Skips the network when a complete, matching file is already there (e.g. after leaving the screen). */
    private suspend fun reuseExisting(dest: File, expectedSize: Long, expectedSha256: String?): String? = withContext(Dispatchers.IO) {
        if (!dest.isFile || expectedSha256 == null || (expectedSize > 0 && dest.length() != expectedSize)) return@withContext null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        FileInputStream(dest).use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        SigningCertificates.toHex(digest.digest()).takeIf { it.equals(expectedSha256, ignoreCase = true) }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val MIN_REPORT_STEP = 128 * 1024L
    }
}
