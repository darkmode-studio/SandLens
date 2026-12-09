package com.darkmodestudio.sandlens.core.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.darkmodestudio.sandlens.core.security.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DownloadOutcome(
    val displayName: String,
    val bytes: Long,
    val mime: String,
    val upgradedUrl: String
)

object OriginalUrlRules {
    /**
     * Clean-room original URL upgrades inspired by qsniyg/maxurl:
     * strips thumbnail sizing segments on Wikimedia, Twitter/X, Pinterest, Blogger/Googleusercontent, and WordPress.
     */
    fun upgrade(url: String): String {
        if (!url.startsWith("https://")) return url
        // Wikimedia Commons /thumb/a/ab/Name.jpg/600px-Name.jpg -> /a/ab/Name.jpg
        val wmThumb = Regex("^(https://upload\\.wikimedia\\.org/wikipedia/[^/]+)/thumb/([^/]+/[^/]+/[^/]+)/[^/]+$")
        wmThumb.matchEntire(url)?.let { m ->
            return "${m.groupValues[1]}/${m.groupValues[2]}"
        }
        // Twitter / X pbs.twimg.com -> name=orig
        if (url.contains("pbs.twimg.com/media/")) {
            return if (url.contains("name=")) {
                url.replace(Regex("name=[^&]+"), "name=orig")
            } else {
                val sep = if ('?' in url) '&' else '?'
                "${url}${sep}name=orig"
            }
        }
        // Pinterest /236x/ or /736x/ -> /originals/
        if (url.contains("i.pinimg.com/")) {
            return url.replace(Regex("/(\\d+x|736x|474x|236x)/"), "/originals/")
        }
        // Blogger / Googleusercontent =w800-h600 -> =s0
        if (url.contains("googleusercontent.com/") || url.contains("bp.blogspot.com/")) {
            return url.replace(Regex("=[swh]\\d+[^/?#]*$"), "=s0")
        }
        // WordPress -800x600.jpg -> .jpg
        val wpSized = Regex("^(https://.+)-\\d+x\\d+(\\.(?:jpe?g|png|webp))$", RegexOption.IGNORE_CASE)
        wpSized.matchEntire(url)?.let { m ->
            return "${m.groupValues[1]}${m.groupValues[2]}"
        }
        return url
    }
}

object OriginalDownloader {
    suspend fun downloadOriginal(
        context: Context,
        http: OkHttpClient,
        fullUrl: String,
        title: String
    ): Result<DownloadOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val upgraded = OriginalUrlRules.upgrade(fullUrl)
            val candidates = listOf(upgraded, fullUrl).distinct()
            var lastError: Throwable? = null

            for (candidate in candidates) {
                if (!UrlSafety.isSafePublicHttps(candidate)) continue
                try {
                    val (bytes, mime) = http.newCall(Request.Builder().url(candidate).get().build()).awaitBytes()
                    val verifiedMime = detectImageMime(bytes) ?: mime.takeIf { it.startsWith("image/") }
                        ?: throw IOException("Server returned non-image content")
                    val ext = when (verifiedMime) {
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        "image/gif" -> "gif"
                        else -> "jpg"
                    }
                    val safeTitle = title
                        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                        .trim('_')
                        .take(40)
                        .ifBlank { "SandLens" }
                    val fileName = "${safeTitle}_${System.currentTimeMillis()}.$ext"
                    saveToMediaStore(context, fileName, verifiedMime, bytes)
                    return@runCatching DownloadOutcome(
                        displayName = fileName,
                        bytes = bytes.size.toLong(),
                        mime = verifiedMime,
                        upgradedUrl = candidate
                    )
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            throw lastError ?: IOException("Unable to download original image")
        }
    }

    private fun detectImageMime(b: ByteArray): String? {
        if (b.size < 12) return null
        // JPEG: FF D8 FF
        if (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) return "image/jpeg"
        // PNG: 89 50 4E 47
        if (b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()) return "image/png"
        // GIF: GIF8
        if (b[0] == 0x47.toByte() && b[1] == 0x49.toByte() && b[2] == 0x46.toByte() && b[3] == 0x38.toByte()) return "image/gif"
        // WEBP: RIFF....WEBP
        if (b[0] == 0x52.toByte() && b[1] == 0x49.toByte() && b[2] == 0x46.toByte() && b[3] == 0x46.toByte() &&
            b[8] == 0x57.toByte() && b[9] == 0x45.toByte() && b[10] == 0x42.toByte() && b[11] == 0x50.toByte()
        ) return "image/webp"
        return null
    }

    private fun saveToMediaStore(context: Context, displayName: String, mime: String, bytes: ByteArray) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SandLens")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { out -> out.write(bytes) }
                ?: throw IOException("Failed to open output stream")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    private suspend fun Call.awaitBytes(): Pair<ByteArray, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful || res.body == null) {
                        if (cont.isActive) cont.resumeWithException(IOException("HTTP ${res.code}"))
                        return
                    }
                    val ct = res.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    try {
                        val bytes = res.body!!.bytes()
                        if (cont.isActive) cont.resume(bytes to ct)
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            }
        })
    }
}
