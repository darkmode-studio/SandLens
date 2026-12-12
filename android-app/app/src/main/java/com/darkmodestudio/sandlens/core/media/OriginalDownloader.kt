package com.darkmodestudio.sandlens.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.darkmodestudio.sandlens.core.security.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class ImageOutputFormat(val mime: String, val ext: String) {
    AUTO("", ""),
    WEBP("image/webp", "webp"),
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png")
}

enum class ImageOptimizationPreset(
    val label: String,
    val maxLongEdgePx: Int,
    val quality: Int,
    val format: ImageOutputFormat
) {
    ORIGINAL("Original", 0, 100, ImageOutputFormat.AUTO),
    BALANCED("Balanced (2K WebP)", 2048, 88, ImageOutputFormat.WEBP),
    LITE("Lite (1080p WebP)", 1080, 78, ImageOutputFormat.WEBP),
    LOSSLESS_WEBP("Lossless WebP", 0, 100, ImageOutputFormat.WEBP)
}

data class ImageOptimizationOptions(
    val preset: ImageOptimizationPreset = ImageOptimizationPreset.ORIGINAL,
    val maxLongEdgePx: Int = preset.maxLongEdgePx,
    val quality: Int = preset.quality,
    val format: ImageOutputFormat = preset.format,
    val lossless: Boolean = preset == ImageOptimizationPreset.LOSSLESS_WEBP
)

data class DownloadOutcome(
    val displayName: String,
    val bytes: Long,
    val mime: String,
    val upgradedUrl: String,
    val originalBytes: Long = bytes,
    val optimizationLabel: String = ImageOptimizationPreset.ORIGINAL.label
)

object OriginalUrlRules {
    /**
     * Clean-room original URL upgrades inspired by qsniyg/maxurl:
     * strips thumbnail sizing segments on Wikimedia, Twitter/X, Pinterest,
     * Blogger/Googleusercontent, WordPress, Unsplash, Imgur, and Reddit.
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
        // Unsplash images.unsplash.com -> strip width/crop constraints for full quality
        if (url.contains("images.unsplash.com/photo-")) {
            return url
                .replace(Regex("[?&](?:w|h|fit|crop|auto)=[^&]*"), "")
                .replace(Regex("\\?&"), "?")
                .trimEnd('?', '&')
        }
        // Imgur i.imgur.com/abcde[smlh].jpg -> i.imgur.com/abcde.jpg
        val imgurThumb = Regex("^(https://i\\.imgur\\.com/[A-Za-z0-9]{5,8})[smlhtb](\\.(?:jpe?g|png|webp))$", RegexOption.IGNORE_CASE)
        imgurThumb.matchEntire(url)?.let { m ->
            return "${m.groupValues[1]}${m.groupValues[2]}"
        }
        // Reddit preview.redd.it -> i.redd.it
        if (url.contains("preview.redd.it/")) {
            return url.replace("preview.redd.it/", "i.redd.it/").substringBefore('?')
        }
        return url
    }
}

object OriginalDownloader {
    suspend fun downloadOriginal(
        context: Context,
        http: OkHttpClient,
        fullUrl: String,
        title: String,
        options: ImageOptimizationOptions = ImageOptimizationOptions()
    ): Result<DownloadOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val upgraded = OriginalUrlRules.upgrade(fullUrl)
            val candidates = listOf(upgraded, fullUrl).distinct()
            var lastError: Throwable? = null

            for (candidate in candidates) {
                if (!UrlSafety.isSafePublicHttps(candidate)) continue
                try {
                    val (rawBytes, mime) = http.newCall(Request.Builder().url(candidate).get().build()).awaitBytes()
                    val verifiedMime = detectImageMime(rawBytes) ?: mime.takeIf { it.startsWith("image/") }
                        ?: throw IOException("Server returned non-image content")

                    val (finalBytes, finalMime) = optimizeImageBytes(rawBytes, verifiedMime, options)
                    val ext = when (finalMime) {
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
                    saveToMediaStore(context, fileName, finalMime, finalBytes)
                    return@runCatching DownloadOutcome(
                        displayName = fileName,
                        bytes = finalBytes.size.toLong(),
                        mime = finalMime,
                        upgradedUrl = candidate,
                        originalBytes = rawBytes.size.toLong(),
                        optimizationLabel = options.preset.label
                    )
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            throw lastError ?: IOException("Unable to download original image")
        }
    }

    private fun optimizeImageBytes(
        rawBytes: ByteArray,
        sourceMime: String,
        options: ImageOptimizationOptions
    ): Pair<ByteArray, String> {
        val needsResize = options.maxLongEdgePx > 0
        val needsTranscode = options.format != ImageOutputFormat.AUTO && options.format.mime != sourceMime
        val needsQuality = options.quality in 1..99 && sourceMime != "image/png"

        if (sourceMime == "image/gif" || (!needsResize && !needsTranscode && !needsQuality)) {
            return rawBytes to sourceMime
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return rawBytes to sourceMime

        val maxEdge = options.maxLongEdgePx
        var sampleSize = 1
        if (maxEdge > 0) {
            val longEdge = maxOf(srcW, srcH)
            while (longEdge / (sampleSize * 2) >= maxEdge) {
                sampleSize *= 2
            }
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: return rawBytes to sourceMime

        val scaled: Bitmap = if (maxEdge > 0 && maxOf(decoded.width, decoded.height) > maxEdge) {
            val ratio = maxEdge.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val targetMime = when (options.format) {
            ImageOutputFormat.AUTO -> sourceMime
            else -> options.format.mime
        }
        val compressFormat = when (targetMime) {
            "image/png" -> Bitmap.CompressFormat.PNG
            "image/webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (options.lossless) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }

        val out = ByteArrayOutputStream()
        val quality = options.quality.coerceIn(10, 100)
        val ok = scaled.compress(compressFormat, quality, out)
        scaled.recycle()
        if (!ok) return rawBytes to sourceMime

        val optimized = out.toByteArray()
        return if (!needsResize && !needsTranscode && optimized.size >= rawBytes.size) {
            rawBytes to sourceMime
        } else {
            optimized to targetMime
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
