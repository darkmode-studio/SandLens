package com.darkmodestudio.sandlens.core.media

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.darkmodestudio.sandlens.core.security.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object ShareHelper {
    suspend fun downloadAndShare(
        context: Context,
        http: OkHttpClient,
        imageUrl: String,
        title: String,
        stripExif: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(UrlSafety.isSafePublicHttps(imageUrl)) { "Blocked unsafe URL" }
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            pruneOldCache(dir)

            val req = Request.Builder().url(imageUrl).get().build()
            val (file, mime) = http.newCall(req).awaitFile(dir)

            if (stripExif && (mime == "image/jpeg" || mime == "image/webp")) {
                runCatching {
                    val exif = ExifInterface(file.absolutePath)
                    listOf(
                        ExifInterface.TAG_GPS_LATITUDE,
                        ExifInterface.TAG_GPS_LONGITUDE,
                        ExifInterface.TAG_MAKE,
                        ExifInterface.TAG_MODEL
                    ).forEach { exif.setAttribute(it, null) }
                    exif.saveAttributes()
                }
            }

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main) {
                context.startActivity(Intent.createChooser(intent, "Share via"))
            }
        }
    }

    private fun pruneOldCache(dir: File) {
        val now = System.currentTimeMillis()
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.forEachIndexed { idx, f ->
            if (idx >= 12 || now - f.lastModified() > 3_600_000L) {
                f.delete()
            }
        }
    }

    private suspend fun Call.awaitFile(dir: File): Pair<File, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful || res.body == null) {
                        if (cont.isActive) cont.resumeWithException(IOException("Download failed: HTTP ${res.code}"))
                        return
                    }
                    val ct = res.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    val (ext, mime) = when {
                        ct.contains("png") -> "png" to "image/png"
                        ct.contains("webp") -> "webp" to "image/webp"
                        ct.contains("gif") -> "gif" to "image/gif"
                        else -> "jpg" to "image/jpeg"
                    }
                    val file = File(dir, "sandlens_${System.currentTimeMillis()}.$ext")
                    try {
                        res.body!!.byteStream().use { input ->
                            file.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (cont.isActive) cont.resume(file to mime)
                    } catch (e: IOException) {
                        file.delete()
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            }
        })
    }
}
