package com.darkmodestudio.sandlens.core.media

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.darkmodestudio.sandlens.core.security.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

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
            val file = File(dir, "sandlens_${System.currentTimeMillis()}.jpg")
            val req = Request.Builder().url(imageUrl).get().build()
            http.newCall(req).execute().use { res ->
                check(res.isSuccessful) { "Download failed: HTTP ${res.code}" }
                res.body!!.byteStream().use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (stripExif) {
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
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main) {
                context.startActivity(Intent.createChooser(intent, "Share via"))
            }
        }
    }
}
